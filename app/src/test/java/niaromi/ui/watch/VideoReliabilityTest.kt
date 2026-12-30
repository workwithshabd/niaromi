package niaromi.ui.watch

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SAnimeEpisodeUpdate
import eu.kanade.tachiyomi.animesource.model.SAnimeSeasonUpdate
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class VideoReliabilityTest {
    private val video = Video(videoUrl = "https://media.example.org/secret?token=abc")

    @Test
    fun bothCatalogFormatsPreserveBuildNumbers() {
        val url = repositoryUrl("https://example.org/repo.json")
        val legacy = animeIndex(url) {
            """[{"name":"A","pkg":"x.animeextension.a","apk":"a.apk","version":"16.4","code":4}]""".encodeToByteArray()
        }.single()
        val modern = animeIndex(url) {
            """{"extensionList":{"extensions":[{"name":"A","packageName":"x.animeextension.a",
                "versionCode":4,"versionName":"16.4","resources":{"apkUrl":"a.apk"}}]}}""".encodeToByteArray()
        }.single()
        listOf(legacy, modern).forEach {
            assertEquals(4L, it.code)
            assertEquals("16.4", it.version)
            assertTrue(it.isUpdateFor(3, "publisher"))
            assertFalse(it.isUpdateFor(4, "publisher"))
            assertFalse(it.isUpdateFor(5, "publisher"))
            assertFalse(it.copy(signer = "changed").isUpdateFor(3, "publisher"))
            it.verifyReplacement(3, "publisher", 4, "publisher")
            assertThrows(IllegalArgumentException::class.java) {
                it.verifyReplacement(3, "publisher", 4, "changed")
            }
            assertThrows(IllegalArgumentException::class.java) {
                it.verifyReplacement(3, "publisher", 2, "publisher")
            }
            assertThrows(IllegalArgumentException::class.java) {
                it.verifyReplacement(3, "publisher", 5, "publisher")
            }
        }
    }

    @Test
    fun decoderFallbackRunsOnceAndRespectsOverrides() {
        assertTrue(shouldRetrySoftware(VideoDecoder.Auto, false, true))
        assertFalse(shouldRetrySoftware(VideoDecoder.Auto, true, true))
        assertFalse(shouldRetrySoftware(VideoDecoder.Auto, false, false))
        VideoDecoder.entries.drop(1).forEach { assertFalse(shouldRetrySoftware(it, false, true)) }
        assertEquals("no", VideoDecoder.Software.option)
    }

    @Test
    fun recoverySkipsBrokenAndAlreadyTriedLinks() = runBlocking {
        var loads = 0
        val backup = Video(videoUrl = "https://example.org/backup")
        val streams = StreamSession(mockk<AnimeSource>(), listOf(video)) {
            loads++
            listOf(video, Video(videoUrl = "broken"), backup)
        }
        streams.start(4500)
        assertTrue(streams.recover())
        assertEquals(backup, streams.activeVideo)
        assertFalse(streams.recover())
        assertEquals(1, loads)
    }

    private fun server(status: (okhttp3.Request) -> Int) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test").code(status(request))
            .body("".toResponseBody()).build()
    }.build()

    @Test
    fun headFallbackUsesBoundedRange() {
        val methods = mutableListOf<String>()
        val result = probeServer(
            server {
                methods.add(it.method)
                if (it.method == "HEAD") {
                    405
                } else {
                    assertEquals("bytes=0-0", it.header("Range"))
                    206
                }
            },
            video,
        )
        assertEquals(listOf("HEAD", "GET"), methods)
        assertEquals(206, result.status)
        assertEquals(CheckOutcome.Ok, result.outcome)
        assertEquals(CheckOutcome.Http, probeServer(server { 503 }, video).outcome)
        val client = server { error("unexpected request") }
        assertEquals(CheckOutcome.Unsupported, probeServer(client, Video(videoUrl = "file:///tmp/test")).outcome)
        assertEquals(CheckOutcome.Unsupported, probeServer(client, Video(videoUrl = "http://example.org")).outcome)
    }

    @Test
    fun checksSeasonSearchEpisodeAndFiveServers() = runBlocking {
        val source = mockk<AnimeSource>()
        val title = SAnime.create().apply { fetch_type = FetchType.Seasons }
        val season = SAnime.create()
        val ep = SEpisode.create()
        every { source.getFilterList() } returns AnimeFilterList()
        coEvery { source.getPopularAnime(1) } returns AnimesPage(emptyList(), false)
        coEvery { source.getSearchAnime(1, "private", any()) } returns AnimesPage(listOf(title), false)
        coEvery { source.getAnimeSeasonUpdate(title, emptyList(), false, true) } returns
            SAnimeSeasonUpdate(title, listOf(season))
        coEvery { source.getAnimeEpisodeUpdate(season, emptyList(), false, true) } returns
            SAnimeEpisodeUpdate(season, listOf(ep))
        coEvery { source.getHosterList(ep) } returns listOf(Hoster(videoList = List(7) { video }))
        val results = mutableListOf<VideoCheck>()
        testVideoSource(source, false, "private", server { 200 }, results::add)
        assertEquals(CheckOutcome.Empty, results.first().outcome)
        assertEquals(List(5) { it + 1 }, results.mapNotNull { it.server })
        assertTrue(results.drop(1).all { it.outcome == CheckOutcome.Ok })
        val report = videoReport("0.21.34", 29, "armeabi-v7a", 42, results)
        assertTrue("HTTP 200" in report)
        assertFalse("private" in report || "secret" in report || "abc" in report)
    }

    @Test
    fun failureDetailsNeverLeakAndCancellationPropagates() {
        val results = mutableListOf<VideoCheck>()
        runBlocking {
            videoCheck<Unit>(CheckStage.Load, results::add) { throw NoClassDefFoundError("secret") }
            videoCheck<Unit>(CheckStage.Server, results::add) { throw SSLHandshakeException("secret") }
            videoCheck<Unit>(CheckStage.Server, results::add) { throw UnknownHostException("secret") }
        }
        assertEquals(listOf(CheckOutcome.Incompatible, CheckOutcome.Tls, CheckOutcome.Dns), results.map { it.outcome })
        assertFalse(videoReport("beta", 29, "arm", 1, results).contains("secret"))
        assertThrows(CancellationException::class.java) {
            runBlocking { videoCheck<Unit>(CheckStage.Search, results::add) { throw CancellationException() } }
        }
    }
}
