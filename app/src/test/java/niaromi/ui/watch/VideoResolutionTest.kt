package niaromi.ui.watch

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class VideoResolutionTest {
    @Test
    fun skipsFailedHostAndOrdersPreferredFirst() = runBlocking {
        val source = mockk<AnimeSource>()
        val first = Hoster(hosterUrl = "unavailable")
        coEvery { source.getVideoList(first) } throws IllegalStateException("unavailable")
        val ordinary = Video(videoUrl = "https://example.org/1")
        val preferred = Video(videoUrl = "https://example.org/2", preferred = true)
        val second = Hoster(videoList = listOf(ordinary, preferred))
        assertEquals(listOf(preferred, ordinary), source.videos(listOf(first, second)))
    }

    @Test
    fun fallsBackToAlreadyResolvedStream() = runBlocking {
        val source = mockk<AnimeHttpSource>()
        val broken = Video(videoUrl = "bad")
        val ready =
            Video(videoUrl = "https://example.org/video", headers = Headers.Builder().build(), initialized = true)
        coEvery { source.resolveVideo(broken) } returns null
        assertEquals(ready.videoUrl, source.firstPlayable(listOf(broken, ready)).videoUrl)
        coVerify(exactly = 0) { source.resolveVideo(ready) }
    }

    @Test
    fun quickPlayCancelsUnfinishedHostWhenPreferredIsReady() = runBlocking {
        val source = mockk<AnimeSource>()
        val slow = Hoster(hosterUrl = "slow")
        val best = Video(videoUrl = "https://example.org/preferred", preferred = true)
        coEvery { source.getVideoList(slow) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        val result = kotlinx.coroutines.withTimeout(3000) {
            source.videos(listOf(slow, Hoster(videoList = listOf(best))), quickPlay = true)
        }
        assertEquals(listOf(best), result)
    }

    @Test
    fun quickPlayFallsBackWhenPreferredCannotPlay() = runBlocking {
        val source = mockk<AnimeSource>()
        val first = Video(videoUrl = "missing", preferred = true)
        val fallback = Video(videoUrl = "https://example.org/fallback")
        val result = source.videos(listOf(Hoster(videoList = listOf(first, fallback))), quickPlay = true)
        assertEquals(listOf(fallback), result)
    }

    @Test
    fun progressTracksEpisodeWithinItsSeries() {
        val episode = eu.kanade.tachiyomi.animesource.model.SEpisode.create()
        episode.url = "ep1"
        val key = episodeKey("series", episode)
        assertEquals(false, key == episodeKey("other", episode))
        episode.url = "ep2"
        assertEquals(false, key == episodeKey("series", episode))
    }

    @Test
    fun extensionOptionsLimitAccessToPlaybackSettings() {
        assertEquals(true, validPlayerOption("sub-delay", "0.25"))
        assertEquals(false, validPlayerOption("script", "local.lua"))
        assertEquals(false, validPlayerOption("tls-verify", "no"))
        assertEquals(false, validPlayerOption("referrer", "a\r\nb"))
    }

    @Test
    fun publishesReadyHostsBeforeSlowHostsWithoutChangingFinalRanking() = runBlocking {
        val source = mockk<AnimeSource>()
        val slow = Hoster(hosterUrl = "slow")
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val first = Video(videoUrl = "https://example.org/first")
        val second = Video(videoUrl = "https://example.org/second")
        coEvery { source.getVideoList(slow) } coAnswers {
            gate.await()
            listOf(first)
        }
        val batches = mutableListOf<Video>()
        val result = kotlinx.coroutines.withTimeout(3000) {
            source.videos(listOf(slow, Hoster(videoList = listOf(second)))) {
                batches.addAll(it)
                gate.complete(Unit)
            }
        }
        assertEquals(listOf(second, first), batches)
        assertEquals(listOf(first, second), result)
    }

    @Test
    fun reducesWaitOnSlowConnectionsAndRestoresItAfterRecovery() {
        assertEquals(8, bufferSeconds(11000L))
        assertEquals(4, bufferSeconds(12000L))
        assertEquals(8, bufferSeconds(0L))
    }
}
