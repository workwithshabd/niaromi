package niaromi.ui.watch

import eu.kanade.tachiyomi.animesource.model.SAnime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EpisodeGroupsTest {
    private fun release(source: Long, number: Int): EpisodeRelease {
        val anime = SAnime.create().apply {
            title = "Sample series"
            url = "/sample"
        }
        return EpisodeRelease(
            AnimeTitle("source", source, anime),
            "$source/$number",
            "Episode $number",
            number.toLong(),
        )
    }

    @Test
    fun newestEpisodeLeadsEachGroupAndSourcesStaySeparate() {
        val latest = release(1, 12)
        val second = release(2, 10)
        val earlier = release(1, 9)
        assertEquals(listOf(listOf(latest, earlier), listOf(second)), groupEpisodes(listOf(latest, second, earlier)))
    }

    @Test
    fun searchMatchesSeriesOrOneEpisodeWithoutChangingTheOriginalList() {
        val series = listOf(release(1, 12), release(1, 11))
        assertEquals(listOf(series), groupEpisodes(series, " SAMPLE "))
        assertEquals(listOf(listOf(series.first())), groupEpisodes(series, "episode 12"))
        assertEquals(emptyList<List<EpisodeRelease>>(), groupEpisodes(series, "absent"))
    }

    @Test
    fun fullCollectionIsNotLimitedToTenPreviewCovers() {
        val episodes = (1L..14L).map { release(it, 4) }
        assertEquals(14, groupEpisodes(episodes).size)
    }
}
