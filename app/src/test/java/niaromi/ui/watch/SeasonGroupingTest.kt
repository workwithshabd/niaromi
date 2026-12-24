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

    @Test
    fun groupsLibrarySeasonsAcrossSourcesWithYearsTagsAndPunctuation() {
        val s1 = AnimeTitle(
            pkg = "ext.one",
            sourceId = 1L,
            anime = SAnime.create().apply {
                title = "One-Punch Man (2015) [Sub]"
                url = "/opm-1"
            },
        )
        val s2 = AnimeTitle(
            pkg = "ext.two",
            sourceId = 2L,
            anime = SAnime.create().apply {
                title = "One Punch Man Season 2 [Dub]"
                url = "/opm-2"
            },
        )
        val s3 = AnimeTitle(
            pkg = "ext.three",
            sourceId = 3L,
            anime = SAnime.create().apply {
                title = "Black Clover Season 2 (2025)"
                url = "/bc-2"
            },
        )
        val s1Bc = AnimeTitle(
            pkg = "ext.one",
            sourceId = 1L,
            anime = SAnime.create().apply {
                title = "Black Clover Season 1"
                url = "/bc-1"
            },
        )
        val grouped = groupLibrarySeries(listOf(s2, s3, s1, s1Bc))
        assertEquals(2, grouped.size)
        assertEquals(listOf(s1, s2), grouped.first { it.contains(s1) })
        assertEquals(listOf(s1Bc, s3), grouped.first { it.contains(s1Bc) })
    }
}
