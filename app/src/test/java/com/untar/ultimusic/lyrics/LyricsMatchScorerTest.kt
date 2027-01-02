package com.untar.ultimusic.lyrics

import com.untar.ultimusic.lyrics.LyricsMatchScorer.Companion.ACCEPT_THRESHOLD
import com.untar.ultimusic.lyrics.LyricsMatchScorer.Companion.SURE_THRESHOLD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Que la búsqueda automática no guarde la letra de otra canción. */
class LyricsMatchScorerTest {

    private fun score(title: String, artist: String, foundTitle: String?, foundArtist: String?) =
        LyricsMatchScorer(title, artist).score(foundTitle, foundArtist)

    private fun assertSame(title: String, artist: String, foundTitle: String, foundArtist: String) =
        assertEquals("$title - $artist / $foundTitle - $foundArtist", 1.0, score(title, artist, foundTitle, foundArtist), 0.001)

    @Test
    fun `reconoce la misma cancion escrita de otra forma`() {
        assertSame("Canción", "Björk", "cancion", "BJORK")
        assertSame("Nightcall", "Kavinsky", "Night Call", "Kavinsky")
        assertSame("Night Call", "Kavinsky", "Nightcall", "Kavinsky")
        assertSame("Bohemian Rhapsody", "Queen", "Bohemain Rapsody", "Queen")
        assertSame("Song (Official Video)", "Queen", "Song", "Queen")
        assertSame("夜に駆ける", "YOASOBI", "夜に駆ける", "YOASOBI")
    }

    @Test
    fun `cualquiera de los dos puede llevar colaboradores de mas`() {
        assertSame("Under Pressure", "Queen", "Under Pressure", "Queen & David Bowie")
        assertSame("Under Pressure", "Queen (feat. David Bowie)", "Under Pressure", "Queen")
    }

    @Test
    fun `otra cancion del mismo artista no vale`() {
        assertTrue(score("Hello", "Adele", "Skyfall", "Adele") < ACCEPT_THRESHOLD)
        assertTrue(score("Hello", "Adele", null, null) < ACCEPT_THRESHOLD)
        assertTrue("Las palabras cortas, exactas", score("Hey", "Adele", "Hex", "Adele") < ACCEPT_THRESHOLD)
    }

    @Test
    fun `el mismo titulo de otro artista no es seguro`() =
        assertTrue(score("Hello", "Adele", "Hello", "Lionel Richie") < SURE_THRESHOLD)

    @Test
    fun `una version distinta queda por detras de la normal`() {
        for (version in listOf("Song (Live)", "Song - Remix", "Song (Acoustic)", "Song (Karaoke)")) {
            assertTrue(version, score("Song", "Queen", version, "Queen") < score("Song", "Queen", "Song", "Queen"))
        }
        assertSame("Song (Live)", "Queen", "Song (Live)", "Queen")
        assertSame("Song", "Queen", "Song (Remastered)", "Queen")
    }

    @Test
    fun `titulos que dicen que no hay letra`() {
        for (title in listOf("Song (Instrumental)", "Song [Inst]", "Song - Off Vocal", "Song (off-vocal ver.)", "曲【instrumental】")) {
            assertTrue(title, LyricsMatchScorer.isInstrumentalTitle(title))
        }
        for (title in listOf("Instrumental Love", "Song", "Song (Instant)")) {
            assertFalse(title, LyricsMatchScorer.isInstrumentalTitle(title))
        }
    }

    @Test
    fun `aceleradas y ralentizadas`() {
        assertTrue(LyricsMatchScorer.isDurationModified("Song (Sped Up)"))
        assertTrue(LyricsMatchScorer.isDurationModified("Song", null, "Nightcore"))
        assertFalse(LyricsMatchScorer.isDurationModified("Song", null, "Rock"))
    }
}
