package niaromi.ui.watch

import eu.kanade.tachiyomi.animesource.model.SAnime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SeasonGroupingTest {
    private fun entry(title: String, url: String, season: Double = -1.0) = AnimeTitle(
        pkg = "ext.anime",
        sourceId = 1L,
        anime = SAnime.create().apply {
            this.title = title
            this.url = url
            this.season_number = season
        },
    )

    @Test
    fun groupsMultipleSeasonsOfSameSeries() {
        val s1 = entry("Black Clover", "/bc-1")
        val s2 = entry("Black Clover Season 2", "/bc-2")
        val s3 = entry("Black Clover: 3rd Season", "/bc-3")
        val other = entry("One Piece", "/op")
        val grouped = groupSeries(listOf(s2, s3, s1, other))
        assertEquals(2, grouped.size)
        assertEquals(listOf(s1, s2, s3), grouped.first { it.size == 3 })
    }

    @Test
    fun extractsReadableSeasonLabels() {
        assertEquals("Season 1", seasonLabel("Black Clover", 0))
        assertEquals("Season 2", seasonLabel("Black Clover Season 2", 1))
        assertEquals("Season 2", seasonLabel("Black Clover S2", 1))
        assertEquals("Part 2", seasonLabel("Attack on Titan Part 2", 1))
        assertEquals("Season 2", seasonLabel("Black Clover Season 2 (Sub)", 1))
        assertEquals("Black Clover", baseTitle("Black Clover (TV)"))
        assertEquals("Black Clover", baseTitle("Black Clover Season 2 (Dub)"))
    }

    @Test
    fun groupsLibrarySeasonsAcrossSources() {
        val s1 = entry("Black Clover", "/bc-1")
        val s2OtherSource = AnimeTitle(
            pkg = "ext.other",
            sourceId = 99L,
            anime = SAnime.create().apply {
                title = "Black Clover Season 2"
                url = "/bc-2"
            },
        )
        val grouped = groupLibrarySeries(listOf(s2OtherSource, s1))
        assertEquals(1, grouped.size)
        assertEquals(listOf(s1, s2OtherSource), grouped.single())
    }
}
