package com.untar.ultimusic.data.libraryrepository

import android.content.Context
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.data.db.entities.LibraryRootEntity
import com.untar.ultimusic.data.db.entities.SongEntity
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.services.storage.AppStorage
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.services.storage.SafStorage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Puesta a punto del almacenamiento de la app en cada arranque. */
internal class LibraryStorage(
    private val dao: LibraryDao,
    private val appContext: Context,
    private val folders: LibraryFolders,
    private val images: LibraryImages
) {
    // --- Almacenamiento interno (ver AppStorage): migración y reparación al arrancar ---

    /**
     * Lo que hay que hacer en cada arranque, en este orden, ANTES de que nada dé por buena la
     * carpeta de imágenes. Lo lanza [com.untar.ultimusic.UltiMusicApp]. Barato salvo la primera vez
     * tras actualizar (la migración copia archivos).
     */
    suspend fun prepareStorage() = withContext(Dispatchers.IO) {
        runCatching { AppStorage.deleteStaleTempFiles(appContext) }
        runCatching { migrateLegacyUltiMusicFolder() }
        // Después de la migración, que es la que puede traer listas `.txt` de la carpeta antigua.
        runCatching { PlaylistRepository.get().importLegacyFiles() }
        runCatching { pruneStaleLibraryRoots() }
        // Solo con la migración ya hecha: antes, las imágenes de quien actualiza siguen en la
        // antigua carpeta UltiMusic y aquí parecerían perdidas.
        if (SafStorage.isStorageMigrated(appContext)) runCatching { images.repairMissingImages() }
        Unit
    }

    /**
     * Quien actualiza desde una versión que guardaba los datos en `~/UltiMusic` (vía SAF): copia
     * `images`, `playlists`, `conversions` y `translations` a `files/` ([AppStorage]) SIN borrar los
     * originales (son archivos del usuario), y convierte esa carpeta en una fila normal de
     * `library_roots`, así que si tenía música dentro, sigue en la fonoteca. Una sola vez: solo se
     * marca como hecha si TODO se copió bien, y si no, se reintenta en el siguiente arranque.
     *
     * Un archivo que ya existe en `files/` no se pisa: puede ser más nuevo que el de la carpeta.
     */
    private suspend fun migrateLegacyUltiMusicFolder() {
        if (SafStorage.isStorageMigrated(appContext)) return
        val treeUri = SafStorage.legacyUltiMusicTreeUri(appContext)
        val root = SafStorage.legacyUltiMusicDocPath(appContext)
        if (treeUri == null || root == null) {
            SafStorage.markStorageMigrated(appContext)   // instalación nueva: nada que migrar
            return
        }
        if (!SafStorage.isRootReadable(appContext, treeUri)) {
            // Permiso perdido (revocado a mano, o la prefs sobrevivió sin él): no hay forma de
            // leerla. Se olvida; si el usuario la quiere, la añade como cualquier otra carpeta.
            SafStorage.forgetLegacyUltiMusicTree(appContext)
            SafStorage.markStorageMigrated(appContext)
            folders.notifyAccessChanged()
            return
        }
        SafStorage.ensureLegacyUltiMusicRegistered(appContext)

        // La carpeta pasa a ser una más de la fonoteca, con su mismo permiso (no se suelta). Antes
        // de copiar nada: si una copia falla, la carpeta debe salir igualmente en Ajustes.
        if (treeUri.toString() !in dao.libraryRootPaths()) {
            dao.insertLibraryRoot(LibraryRootEntity(path = treeUri.toString()))
            folders.notifyAccessChanged()
        }

        var ok = true
        for (folder in AppStorage.LEGACY_FOLDERS) {
            val source = SafStorage.findSubfolder(appContext, treeUri, root, folder) ?: continue
            val target = AppStorage.dir(appContext, folder)
            for (entry in SafStorage.listChildren(appContext, treeUri, source)) {
                if (entry.isDirectory) continue
                val dest = File(target, entry.name)
                if (dest.exists()) continue
                // Lista ya importada a la BD en un intento anterior: traerla otra vez devolvería las
                // canciones que se hayan quitado de ella desde entonces.
                if (folder == AppStorage.PLAYLISTS &&
                    File(AppStorage.dir(appContext, AppStorage.IMPORTED_PLAYLISTS), entry.name).exists()
                ) continue
                val copied = runCatching {
                    val tmp = AppStorage.tempFileIn(target)
                    SafStorage.openInputStream(appContext, entry.docPath)?.use { input ->
                        tmp.outputStream().use { input.copyTo(it) }
                    } ?: error("ilegible")
                    if (!tmp.renameTo(dest)) { tmp.delete(); error("no se pudo renombrar") }
                }.isSuccess
                if (!copied) ok = false
            }
        }
        if (!ok) return   // se reintenta en el próximo arranque, sin pisar lo ya copiado

        SafStorage.forgetLegacyUltiMusicTree(appContext)
        SafStorage.markStorageMigrated(appContext)
        folders.refreshRegistry()
        folders.notifyAccessChanged()
        CoverArt.touch()
    }

    /**
     * Quita las filas de `library_roots` cuyo permiso ya no existe en esta instalación: tras
     * restaurar la copia automática de Android o el `.zip` (o en otro móvil), la BD recuerda las
     * carpetas, pero Android no restaura los permisos. Sin esto, volver a elegir la misma carpeta
     * (mismo URI) daría "ya está añadida" en [com.untar.ultimusic.ui.settings.SettingsViewModel.tryAddLibraryRoot].
     *
     * Sus canciones no se borran aquí: el siguiente escaneo las marca como perdidas
     * ([SongEntity.missingSince]) y vuelven solas, con todas sus ediciones, al conceder la carpeta
     * otra vez. Pasados [SongEntity.MISSING_GRACE_MS] sí se borran de verdad.
     *
     * Solo mira la lista de permisos PERSISTIDOS, no si la carpeta se puede leer ahora mismo: una
     * tarjeta desmontada conserva su permiso y no debe perder su fila.
     */
    private suspend fun pruneStaleLibraryRoots() {
        val persisted = appContext.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission }.mapTo(HashSet()) { it.uri.toString() }
        val stale = dao.libraryRootPaths().filter { it !in persisted }
        if (stale.isEmpty()) return
        stale.forEach { dao.deleteLibraryRoot(it) }
        folders.refreshRegistry()
    }

    /**
     * Pasa los cambios pendientes del WAL a `ultimusic.db`. Lo llama `MainActivity` al pasar a
     * segundo plano: la copia automática de Android y el `.zip` copian los archivos tal cual, y así
     * el `.db` ya está completo por sí solo.
     */
    suspend fun checkpointDatabase() = withContext(Dispatchers.IO) {
        runCatching {
            UltiMusicDatabase.get(appContext).query("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        }
        Unit
    }
}
