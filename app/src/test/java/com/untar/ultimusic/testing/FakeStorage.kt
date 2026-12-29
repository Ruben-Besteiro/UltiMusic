package com.untar.ultimusic.testing

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.FileNotFoundException
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource

/**
 * El almacenamiento del móvil visto a través de Storage Access Framework: carpetas que el usuario
 * concede ([grant]) o deja de conceder ([revoke]) y archivos con sus etiquetas ([put]). La app lo lee
 * con su código de verdad (`SafStorage` y `MusicScanner`).
 */
class FakeStorage(private val context: Context) {

    data class Tags(val title: String?, val artist: String?, val album: String?, val durationMs: Long)
    data class FakeFile(val tags: Tags, val size: Long, val modified: Long, val content: ByteArray)

    init {
        files.clear()
        undeletable.clear()
        Robolectric.buildContentProvider(Provider::class.java).create(ProviderInfo().apply { authority = AUTHORITY })
    }

    fun treeUri(folder: String): Uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "primary:$folder")

    /** Lo que hace el selector de carpetas del sistema: da el permiso, pero la app aún no sabe nada. */
    fun grant(folder: String): Uri = treeUri(folder).also {
        context.contentResolver.takePersistableUriPermission(it, READ_WRITE)
    }

    /** El usuario quita el permiso desde los ajustes de Android. */
    fun revoke(folder: String) = context.contentResolver.releasePersistableUriPermission(treeUri(folder), READ_WRITE)

    /** Sin decir nada más, la duración y el tamaño de cada archivo son únicos. */
    fun put(
        path: String,
        title: String? = null,
        artist: String? = "Artista",
        album: String? = null,
        durationMs: Long = 100_000L + ++uniqueCounter,
        size: Long = 5_000_000L + ++uniqueCounter,
        modified: Long = 1_000L,
        content: ByteArray = ByteArray(0)
    ) = store(path, FakeFile(Tags(title, artist, album, durationMs), size, modified, content))

    fun move(from: String, to: String) = store(to, files.remove(from) ?: error("No hay ningún archivo en $from"))
    fun remove(path: String) = files.remove(path) ?: error("No hay ningún archivo en $path")
    fun exists(path: String) = path in files

    /** El sistema se niega a borrar este archivo. */
    fun forbidDeleting(path: String) { undeletable += path }

    private var uniqueCounter = 0L

    private fun store(path: String, file: FakeFile) {
        files[path] = file
        // Las etiquetas las lee Android: se registran para la dirección que tendrá el archivo bajo
        // cualquiera de las carpetas que lo contienen.
        val parents = generateSequence(path.substringBeforeLast('/', "")) { it.substringBeforeLast('/', "") }
            .takeWhile { it.isNotEmpty() }
        for (folder in parents) {
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri(folder), "primary:$path")
            val source = DataSource.toDataSource(context, uri)
            fun tag(key: Int, value: String?) { ShadowMediaMetadataRetriever.addMetadata(source, key, value.orEmpty()) }
            tag(MediaMetadataRetriever.METADATA_KEY_TITLE, file.tags.title)
            tag(MediaMetadataRetriever.METADATA_KEY_ARTIST, file.tags.artist)
            tag(MediaMetadataRetriever.METADATA_KEY_ALBUM, file.tags.album)
            tag(MediaMetadataRetriever.METADATA_KEY_DURATION, file.tags.durationMs.toString())
        }
    }

    class Provider : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

        override fun query(
            uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sortOrder: String?
        ): Cursor {
            val path = path(uri)
            val listed = if (uri.lastPathSegment == "children") {
                files.keys.filter { it.startsWith("$path/") }
                    .map { path + "/" + it.removePrefix("$path/").substringBefore('/') }.distinct()
            } else {
                listOf(path).filter { isFolder(it) || it in files }
            }
            val columns = projection ?: error("La app siempre pide columnas concretas")
            return MatrixCursor(columns).apply {
                for (item in listed) addRow(columns.map { value(item, it) })
            }
        }

        private fun value(path: String, column: String): Any? = when (column) {
            Document.COLUMN_DOCUMENT_ID -> "primary:$path"
            Document.COLUMN_DISPLAY_NAME -> path.substringAfterLast('/')
            Document.COLUMN_MIME_TYPE -> if (path in files) "audio/mpeg" else Document.MIME_TYPE_DIR
            Document.COLUMN_LAST_MODIFIED -> files[path]?.modified ?: 0L
            Document.COLUMN_SIZE -> files[path]?.size
            else -> error("Columna sin simular: $column")
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            check(method == "android:deleteDocument") { "Operación sin simular: $method" }
            @Suppress("DEPRECATION")
            val path = path(extras!!.getParcelable("uri")!!)
            if (path !in files) throw FileNotFoundException(path)
            if (path in undeletable) throw SecurityException(path)
            files.remove(path)
            return Bundle()
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = files[path(uri)] ?: throw FileNotFoundException(uri.toString())
            val copy = File.createTempFile("saf", null).apply { deleteOnExit(); writeBytes(file.content) }
            return ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        private fun path(uri: Uri) = DocumentsContract.getDocumentId(uri).removePrefix("primary:")
        private fun isFolder(path: String) = files.keys.any { it.startsWith("$path/") }
    }

    private companion object {
        const val AUTHORITY = "com.android.externalstorage.documents"
        const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        // Estáticos: el proveedor lo crea Android, no el test.
        val files = LinkedHashMap<String, FakeFile>()
        val undeletable = HashSet<String>()
    }
}
