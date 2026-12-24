package niaromi.ui.explore

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MixExploreTest {
    @Test
    fun eachTenKeepsSevenBooksAndThreeVideosInSourceOrder() {
        val books = (1..70).map { "book$it" }
        val videos = (1..30).map { "video$it" }
        val mixed = mixExplore(books, videos)
        mixed.chunked(10).forEach { group -> assertEquals(7, group.count { it.startsWith("book") }) }
        assertEquals(books, mixed.filter { it.startsWith("book") })
        assertEquals(videos, mixed.filter { it.startsWith("video") })
        assertEquals(mixed.take(20), mixExplore(books.take(14), videos.take(6)))
    }

    @Test
    fun shortSourcesLeaveNoGaps() {
        assertEquals(listOf(1, 3, 2), mixExplore(listOf(1, 2), listOf(3)))
        assertEquals(listOf(1, 2), mixExplore(emptyList(), listOf(1, 2)))
        assertEquals(listOf(1, 2), mixExplore(listOf(1, 2), emptyList()))
    }

    @Test
    fun searchMatchScorePrioritizesExactThenPrefixThenContains() {
        assertEquals(3, searchMatchScore("One Piece", "one piece"))
        assertEquals(3, searchMatchScore("Solo Leveling: Arise", "solo leveling arise"))
        assertEquals(2, searchMatchScore("One Piece Film Red", "one piece"))
        assertEquals(1, searchMatchScore("The One Piece Remake", "one piece"))
        assertEquals(0, searchMatchScore("Naruto", "one piece"))
        assertEquals(0, searchMatchScore("One Piece", "   "))
    }
}
