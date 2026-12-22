package niaromi.ui.watch

import eu.kanade.tachiyomi.animesource.model.SEpisode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AnimeUpdateTest {
    private fun episode(n: Int, date: Long = 0) = SEpisode.create().apply {
        name = "Episode $n"
        url = "/$n"
        date_upload = date
        episode_number = n.toFloat()
    }

    @Test
    fun reuploadsDoNotDisplaceNewerEpisodesOrCreateDuplicates() {
        val feed = newestEpisodes(listOf(episode(1, 300), episode(3, 200), episode(2, 200), episode(3, 200)))
        assertEquals(listOf("/3", "/2", "/1"), feed.map { it.url })
    }

    @Test
    fun oldReuploadsStayOutsideTheLatestSix() {
        val episodes = (1175..1180).map { episode(it, 200) } + episode(1162, 300)
        assertEquals((1180 downTo 1175).map { "/$it" }, newestEpisodes(episodes).map { it.url })
    }

    @Test
    fun undatedEpisodesAreOrderedByNumber() {
        val feed = newestEpisodes((1..12).map { episode(it) })
        assertEquals(listOf("/12", "/11", "/10", "/9", "/8", "/7"), feed.map { it.url })
    }

    @Test
    fun remoteProgressNeverGoesBackwardsOrBeyondKnownTotal() {
        assertNull(nextProgress(12, 10, 18))
        assertNull(nextProgress(12, 12, 18))
        assertNull(nextProgress(12, 19, 18))
        assertEquals(18, nextProgress(12, 18, 18))
        assertEquals(123, nextProgress(50, 123, 0))
    }

    @Test
    fun specialsAreNotRoundedIntoTrackerEpisodes() {
        assertEquals(0, trackedNumber(4.5f))
        assertEquals(0, trackedNumber(-1f))
        assertEquals(0, trackedNumber(Float.NaN))
        assertEquals(45, trackedNumber(45f))
    }

    @Test
    fun playerTimeIncludesHoursForMovies() {
        assertEquals("01:30", playerTime(90))
        assertEquals("2:03:05", playerTime(7385))
    }
}
