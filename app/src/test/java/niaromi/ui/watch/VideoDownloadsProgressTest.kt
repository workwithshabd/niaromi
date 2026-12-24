package niaromi.ui.watch

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoDownloadsProgressTest {
    @Test
    fun classifyStreamKindDetectsPathMimeAndPrefix() {
        assertEquals(StreamKind.Hls, classifyStreamKind("https://cdn.example/master.m3u8?token=abc"))
        assertEquals(StreamKind.Dash, classifyStreamKind("https://cdn.example/manifest.mpd"))
        assertEquals(
            StreamKind.Hls,
            classifyStreamKind("https://cdn.example/proxy?id=1", contentType = "application/vnd.apple.mpegurl"),
        )
        assertEquals(
            StreamKind.Hls,
            classifyStreamKind("https://cdn.example/stream/42", contentType = "text/plain", bodyPrefix = "#EXTM3U\n"),
        )
        assertEquals(
            StreamKind.Dash,
            classifyStreamKind("https://cdn.example/stream/42", contentType = "application/dash+xml"),
        )
        assertEquals(
            StreamKind.Dash,
            classifyStreamKind("https://cdn.example/stream/42", bodyPrefix = "<?xml version=\"1.0\"?><MPD>"),
        )
        assertEquals(
            StreamKind.Direct,
            classifyStreamKind("https://cdn.example/stream/42", contentType = "video/mp4"),
        )
    }

    @Test
    fun parseHlsPlaylistDeduplicatesByteRangeBackingFile() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:4
            #EXTINF:8.0,
            #EXT-X-BYTERANGE:100@0
            https://cdn.example/video.ts
            #EXTINF:7.0,
            #EXT-X-BYTERANGE:200@100
            https://cdn.example/video.ts
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:99999@300
            https://cdn.example/video.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val plan = parseHlsPlaylist(m3u8, "https://cdn.example/index.m3u8".toHttpUrl())
        assertEquals(1, plan.uniqueSegmentCount)
        assertEquals(listOf("https://cdn.example/video.ts" to "seg_00000.ts"), plan.tasks)
        assertTrue(plan.isSingleBackingFile)
    }

    @Test
    fun parseHlsPlaylistKeepsDistinctSegments() {
        val m3u8 = """
            #EXTM3U
            #EXTINF:4.0,
            seg0.ts
            #EXTINF:4.0,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val plan = parseHlsPlaylist(m3u8, "https://cdn.example/sub/index.m3u8".toHttpUrl())
        assertEquals(2, plan.uniqueSegmentCount)
        assertFalse(plan.isSingleBackingFile)
        assertEquals("https://cdn.example/sub/seg0.ts" to "seg_00000.ts", plan.tasks[0])
        assertEquals("https://cdn.example/sub/seg1.ts" to "seg_00001.ts", plan.tasks[1])
    }

    @Test
    fun dashProgressWeightsVideoByBandwidth() {
        val pct = dashProgressPercent(
            videoDone = 810,
            videoTotal = 2118,
            videoBandwidth = 7_200_000L,
            audioDone = 0,
            audioTotal = 2118,
            audioBandwidth = 183_000L,
        )
        assertEquals(37, pct)
    }

    @Test
    fun dashProgressFallsBackToVideoHeavyWeightsWhenBandwidthMissing() {
        val pct = dashProgressPercent(
            videoDone = 50,
            videoTotal = 100,
            videoBandwidth = 0L,
            audioDone = 0,
            audioTotal = 100,
            audioBandwidth = 0L,
        )
        assertEquals(47, pct)
    }

    @Test
    fun dashProgressHandlesSingleTrackAndEmptyState() {
        assertEquals(
            -1,
            dashProgressPercent(
                videoDone = 0,
                videoTotal = 100,
                videoBandwidth = 5_000_000L,
                audioDone = 0,
                audioTotal = 100,
                audioBandwidth = 128_000L,
            ),
        )
        assertEquals(
            50,
            dashProgressPercent(
                videoDone = 50,
                videoTotal = 100,
                videoBandwidth = 0L,
                audioDone = 0,
                audioTotal = 0,
                audioBandwidth = 0L,
            ),
        )
    }

    @Test
    fun formatDownloadSpeedFormatsUnits() {
        assertNull(formatDownloadSpeed(0L))
        assertNull(formatDownloadSpeed(-10L))
        assertEquals("512 B/s", formatDownloadSpeed(512L))
        assertEquals("640 KB/s", formatDownloadSpeed(640L * 1024L))
        assertEquals("2.5 MB/s", formatDownloadSpeed((2.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun speedTrackerIgnoresResumedBaselineAndSmoothsRate() {
        val tracker = DownloadSpeedTracker(minWindowMs = 250L)
        assertNull(tracker.sample(bytes = 500L * 1024L * 1024L, nowMs = 1_000L))
        assertEquals(
            "2.0 MB/s",
            tracker.sample(bytes = 502L * 1024L * 1024L, nowMs = 2_000L),
        )
        assertEquals(
            "2.7 MB/s",
            tracker.sample(bytes = 506L * 1024L * 1024L, nowMs = 3_000L),
        )
        tracker.reset()
        assertNull(tracker.sample(bytes = 10L * 1024L, nowMs = 4_000L))
    }
}
