package com.untar.ultimusic.covers

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CoverArtTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun image(name: String): Uri =
        Uri.fromFile(File(CoverArt.imagesDir(context), name).apply { parentFile?.mkdirs(); writeText(name) })

    // --- Qué carátula toca ---

    @Test
    fun `manda la imagen propia, luego el collage y luego la cancion`() {
        val own = image("propia.jpg")
        val thumbnail = image("miniatura.jpg")
        val group = GroupCoverSource(GroupKind.ALBUM, 7)
        assertEquals(own, CoverArt.cover(context, CoverRef("propia.jpg", group = group)))
        assertEquals(group, CoverArt.cover(context, CoverRef(null, group = group)))
        assertEquals(AudioCover(null, thumbnail), CoverArt.cover(context, CoverRef(null, videoThumbnail = "miniatura.jpg")))
    }

    @Test
    fun `una imagen que ya no existe no corta la cadena`() {
        val group = GroupCoverSource(GroupKind.ARTIST, 7)
        assertEquals(group, CoverArt.cover(context, CoverRef("borrada.jpg", group = group)))
    }

    @Test
    fun `una caratula quitada a proposito no se sustituye por otra`() {
        image("miniatura.jpg")
        val ref = CoverRef(CoverArt.NO_COVER, videoThumbnail = "miniatura.jpg", group = GroupCoverSource(GroupKind.ALBUM, 7))
        assertEquals(AudioCover(null, null), CoverArt.cover(context, ref))
    }

    // --- Nombres de archivo ---

    @Test
    fun `el nombre lleva los artistas y nada que el disco no admita`() {
        assertEquals("AC DC, Otro - Qué", CoverArt.imageBaseName(listOf(" AC DC ", "", "Otro"), "Qué?"))
        assertEquals("Sin artista", CoverArt.imageBaseName(emptyList(), "Sin: artista*"))
    }

    @Test
    fun `un nombre ocupado por otra imagen lleva numero`() {
        assertEquals("a.jpg", CoverArt.reserveFileName(context, "a", "jpg", null))
        image("a.jpg")
        image("a (2).jpg")
        assertEquals("a (3).jpg", CoverArt.reserveFileName(context, "a", "jpg", null))
        assertEquals("a.jpg", CoverArt.reserveFileName(context, "a", "jpg", currentName = "a.jpg"))
    }

    // --- Miniaturas en disco ---

    @Test
    fun `una miniatura guardada se encuentra y sin caratula tambien se recuerda`() {
        assertEquals(CoverThumbs.Lookup.Miss, CoverThumbs.lookup(context, "una"))
        CoverThumbs.store(context, "una", Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888))
        CoverThumbs.storeEmpty(context, "vacia")
        assertTrue(CoverThumbs.lookup(context, "una") is CoverThumbs.Lookup.Hit)
        assertEquals(CoverThumbs.Lookup.Empty, CoverThumbs.lookup(context, "vacia"))
    }
}
