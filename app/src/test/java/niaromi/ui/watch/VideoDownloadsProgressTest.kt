package niaromi.ui.watch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class VideoDownloadsProgressTest {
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
