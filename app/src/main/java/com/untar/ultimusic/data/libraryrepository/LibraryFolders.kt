package com.untar.ultimusic.data.libraryrepository

import android.content.Context
import android.net.Uri
import android.os.Environment
import com.untar.ultimusic.data.db.entities.LibraryRootEntity
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.data.db.toDomain
import com.untar.ultimusic.data.scan.MusicScanner
import com.untar.ultimusic.model.GreylistFolder
import com.untar.ultimusic.model.LibraryRoot
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.services.storage.SafStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Las carpetas de la fonoteca: cuáles hay, cuáles se pueden leer, el escaneo y dónde está el archivo de
 * cada canción. Es la única que sabe si ha cambiado algún permiso, y avisa por [changes].
 */
internal class LibraryFolders(
    private val dao: LibraryDao,
    private val appContext: Context,
    private val scope: CoroutineScope
) {
    /** Se incrementa cuando cambia qué raíces se pueden leer sin que cambie `library_roots` (permiso
     *  revocado o concedido desde fuera de la app, o la antigua carpeta `UltiMusic` migrada). */
    private val grantEpoch = MutableStateFlow(0)

    /** Avisa cada vez que puede haber cambiado qué carpetas se leen. Su valor no dice nada: hay que
     *  volver a pedirlas ([readableForList]). */
    val changes: Flow<Unit> = combine(dao.observeLibraryRoots(), grantEpoch) { _, _ -> }

    /** Para quien cambie una carpeta sin tocar `library_roots`. */
    fun notifyAccessChanged() {
        grantEpoch.value++
    }

    /** Las carpetas con las que se calculó por última vez la lista de canciones (null = aún ninguna). */
    @Volatile
    private var lastListed: ReadableFolders? = null

    /**
     * Vuelve a mirar qué raíces se pueden leer y, si han cambiado desde el último cálculo de
     * [LibraryFlows.songs] (permiso revocado o concedido desde fuera de la app, p. ej. en los ajustes del
     * sistema), la recalcula: las canciones que ya no se pueden abrir dejan de listarse, y vuelven
     * si el permiso vuelve. NO borra nada de la BD (eso es cosa de [reconcile], que además se salta
     * si alguna carpeta no se puede leer). La llama `MainActivity.onResume`.
     */
    suspend fun recheckRootPermissions() {
        val before = lastListed ?: return
        if (readable() != before) notifyAccessChanged()
    }

    /** Las carpetas concedidas que el sistema deja leer ahora mismo. */
    suspend fun readable(): ReadableFolders {
        refreshRegistry()
        return ReadableFolders(
            SafStorage.grantedRoots()
                .filter { (_, treeUri) -> SafStorage.isRootReadable(appContext, treeUri) }
                .mapTo(HashSet()) { it.first }
        )
    }

    /** [readable], para la lista de canciones: se apunta con cuáles se ha calculado, que es lo que
     *  luego compara [recheckRootPermissions]. */
    suspend fun readableForList(): ReadableFolders = readable().also { lastListed = it }

    /** Subcarpetas de la lista gris (ajustes > Lista gris), reactivo: un cambio en cualquiera repinta la lista. */
    val greylistFolders: Flow<List<GreylistFolder>> =
        dao.observeGreylistFolders().map { list -> list.map { it.toDomain() } }

    /** Carpetas raíz adicionales de la fonoteca (ajustes > Carpetas de la fonoteca), reactivo. */
    val libraryRoots: Flow<List<LibraryRoot>> =
        dao.observeLibraryRoots().map { list -> list.map { it.toDomain() } }

    /**
     * Refresca el registro en memoria de [SafStorage] (URI de árbol de `UltiMusic` + raíces
     * adicionales de `library_roots`) con lo que haya en la base de datos ahora mismo. Hace falta
     * llamarlo tras cualquier cambio en `library_roots` (añadir/quitar una raíz) y al arrancar: sin
     * esto [MusicScanner] no sabría qué carpetas recorrer.
     */
    suspend fun refreshRegistry() {
        SafStorage.refreshRegistry(appContext, dao.libraryRootPaths())
    }

    /** Solo una reconciliación de verdad a la vez: [reconcile] la puede disparar
     *  [SongsViewModel][com.untar.ultimusic.ui.SongsViewModel]
     *  (al abrir/reintentar), o añadir/quitar/conceder una carpeta raíz, todos ellos de forma
     *  independiente: sin serializarlos, dos reconciliaciones a la vez leerían y escribirían la misma
     *  foto de "qué hay catalogado" y podrían pisarse (una da por buena una baja que la otra ya había
     *  resuelto de otra forma). */
    private val reconcileMutex = Mutex()

    /** ¿Hay una reconciliación en curso ahora mismo? Reactivo y compartido por TODA la aplicación (a
     *  diferencia de antes, donde solo [com.untar.ultimusic.ui.SongsViewModel] lo sabía de la suya
     *  propia): así la pantalla de Canciones muestra "Actualizando base de datos..." tanto si el
     *  escaneo lo disparó ella misma como si lo disparó, por ejemplo, añadir una carpeta desde
     *  Ajustes. */
    private val _reconciling = MutableStateFlow(false)

    /** Hay una carpeta recién concedida en proceso ([addLibraryRoot]): cuenta como "actualizando"
     *  desde que se vuelve del selector, no solo desde que arranca el escaneo, porque antes van el
     *  permiso, el reenlazado y la espera a otro escaneo en marcha, y mientras tanto la pantalla seguía
     *  mostrando "no hay canciones" como si no hubiera funcionado. */
    private val _addingRoot = MutableStateFlow(false)

    val reconciling: Flow<Boolean> = combine(_reconciling, _addingRoot) { scanning, adding -> scanning || adding }

    /** Progreso (0-100) de la reconciliación en curso, compartido igual que [reconciling]. Solo tiene
     *  sentido mientras [reconciling] vale `true`. */
    private val _reconcileProgress = MutableStateFlow(0)

    val reconcileProgress: Flow<Int> = _reconcileProgress

    /**
     * Reconcilia lo que hay en las carpetas concedidas con lo guardado: escanea (fuera de
     * transacción) y delega en el DAO la inserción de novedades y el borrado de lo que ya no existe.
     * Las ediciones del usuario nunca se pisan.
     *
     * Antes de escanear se piden las rutas ya catalogadas ([LibraryDao.allSongPaths]) para
     * pasárselas a [MusicScanner.scan] como `knownPaths`: así el escaneo solo abre y lee las
     * etiquetas de los archivos NUEVOS, no de toda la fonoteca en cada llamada (ver
     * [MusicScanner.scan] y [LibraryDao.reconcile]).
     *
     * El trabajo de verdad se lanza en [scope], no en el de quien llama: `SettingsViewModel`
     * (añadir/quitar una carpeta raíz) vive en el ciclo de vida del diálogo de ajustes, y cerrarlo
     * ANTES de que termine el escaneo cancelaba silenciosamente la reconciliación a medias -de ahí
     * que la fonoteca pareciera no actualizarse hasta cerrar y volver a abrir la aplicación entera-.
     * Aquí solo se espera ([join]) a que termine; si quien llama se cancela antes, el escaneo sigue
     * su curso en segundo plano y la base de datos (y [reconciling]/[reconcileProgress], que observa
     * toda la aplicación) queda consistente igualmente.
     */
    suspend fun reconcile(onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }) {
        scope.launch {
            reconcileMutex.withLock { reconcileLocked(onProgress) }
        }.join()
    }

    private suspend fun reconcileLocked(onProgress: (current: Int, total: Int) -> Unit) {
        refreshRegistry()
        // Una carpeta registrada que no se puede leer ahora mismo (permiso revocado desde
        // Ajustes del sistema, tarjeta desmontada, BD restaurada tras reinstalar...) se vería
        // vacía y sus canciones parecerían haber desaparecido. Por eso el escaneo se salta
        // esas carpetas y LibraryDao.reconcile no da de baja ninguna fila que cuelgue de
        // ellas ([unreadable]); pero las carpetas LEGIBLES sí se escanean, para que un
        // archivo movido a una de ellas se reenlace aunque la carpeta de origen ya no sea
        // accesible. Solo si no hay NINGUNA legible no se hace nada. Ver
        // MusicScanner.unreadableRootPrefixes.
        val unreadable = MusicScanner.unreadableRootPrefixes(appContext) ?: return
        _reconciling.value = true
        _reconcileProgress.value = 0
        try {
            val knownPaths = dao.allSongPaths().toHashSet()
            val result = MusicScanner.scan(appContext, knownPaths) { current, total ->
                _reconcileProgress.value = if (total > 0) (current * 100) / total else 0
                onProgress(current, total)
            }
            dao.reconcile(result.newSongs, result.currentPaths, result.currentSizes, unreadable)
        } finally {
            _reconciling.value = false
        }
    }

    // --- Lista gris ---
    //
    // Ninguno de estos tres llama a [reconcile]: activar/desactivar/quitar una subcarpeta es un
    // UPDATE en bloque sobre lo ya guardado (ver LibraryDao), instantáneo y sin reescanear nada.

    suspend fun addGreylistFolder(path: String) = withContext(Dispatchers.IO) {
        dao.addGreylistFolder(path)
    }

    suspend fun removeGreylistFolder(path: String) = withContext(Dispatchers.IO) {
        dao.removeGreylistFolder(path)
    }

    suspend fun setGreylistFolderExcluded(path: String, excluded: Boolean) = withContext(Dispatchers.IO) {
        dao.setGreylistFolderExcluded(path, excluded)
    }

    // --- Carpetas raíz de la fonoteca ---
    //
    // A diferencia de la lista gris (que solo oculta/muestra con un UPDATE, sin reescanear), añadir
    // o quitar una carpeta raíz SÍ cambia qué cuenta como parte de la biblioteca, así que las dos
    // operaciones reconcilian de inmediato: las canciones de una carpeta recién añadida aparecen sin
    // esperar a la siguiente apertura de la app, y las de una recién quitada se dan de baja igual de
    // rápido (salvo que reaparezcan con el mismo nombre en otra carpeta vigilada, ver
    // LibraryDao.reconcile).

    /** [treeUri] ya concedido con el selector del sistema (`ACTION_OPEN_DOCUMENT_TREE`), ver
     *  [SettingsViewModel][com.untar.ultimusic.ui.settings.SettingsViewModel]. */
    // Las tres operaciones de carpetas corren en [scope] (de aplicación) y quien llama solo
    // ESPERA el resultado: si el diálogo de Ajustes o la Activity se cierran justo al volver del
    // selector, su corrutina se cancela, y antes eso mataba la función a medias (la raíz ya guardada
    // pero SIN el reenlazado ni el reescaneo: "0 canciones" sin ningún aviso).
    suspend fun addLibraryRoot(treeUri: Uri) = scope.async {
        _addingRoot.value = true
        // Sin un escaneo en marcha, el porcentaje empieza en 0 (si lo hay, se respeta el suyo).
        if (!_reconciling.value) _reconcileProgress.value = 0
        try {
            SafStorage.takePersistablePermission(appContext, treeUri)
            dao.insertLibraryRoot(LibraryRootEntity(path = treeUri.toString()))
            refreshRegistry()
            relinkAfterGrant(treeUri)
            reconcile()
        } finally {
            _addingRoot.value = false
        }
    }.await()

    suspend fun removeLibraryRoot(treeUri: Uri) = scope.async {
        dao.deleteLibraryRoot(treeUri.toString())
        SafStorage.releasePersistablePermission(appContext, treeUri)
        refreshRegistry()
        reconcile()
    }.await()

    /**
     * Devuelve un docPath que se puede reproducir para [song], o null si el archivo ya no está en
     * ninguna parte de la fonoteca.
     *
     * Existe porque la ruta guardada puede quedarse obsoleta: [reconcile] escanea leyendo las
     * etiquetas de todos los archivos, tarda segundos y no escribe en la base de datos hasta el
     * final, así que entre que el usuario mueve un archivo y termina la siguiente reconciliación hay
     * una ventana en la que la biblioteca sigue apuntando a la carpeta antigua. Reproducir esa ruta
     * hacía que ExoPlayer fallara en silencio y se quedara clavado en 0:00.
     *
     * Si el archivo no está donde decía la base de datos, se busca con [MusicScanner.findMoved] entre
     * los que aún no están catalogados. Si aparece, se corrige la fila de paso para no tener que
     * volver a buscarlo nunca más.
     */
    suspend fun resolvePlayablePath(song: Song): String? = withContext(Dispatchers.IO) {
        refreshRegistry()
        // Una ruta absoluta (empieza por "/") es una fila TODAVÍA sin re-enlazar tras la migración a
        // SAF (ver MIGRATION_29_30): nunca se puede comprobar con SafStorage.exists, así que se trata
        // directamente como "no está donde decía" y se intenta relocalizar por nombre más abajo.
        if (!song.filePath.startsWith("/") && SafStorage.exists(appContext, song.filePath)) {
            return@withContext song.filePath
        }

        // [song] puede venir de una cola con la ruta vieja y el escaneo haber corregido ya la fila.
        dao.findSongsByIds(listOf(song.id)).firstOrNull()?.song?.filePath
            ?.takeIf { it != song.filePath && SafStorage.exists(appContext, it) }
            ?.let { return@withContext it }

        val filename = song.filePath.substringAfterLast('/')
        val relocated = MusicScanner.findMoved(
            appContext, filename, song.size, song.duration, dao.allSongPaths().toHashSet()
        ) ?: return@withContext null
        // Best-effort: si la reconciliación se nos ha adelantado, la fila antigua ya no existe y el
        // UPDATE no afecta a nadie. La ruta encontrada sigue siendo válida para reproducir.
        runCatching { dao.updateSongPath(song.filePath, relocated) }
        relocated
    }

    /**
     * ¿Se pueden leer las carpetas concedidas de la fonoteca? Lo consulta quien vaya a dar una
     * canción por perdida (ver [MusicScanner.libraryFolderReadable]).
     */
    suspend fun libraryFolderReadable(): Boolean {
        refreshRegistry()
        return MusicScanner.libraryFolderReadable(appContext)
    }

    // --- Migración a Storage Access Framework (ver com.untar.ultimusic.services.storage.SafStorage) ---

    /** ¿Falta alguna canción por re-enlazar tras la migración? (fila con ruta absoluta de antes de
     *  v30, ver `MIGRATION_29_30`). Lo consulta `MainActivity` para decidir si ofrecer el paso
     *  opcional de re-conceder Download/Music/raíces propias, además de la obligatoria `UltiMusic`. */
    suspend fun hasUnlinkedLegacySongs(): Boolean = withContext(Dispatchers.IO) {
        dao.allSongPaths().any { it.startsWith("/") }
    }

    /**
     * Re-enlaza las canciones catalogadas ANTES de la migración a SAF (`filePath` con ruta absoluta
     * de verdad, p. ej. `/storage/emulated/0/UltiMusic/Bootlegs/track.mp3`) con su docPath nuevo, en
     * cuanto el usuario concede de nuevo la carpeta que las contenía.
     *
     * Recorre TODO el árbol recién concedido [treeUri] (con [MusicScanner], el mismo camino rápido
     * que usa el escaneo normal, sin leer etiquetas) y, para cada archivo encontrado, compone la
     * ruta absoluta que habría tenido ANTES de esta migración (`/storage/emulated/0/` + su docPath:
     * el mismo volumen de siempre, ver la cabecera de [SafStorage]) y reapunta la fila que tuviera
     * exactamente esa ruta. Una fila sin ninguna coincidencia sencillamente no se toca -sigue
     * "perdida" hasta que su carpeta se conceda, igual que ya pasaba con cualquier carpeta no
     * montada- y nunca se borra por esto.
     */
    private suspend fun relinkAfterGrant(treeUri: Uri) {
        val rootDocPath = SafStorage.grantedRoots().firstOrNull { it.second == treeUri }?.first ?: return
        val entries = MusicScanner.collectAudioEntries(appContext, treeUri, rootDocPath)
        if (entries.isEmpty()) return
        val storageRoot = Environment.getExternalStorageDirectory().absolutePath
        for (entry in entries) {
            val oldAbsolutePath = "$storageRoot/${entry.docPath}"
            dao.updateSongPath(oldAbsolutePath, entry.docPath)
        }
    }
}

/** Carpetas legibles, por su docPath ("Music", "Download/Discos"; "" es la raíz del almacenamiento). */
internal data class ReadableFolders(private val prefixes: Set<String>) {

    /** ¿Está [filePath] dentro de alguna? Una ruta absoluta (empieza por "/") es una fila de antes de
     *  SAF sin re-enlazar: nunca se puede abrir, así que nunca está dentro de ninguna. */
    operator fun contains(filePath: String): Boolean {
        if (filePath.startsWith("/")) return false
        return prefixes.any { it.isEmpty() || filePath == it || filePath.startsWith("$it/") }
    }
}
