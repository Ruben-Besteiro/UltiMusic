package com.untar.ultimusic.data.db.librarydao

import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.untar.ultimusic.data.db.entities.GreylistFolderEntity
import com.untar.ultimusic.data.db.entities.LibraryRootEntity
import kotlinx.coroutines.flow.Flow

/** Carpetas de los ajustes: la lista gris y las raíces de la fonoteca. Forma parte de [LibraryDao]. */
interface FolderQueries : ScanQueries {

    // --- Lista gris (ajustes > Lista gris) ---

    @Query("SELECT * FROM greylist_folders ORDER BY path")
    fun observeGreylistFolders(): Flow<List<GreylistFolderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGreylistFolder(folder: GreylistFolderEntity)

    @Query("DELETE FROM greylist_folders WHERE path = :path")
    suspend fun deleteGreylistFolder(path: String)

    @Query("UPDATE greylist_folders SET excluded = :excluded WHERE path = :path")
    suspend fun updateGreylistFolderExcluded(path: String, excluded: Boolean)

    /** Carpetas actualmente fuera de la lista (switch encendido), para [LibraryDao.reconcile]. */
    @Query("SELECT path FROM greylist_folders WHERE excluded = 1")
    suspend fun excludedGreylistFolderPaths(): List<String>

    /** Todas las filas de la lista gris (con el switch encendido o apagado), para [LibraryDao.reconcile]. */
    @Query("SELECT * FROM greylist_folders")
    suspend fun allGreylistFolders(): List<GreylistFolderEntity>

    @Query("UPDATE songs SET hiddenByGreylist = :hidden WHERE filePath = :path")
    suspend fun setSongHidden(path: String, hidden: Boolean)

    /**
     * Oculta o muestra en bloque todas las canciones que cuelgan de [folderPath], sin tocar
     * ninguna otra columna. La usan [setGreylistFolderExcluded] y [removeGreylistFolder]: activar o
     * desactivar una subcarpeta es instantáneo (un UPDATE), nunca un reescaneo.
     */
    @Transaction
    suspend fun setSongsHiddenUnderFolder(folderPath: String, hidden: Boolean) {
        val prefix = "$folderPath/"
        for (path in allSongPaths()) {
            if (path.startsWith(prefix, ignoreCase = true)) setSongHidden(path, hidden)
        }
    }

    /**
     * Añade una subcarpeta a la lista gris ya excluida (switch encendido), ocultando de paso sus
     * canciones: quien la añade lo hace para dejarla fuera, no para tener que dar un segundo paso.
     */
    @Transaction
    suspend fun addGreylistFolder(path: String) {
        insertGreylistFolder(GreylistFolderEntity(path = path, excluded = true))
        setSongsHiddenUnderFolder(path, hidden = true)
    }

    /** Switch de una subcarpeta: activarlo oculta sus canciones, desactivarlo las hace contar de nuevo. */
    @Transaction
    suspend fun setGreylistFolderExcluded(path: String, excluded: Boolean) {
        updateGreylistFolderExcluded(path, excluded)
        setSongsHiddenUnderFolder(path, hidden = excluded)
    }

    /** Quita la papelera: la fila de la lista gris desaparece y sus canciones vuelven a verse. */
    @Transaction
    suspend fun removeGreylistFolder(path: String) {
        deleteGreylistFolder(path)
        setSongsHiddenUnderFolder(path, hidden = false)
    }

    // --- Carpetas raíz de la fonoteca (ajustes > Carpetas de la fonoteca) ---
    //
    // A diferencia de la lista gris, estas SÍ cambian qué cuenta como parte de la biblioteca (no solo
    // su visibilidad), así que añadir/quitar una dispara un reescaneo (ver
    // LibraryRepository.addLibraryRoot/removeLibraryRoot). `UltiMusic` sigue siendo la raíz por
    // defecto y no tiene fila aquí: esta tabla solo guarda las raíces ADICIONALES.

    @Query("SELECT * FROM library_roots ORDER BY path")
    fun observeLibraryRoots(): Flow<List<LibraryRootEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLibraryRoot(root: LibraryRootEntity)

    @Query("DELETE FROM library_roots WHERE path = :path")
    suspend fun deleteLibraryRoot(path: String)

    /** Rutas guardadas, para pasárselas a [com.untar.ultimusic.data.scan.MusicScanner] en cada escaneo/búsqueda. */
    @Query("SELECT path FROM library_roots")
    suspend fun libraryRootPaths(): List<String>
}
