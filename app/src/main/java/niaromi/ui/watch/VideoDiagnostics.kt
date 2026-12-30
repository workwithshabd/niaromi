package niaromi.ui.watch

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

internal enum class CheckStage(val label: String) {
    Trust("Publisher trust"),
    Load("Load extension"),
    Catalog("Popular titles"),
    Search("Search"),
    Seasons("Seasons"),
    Episodes("Episodes"),
    Streams("Stream links"),
    Server("Server"),
}

internal enum class CheckOutcome(val label: String) {
    Ok("OK"),
    Empty("No results"),
    Trust("Review publisher first"),
    Timeout("Timed out"),
    Dns("Host unavailable"),
    Tls("Certificate or TLS error"),
    Incompatible("Incompatible extension"),
    Local("Requires local player"),
    Unsupported("Unsupported link"),
    Http("Server rejected request"),
    Failed("Request failed"),
}

internal data class VideoCheck(
    val stage: CheckStage,
    val outcome: CheckOutcome,
    val millis: Long = 0,
    val count: Int? = null,
    val status: Int? = null,
    val server: Int? = null,
) {
    val title get() = stage.label + (server?.let { " $it" } ?: "")
    val summary get() = listOfNotNull(
        outcome.label,
        count?.let { "$it found" },
        status?.let { "HTTP $it" },
        "$millis ms",
    ).joinToString(" · ")
}

// The report accepts only structured outcomes. Extension strings can contain credentials and private titles.
internal fun videoReport(version: String, api: Int, abi: String, code: Long, results: List<VideoCheck>) =
    buildString {
        appendLine("Niaromi $version · Android API $api · $abi")
        appendLine("Video extension build $code")
        results.forEach { appendLine("${it.title} — ${it.summary}") }
    }

internal suspend fun <T> videoCheck(
    stage: CheckStage,
    report: (VideoCheck) -> Unit,
    server: Int? = null,
    action: suspend () -> T,
): T? {
    val start = System.nanoTime()
    fun elapsed() = (System.nanoTime() - start) / 1_000_000
    val failure = try {
        val value = withTimeout(15_000L) { withContext(Dispatchers.IO) { action() } }
        val size = (value as? Collection<*>)?.size
        val outcome = if (size == 0) CheckOutcome.Empty else CheckOutcome.Ok
        val result = value as? VideoCheck ?: VideoCheck(stage, outcome, count = size)
        report(result.copy(millis = elapsed(), server = server))
        return value
    } catch (e: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        CheckOutcome.Timeout
    } catch (e: CancellationException) {
        throw e
    } catch (_: LinkageError) {
        CheckOutcome.Incompatible
    } catch (e: Exception) {
        when (e) {
            is SocketTimeoutException -> CheckOutcome.Timeout
            is UnknownHostException -> CheckOutcome.Dns
            is SSLException -> CheckOutcome.Tls
            is ReflectiveOperationException -> CheckOutcome.Incompatible
            else -> CheckOutcome.Failed
        }
    }
    report(VideoCheck(stage, failure, elapsed(), server = server))
    return null
}

internal fun probeServer(client: OkHttpClient, video: Video): VideoCheck {
    val stage = CheckStage.Server
    if (video.usesHttpServer()) return VideoCheck(stage, CheckOutcome.Local)
    val url = video.videoUrl.toHttpUrlOrNull() ?: return VideoCheck(stage, CheckOutcome.Unsupported)
    if (!url.isHttps) return VideoCheck(stage, CheckOutcome.Unsupported)
    val probe = client.newBuilder().callTimeout(6, TimeUnit.SECONDS).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()
    val request = Request.Builder().url(url)
    video.headers?.let { request.headers(it) }
    request.removeHeader("Host").removeHeader("Range")
    fun send() = probe.newCall(request.build()).execute().use { it.code }
    request.head()
    var status = send()
    if (status in listOf(400, 403, 405, 501)) {
        request.get().header("Range", "bytes=0-0")
        status = send()
    }
    return VideoCheck(stage, if (status in 200..299) CheckOutcome.Ok else CheckOutcome.Http, status = status)
}

internal suspend fun testVideoSource(
    source: AnimeSource,
    legacy: Boolean,
    query: String,
    client: OkHttpClient,
    report: (VideoCheck) -> Unit,
) {
    val popular = videoCheck(CheckStage.Catalog, report) { source.getPopularAnime(1).animes }
    val title = if (query.isNotBlank()) {
        videoCheck(CheckStage.Search, report) {
            source.getSearchAnime(1, query.trim(), source.getFilterList()).animes
        }
    } else {
        popular
    }?.firstOrNull() ?: return
    val season = if (title.fetch_type == FetchType.Seasons) {
        videoCheck(CheckStage.Seasons, report) {
            source.getAnimeSeasonUpdate(title, emptyList(), false, true).seasons
        }?.firstOrNull() ?: return
    } else {
        title
    }
    val episode = videoCheck(CheckStage.Episodes, report) {
        source.getAnimeEpisodeUpdate(season, emptyList(), false, true).episodes
    }?.firstOrNull() ?: return
    val videos = videoCheck(CheckStage.Streams, report) {
        source.videos(source.streams(episode, legacy))
    } ?: return
    videos.take(5).forEachIndexed { index, video ->
        videoCheck(CheckStage.Server, report, index + 1) {
            probeServer(client, source.resolve(video))
        }
    }
}
