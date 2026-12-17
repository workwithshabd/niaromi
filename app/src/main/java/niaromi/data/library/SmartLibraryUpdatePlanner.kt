package niaromi.data.library

import eu.kanade.tachiyomi.source.model.SManga
import niaromi.domain.library.model.LibraryManga
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

internal object SmartLibraryUpdatePlanner {

    private val HOT_READ_WINDOW_MS = 7.days.inWholeMilliseconds
    private val HOT_RELEASE_WINDOW_MS = 14.days.inWholeMilliseconds
    private val QUIET_ONGOING_WINDOW_MS = 30.days.inWholeMilliseconds

    private val CONTINUOUS_HOT_INTERVAL_MS = 20.minutes.inWholeMilliseconds
    private val HOURLY_HOT_INTERVAL_MS = 1.hours.inWholeMilliseconds
    private val STEADY_INTERVAL_MS = 6.hours.inWholeMilliseconds
    private val QUIET_ONGOING_INTERVAL_MS = 24.hours.inWholeMilliseconds
    private val HIATUS_INTERVAL_MS = 3.days.inWholeMilliseconds
    private val COMPLETED_INTERVAL_MS = 7.days.inWholeMilliseconds
    private val LATEST_FEED_SAFETY_SWEEP_MS = 24.hours.inWholeMilliseconds
    private val LATEST_MATCH_MIN_COOLDOWN_MS = 5.minutes.inWholeMilliseconds

    private const val CONTINUOUS_DIRECT_BATCH_LIMIT = 12

    fun planUpdates(
        candidates: List<LibraryManga>,
        lastCheckedByMangaId: Map<Long, Long>,
        latestFeedUrlsBySource: Map<Long, Set<String>?>,
        nowMs: Long,
        fetchWindowUpperBound: Instant,
        isContinuous: Boolean,
    ): List<LibraryManga> {
        val latestMatched = mutableListOf<LibraryManga>()
        val directDue = mutableListOf<Pair<LibraryManga, Long>>()

        candidates.forEach { item ->
            val lastChecked = lastCheckedByMangaId[item.id] ?: 0L
            val elapsedMs = if (lastChecked > 0L) (nowMs - lastChecked).coerceAtLeast(0L) else Long.MAX_VALUE
            val latestUrls = latestFeedUrlsBySource[item.manga.source]

            if (latestUrls != null && normalizeMangaUrl(item.manga.url) in latestUrls) {
                if (elapsedMs >= LATEST_MATCH_MIN_COOLDOWN_MS) {
                    latestMatched.add(item)
                }
                return@forEach
            }

            val baseInterval = requiredCheckIntervalMs(
                item = item,
                nowMs = nowMs,
                fetchWindowUpperBound = fetchWindowUpperBound,
                isContinuous = isContinuous,
            )
            // Sources with a working Latest Updates feed catch fresh drops in 1 request, so non-matching titles
            // only need a periodic safety sweep.
            val effectiveInterval = if (latestUrls != null) {
                maxOf(baseInterval, LATEST_FEED_SAFETY_SWEEP_MS)
            } else {
                baseInterval
            }

            if (elapsedMs >= effectiveInterval) {
                directDue.add(item to lastChecked)
            }
        }

        val prioritizedDirect = directDue
            .sortedWith(
                compareBy<Pair<LibraryManga, Long>> { it.second != 0L }
                    .thenByDescending { (item, _) ->
                        val lastReadMs = item.lastRead?.toEpochMilliseconds()
                        lastReadMs != null && nowMs - lastReadMs <= HOT_READ_WINDOW_MS
                    }
                    .thenBy { it.second }
                    .thenBy { it.first.manga.title },
            )
            .let { sorted -> if (isContinuous) sorted.take(CONTINUOUS_DIRECT_BATCH_LIMIT) else sorted }
            .map { it.first }

        return (latestMatched.sortedBy { it.manga.title } + prioritizedDirect).distinctBy { it.id }
    }

    fun requiredCheckIntervalMs(
        item: LibraryManga,
        nowMs: Long,
        fetchWindowUpperBound: Instant,
        isContinuous: Boolean,
    ): Long {
        val status = item.manga.status.toInt()
        if (status == SManga.COMPLETED || status == SManga.CANCELLED || status == SManga.PUBLISHING_FINISHED) {
            return COMPLETED_INTERVAL_MS
        }
        if (status == SManga.ON_HIATUS) {
            return HIATUS_INTERVAL_MS
        }

        val lastReadMs = item.lastRead?.toEpochMilliseconds()
        val readRecently = lastReadMs != null && nowMs - lastReadMs <= HOT_READ_WINDOW_MS
        val releaseAnchor = item.latestUpload ?: item.chapterFetchedAt ?: item.manga.lastUpdate
        val releaseAgeMs = releaseAnchor?.let { (nowMs - it.toEpochMilliseconds()).coerceAtLeast(0L) }
        val releasedRecently = releaseAgeMs != null && releaseAgeMs <= HOT_RELEASE_WINDOW_MS

        if (readRecently || releasedRecently) {
            return if (isContinuous) CONTINUOUS_HOT_INTERVAL_MS else HOURLY_HOT_INTERVAL_MS
        }

        val nextUpdateMs = item.manga.nextUpdate?.toEpochMilliseconds()
        if (nextUpdateMs != null && nextUpdateMs <= fetchWindowUpperBound.toEpochMilliseconds()) {
            return if (isContinuous) STEADY_INTERVAL_MS else HOURLY_HOT_INTERVAL_MS
        }

        if (releaseAgeMs != null && releaseAgeMs > QUIET_ONGOING_WINDOW_MS) {
            return QUIET_ONGOING_INTERVAL_MS
        }

        return STEADY_INTERVAL_MS
    }

    fun normalizeMangaUrl(url: String): String {
        val trimmed = url.trim().trimEnd('/')
        val withoutScheme = trimmed.substringAfter("://", "")
        return if (withoutScheme.isNotEmpty() && trimmed.startsWith("http", ignoreCase = true)) {
            val slashIndex = withoutScheme.indexOf('/')
            if (slashIndex >= 0) withoutScheme.substring(slashIndex).trimEnd('/') else "/"
        } else {
            trimmed
        }
    }
}
