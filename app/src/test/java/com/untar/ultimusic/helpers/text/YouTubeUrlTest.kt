package com.untar.ultimusic.helpers.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeUrlTest {

    @Test
    fun `reconoce el video en cualquier tipo de enlace`() {
        for (link in listOf(
            ID, "  $ID ", "https://www.youtube.com/watch?v=$ID", "http://youtube.com/watch?v=$ID&t=42s",
            "https://m.youtube.com/watch?list=PL1&v=$ID", "https://music.youtube.com/watch?v=$ID&si=abc",
            "youtube.com/watch?v=$ID", "https://youtu.be/$ID?si=xyz", "youtu.be/$ID", "https://www.youtube.com/shorts/$ID",
            "https://www.youtube.com/embed/$ID?rel=0", "https://www.youtube.com/live/$ID/", "https://www.youtube.com/v/$ID"
        )) assertEquals(link, ID, YouTubeUrl.videoId(link))
    }

    @Test
    fun `lo demas no es un video`() {
        for (link in listOf(
            null, "", "   ", "hola", "https://www.youtube.com/", "https://www.youtube.com/@canal",
            "https://www.youtube.com/watch?v=corto", "https://youtu.be/", "https://ejemplo.test/watch?list=PL1",
            "https://www.youtube.com/playlist?list=PL1234567890"
        )) assertNull(link, YouTubeUrl.videoId(link))
    }

    @Test
    fun `el enlace que se guarda se vuelve a reconocer`() =
        assertEquals(ID, YouTubeUrl.videoId(YouTubeUrl.watchUrl(ID)))

    @Test
    fun `la busqueda va codificada`() =
        assertEquals("https://m.youtube.com/results?search_query=a+%26+b+%C3%B1", YouTubeUrl.searchUrl("a & b ñ"))

    private companion object { const val ID = "dQw4w9WgX_-" }
}
