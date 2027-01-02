package com.untar.ultimusic.model

import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySortTest {

    private class Item(
        override val sortName: String,
        override val sortDuration: Long = 0,
        override val sortYear: Int? = null,
        override val sortPopularity: Long? = null,
        override val sortSongCount: Int = 0
    ) : SortableLibraryItem

    private fun List<Item>.by(field: SortField, direction: SortDirection = field.naturalDirection) =
        sortedByOption(SortOption(field, direction)).joinToString(" ") { it.sortName }

    private fun List<Item>.reversedBy(field: SortField) = by(field, field.naturalDirection.opposite())

    @Test
    fun `por nombre no distingue mayusculas`() {
        val items = listOf(Item("b"), Item("C"), Item("a"), Item("B2"))
        assertEquals("a b B2 C", items.by(SortField.NAME))
        assertEquals("C B2 b a", items.reversedBy(SortField.NAME))
    }

    @Test
    fun `duracion y numero de canciones van de mas a menos`() {
        val items = listOf(Item("a", 10, sortSongCount = 3), Item("b", 30, sortSongCount = 1), Item("c", 20, sortSongCount = 2))
        assertEquals("b c a", items.by(SortField.DURATION))
        assertEquals("a c b", items.reversedBy(SortField.DURATION))
        assertEquals("a c b", items.by(SortField.SONG_COUNT))
    }

    @Test
    fun `lo que no tiene ano o popularidad va al final en los dos sentidos, por nombre`() {
        val items = listOf(Item("z"), Item("nuevo", sortYear = 2020), Item("A"), Item("viejo", sortYear = 1970))
        assertEquals("viejo nuevo A z", items.by(SortField.YEAR))
        assertEquals("nuevo viejo A z", items.reversedBy(SortField.YEAR))

        val popular = listOf(Item("z"), Item("poco", sortPopularity = 0), Item("a"), Item("mucho", sortPopularity = 9))
        assertEquals("mucho poco a z", popular.by(SortField.POPULARITY))
        assertEquals("poco mucho a z", popular.reversedBy(SortField.POPULARITY))
    }

    @Test
    fun `los empates se quedan como estaban`() {
        val items = listOf(Item("b", 5), Item("a", 5), Item("c", 9))
        assertEquals("c b a", items.by(SortField.DURATION))
        assertEquals("b a c", items.reversedBy(SortField.DURATION))
        assertEquals("", emptyList<Item>().by(SortField.NAME))
    }

    @Test
    fun `un orden guardado que ya no vale en esa pestana pasa a ser por nombre`() {
        val byYear = SortOption(SortField.YEAR, SortDirection.DESCENDING)
        assertEquals(byYear, LibraryTab.SONGS.sanitize(byYear))
        assertEquals(byYear, LibraryTab.TAG_SONGS.sanitize(byYear))
        assertEquals(SortOption.DEFAULT, LibraryTab.ARTISTS.sanitize(byYear))
        assertEquals(SortOption.DEFAULT, LibraryTab.SONGS.sanitize(SortOption(SortField.SONG_COUNT, SortDirection.ASCENDING)))
    }
}
