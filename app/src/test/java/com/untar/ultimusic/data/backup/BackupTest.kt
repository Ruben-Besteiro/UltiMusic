package com.untar.ultimusic.data.backup

import android.content.Context
import android.net.Uri
import com.untar.ultimusic.data.backup.BackupArchive.ImportResult
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.testing.OldDatabase
import com.untar.ultimusic.testing.TestLibrary
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.services.storage.AppStorage
import com.untar.ultimusic.services.storage.SafStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Exportar e importar el `.zip` de verdad, de principio a fin. */
@RunWith(RobolectricTestRunner::class)
class BackupTest {

    @get:Rule
    val library = TestLibrary()

    @get:Rule
    val tmp = TemporaryFolder()

    private val image get() = File(AppStorage.imagesDir(library.context), "portada.jpg")
    private fun prefs(name: String) = library.context.getSharedPreferences(name, Context.MODE_PRIVATE)

    private suspend fun givenLibrary(title: String) {
        library.put("Music/a.mp3")
        library.scan()
        library.edit("Music/a.mp3", title)
        library.addToPlaylist("Rock", "Music/a.mp3")
        image.writeBytes(byteArrayOf(1, 2, 3))
    }

    private suspend fun export(): File = tmp.newFile("copia.zip").also {
        assertTrue(BackupArchive.export(library.context, Uri.fromFile(it)))
    }

    private suspend fun import(file: File): ImportResult = BackupArchive.import(library.context, Uri.fromFile(file))

    private fun zip(vararg entries: Pair<String, ByteArray>): File = tmp.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    private fun databaseBytes(version: Int): ByteArray {
        val file = File(tmp.newFolder(), "vieja.db")
        OldDatabase.create(file, version) { OldDatabase.insertSong(it, 7, "Music/a.mp3", "De la copia") }
        return file.readBytes()
    }

    @Test
    fun `exportar e importar devuelve todo como estaba`() = dbTest {
        givenLibrary("Título mío")
        prefs("prueba").edit()
            .putString("s", "ñ").putInt("i", 1).putLong("l", 1L shl 40).putFloat("f", 0.5f)
            .putBoolean("b", true).putStringSet("ss", setOf("x", "y")).commit()
        val before = prefs("prueba").all.toMap()
        val backup = export()

        // Después de la copia, el usuario lo pierde todo.
        library.dao.deleteSong(library.id("Music/a.mp3"))
        image.delete()
        prefs("prueba").edit().clear().putString("sobra", "x").commit()

        assertEquals(ImportResult.OK, import(backup))
        library.restartApp()
        assertEquals("Título mío", library.song("Music/a.mp3").title)
        assertEquals(listOf("Music/a.mp3"), library.playlist("Rock"))
        assertEquals(listOf<Byte>(1, 2, 3), image.readBytes().toList())
        assertEquals(before, prefs("prueba").all.toMap())
    }

    @Test
    fun `importar no toca los permisos de carpetas de este movil`() = dbTest {
        givenLibrary("x")
        prefs(SafStorage.PREFS_NAME).edit().putString("carpeta", "del otro móvil").commit()
        val backup = export()
        prefs(SafStorage.PREFS_NAME).edit().putString("carpeta", "de este").commit()
        assertEquals(ImportResult.OK, import(backup))
        assertEquals("de este", prefs(SafStorage.PREFS_NAME).getString("carpeta", null))
    }

    @Test
    fun `una copia de antes de la v37 trae sus canciones y sus listas txt`() = dbTest {
        givenLibrary("Lo de ahora")
        val old = zip(
            "manifest.json" to """{"format":1,"dbVersion":36}""".toByteArray(),
            "databases/ultimusic.db" to databaseBytes(36),
            "files/playlists/Antigua.txt" to "a.mp3".toByteArray()
        )
        assertEquals(ImportResult.OK, import(old))
        library.restartApp()
        PlaylistRepository(library.context).importLegacyFiles()
        assertEquals("De la copia", library.song("Music/a.mp3").title)
        assertEquals(listOf("Music/a.mp3"), library.playlist("Antigua"))
    }

    // --- Copias que no valen: no pueden tocar nada ---

    private fun assertRejected(expected: ImportResult, file: suspend () -> File) = dbTest {
        givenLibrary("Título mío")
        assertEquals(expected, import(file()))
        library.restartApp()
        assertEquals("Título mío", library.song("Music/a.mp3").title)
        assertEquals(listOf("Music/a.mp3"), library.playlist("Rock"))
        assertTrue(image.exists())
    }

    @Test
    fun `rechaza una copia cortada a la mitad`() = assertRejected(ImportResult.INVALID) {
        val whole = export().readBytes()
        tmp.newFile("cortada.zip").apply { writeBytes(whole.copyOf(whole.size / 2)) }
    }

    @Test
    fun `rechaza un archivo que no es un zip`() = assertRejected(ImportResult.INVALID) {
        tmp.newFile("foto.zip").apply { writeText("no soy un zip") }
    }

    @Test
    fun `rechaza un zip de otra cosa`() = assertRejected(ImportResult.INVALID) { zip("hola.txt" to byteArrayOf(1)) }

    @Test
    fun `rechaza una copia con la base de datos estropeada`() = assertRejected(ImportResult.INVALID) {
        zip("manifest.json" to """{"format":1}""".toByteArray(), "databases/ultimusic.db" to ByteArray(5000) { 7 })
    }

    @Test
    fun `rechaza una copia de una version mas nueva de la app`() = assertRejected(ImportResult.TOO_NEW) {
        val file = File(tmp.newFolder(), "futura.db")
        OldDatabase.create(file, OldDatabase.versions.last()) {}
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { it.version = 9999 }
        zip("manifest.json" to """{"format":1}""".toByteArray(), "databases/ultimusic.db" to file.readBytes())
    }

    @Test
    fun `un zip malicioso no puede escribir fuera de su carpeta`() {
        assertRejected(ImportResult.INVALID) { zip("../../fuera.txt" to byteArrayOf(1)) }
        assertFalse(File(library.context.cacheDir, "../fuera.txt").exists())
    }

    @Test
    fun `una copia no lleva archivos a medio escribir`() = dbTest {
        givenLibrary("x")
        val half = AppStorage.tempFileIn(AppStorage.imagesDir(library.context)).apply { writeText("medio") }
        val names = java.util.zip.ZipFile(export()).use { zip -> zip.entries().toList().map { it.name } }
        assertTrue("files/images/portada.jpg" in names)
        assertTrue(names.none { half.name in it })
        assertTrue(UltiMusicDatabase.DB_NAME in names.map { it.substringAfterLast('/') })
    }
}
