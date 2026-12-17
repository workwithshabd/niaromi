package niaromi.data.library

import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import niaromi.domain.library.model.LibraryManga
import niaromi.domain.manga.model.Manga
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class SmartLibraryUpdatePlannerTest {

    private val now = Instant.parse("2026-12-17T10:00:00Z")
    private val nowMs = now.toEpochMilliseconds()
    private val fetchWindowUpperBound = now + 1.days

    @Test
    fun `skips recently checked titles based on tier cooldown`() {
        val hotRecent = libraryManga(id = 1L, lastRead = now - 2.hours)
        val completed = libraryManga(id = 2L, status = SManga.COMPLETED.toLong(), lastRead = now - 2.hours)
        val quietOngoing = libraryManga(id = 3L, lastUpdate = now - 45.days)

        val planned = SmartLibraryUpdatePlanner.planUpdates(
            candidates = listOf(hotRecent, completed, quietOngoing),
            lastCheckedByMangaId = mapOf(
                1L to (now - 10.minutes).toEpochMilliseconds(),
                2L to (now - 3.days).toEpochMilliseconds(),
                3L to (now - 12.hours).toEpochMilliseconds(),
            ),
            latestFeedUrlsBySource = mapOf(1L to null),
            nowMs = nowMs,
            fetchWindowUpperBound = fetchWindowUpperBound,
            isContinuous = true,
        )

        planned.shouldBeEmpty()
    }

    @Test
    fun `includes LatestUpdates feed matches immediately while deferring non-matching titles`() {
        val updatedTitle = libraryManga(id = 1L, url = "https://example.com/manga/one-piece/")
        val untouchedTitle = libraryManga(id = 2L, url = "/manga/other-series")

        val planned = SmartLibraryUpdatePlanner.planUpdates(
            candidates = listOf(updatedTitle, untouchedTitle),
            lastCheckedByMangaId = mapOf(
                1L to (now - 15.minutes).toEpochMilliseconds(),
                2L to (now - 2.hours).toEpochMilliseconds(),
            ),
            latestFeedUrlsBySource = mapOf(1L to setOf("/manga/one-piece")),
            nowMs = nowMs,
            fetchWindowUpperBound = fetchWindowUpperBound,
            isContinuous = true,
        )

        planned.map { it.id } shouldContainExactly listOf(1L)
    }

    @Test
    fun `falls back to overdue titles prioritized stalest first and capped in continuous mode`() {
        val titles = (1L..16L).map { id ->
            libraryManga(id = id, title = "Series ${id.toString().padStart(2, '0')}")
        }
        val lastChecked = mapOf(
            1L to (now - 8.hours).toEpochMilliseconds(),
            2L to (now - 10.hours).toEpochMilliseconds(),
        )

        val planned = SmartLibraryUpdatePlanner.planUpdates(
            candidates = titles,
            lastCheckedByMangaId = lastChecked,
            latestFeedUrlsBySource = mapOf(1L to null),
            nowMs = nowMs,
            fetchWindowUpperBound = fetchWindowUpperBound,
            isContinuous = true,
        )

        planned.size shouldBe 12
        // Never-checked items (3..14) come before previously checked items (1, 2)
        planned.map { it.id } shouldContainExactly (3L..14L).toList()
    }

    @Test
    fun `normalizes absolute and relative URLs uniformly`() {
        SmartLibraryUpdatePlanner.normalizeMangaUrl("https://example.com/manga/abc/") shouldBe "/manga/abc"
        SmartLibraryUpdatePlanner.normalizeMangaUrl(" /manga/abc/ ") shouldBe "/manga/abc"
    }

    private fun libraryManga(
        id: Long,
        title: String = "Manga $id",
        url: String = "/manga/$id",
        status: Long = SManga.ONGOING.toLong(),
        lastRead: Instant? = null,
        lastUpdate: Instant? = now - 5.days,
    ): LibraryManga = LibraryManga(
        manga = Manga.create().copy(
            id = id,
            source = 1L,
            url = url,
            title = title,
            status = status,
            lastUpdate = lastUpdate,
        ),
        categories = emptyList(),
        totalChapters = 10L,
        readCount = 5L,
        bookmarkCount = 0L,
        latestUpload = lastUpdate,
        chapterFetchedAt = lastUpdate,
        lastRead = lastRead,
    )
}
