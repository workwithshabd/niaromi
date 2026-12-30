package niaromi.ui.watch

import android.content.Context
import android.net.ConnectivityManager
import androidx.core.net.toUri
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.UUID

internal fun networkKbps(context: Context): Int {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    return manager?.getNetworkCapabilities(manager.activeNetwork)?.linkDownstreamBandwidthKbps
        ?.takeIf { it > 0 } ?: 4500
}

private val pixels = Regex("""(?i)\b(\d{3,4})p\b""")

internal val Video.height: Int
    get() = resolution?.takeIf { it > 0 } ?: pixels.find(videoTitle)?.groupValues?.get(1)?.toIntOrNull() ?: 0

internal val Video.requiredKbps: Int
    get() = bitrate?.takeIf { it > 10000 }?.let { (it / 800).coerceAtLeast(1) } ?: when {
        height >= 2160 -> 25000
        height >= 1440 -> 14000
        height >= 1080 -> 7000
        height >= 720 -> 3500
        height >= 480 -> 1600
        else -> 800
    }

internal fun maxAutoHeight(context: Context): Int {
    val metrics = context.resources.displayMetrics
    val shortEdge = minOf(metrics.widthPixels, metrics.heightPixels)
    val am = context.getSystemService(android.app.ActivityManager::class.java)
    val memInfo = android.app.ActivityManager.MemoryInfo()
    am?.getMemoryInfo(memInfo)
    val lowMemory = am?.isLowRamDevice == true || memInfo.totalMem in 1..(3L * 1024 * 1024 * 1024)
    return when {
        lowMemory || shortEdge in 1..720 -> 720
        shortEdge in 721..1080 -> 1080
        else -> Int.MAX_VALUE
    }
}

internal fun qualityOrder(
    options: List<Video>,
    kbps: Int,
    maxHeight: Int = Int.MAX_VALUE,
): List<Video> = options.sortedWith(
    compareByDescending<Video> { it.requiredKbps <= kbps && it.height <= maxHeight }
        .thenByDescending { it.height <= maxHeight }
        .thenByDescending { if (it.requiredKbps <= kbps && it.height <= maxHeight) it.height else -it.requiredKbps }
        .thenByDescending { it.preferred },
)

internal enum class VideoDecoder(val label: String, val option: String) {
    Auto("Auto", "mediacodec,mediacodec-copy"),
    Hardware("Hardware", "mediacodec"),
    Copy("Hardware · copy", "mediacodec-copy"),
    Software("Software", "no"),
}

internal fun shouldRetrySoftware(decoder: VideoDecoder, retried: Boolean, decoderError: Boolean) =
    decoder == VideoDecoder.Auto && decoderError && !retried

internal class StreamSession(
    private val source: AnimeSource,
    choices: List<Video>,
    private var loadAlternatives: (suspend () -> List<Video>)? = null,
) {
    var choices = choices
        private set

    suspend fun recover(): Boolean {
        while (true) {
            val candidate = nextFallbackChoice()
            if (candidate == null) {
                val load = loadAlternatives ?: return false
                loadAlternatives = null
                choices = (choices + load()).distinctBy(::videoKey)
                continue
            }
            try {
                switchTo(candidate)
                return true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // The failed candidate is already marked tried.
                continue
            }
        }
    }

    val id = UUID.randomUUID().toString()
    lateinit var selected: Video
        private set
    private lateinit var stream: Video
    val activeVideo: Video
        get() = stream
    var automatic = true
    private var maxHeight = Int.MAX_VALUE
    private var lastKbps = 4500
    private val triedKeys = mutableSetOf<String>()
    val label: String
        get() = (if (automatic) "Auto · " else "") +
            if (selected.height > 0) "${selected.height}p" else selected.videoTitle.ifBlank { "Quality" }

    private fun videoKey(video: Video) = "${video.videoTitle}|${video.videoUrl}"

    suspend fun start(kbps: Int, maxHeight: Int = Int.MAX_VALUE) {
        this.maxHeight = maxHeight
        this.lastKbps = kbps
        val ordered = qualityOrder(choices, kbps, maxHeight)
        val resolved = source.firstPlayable(ordered)
        selected = ordered.firstOrNull { it.videoTitle == resolved.videoTitle } ?: ordered.first()
        stream = resolved
        triedKeys.add(videoKey(selected))
        triedKeys.add(videoKey(stream))
    }

    fun nextFallbackChoice(): Video? {
        val ordered = qualityOrder(choices, lastKbps, maxHeight)
        val candidate = ordered.firstOrNull { videoKey(it) !in triedKeys } ?: return null
        triedKeys.add(videoKey(candidate))
        return candidate
    }

    fun adaptiveChoice(kbps: Int, stalled: Boolean): Video? {
        if (selected.height == 0) return null
        val family = pixels.replace(selected.videoTitle, "")
        val alternatives = choices.filter { it.height > 0 && pixels.replace(it.videoTitle, "") == family }
        return if (stalled) {
            alternatives.filter { it.height < selected.height }.maxByOrNull { it.height }
        } else {
            alternatives.filter {
                it.height > selected.height && it.height <= maxHeight && it.requiredKbps <= kbps
            }.maxByOrNull { it.height }
        }
    }

    suspend fun switchTo(video: Video) {
        val resolved = source.firstPlayable(listOf(video))
        resolved.videoUrl.toHttpUrl()
        stream = resolved
        selected = video
        triedKeys.add(videoKey(video))
        triedKeys.add(videoKey(resolved))
    }

    fun intent(context: Context, title: String) =
        videoIntent(context, stream.videoUrl.toHttpUrl().toString().toUri(), title, stream).apply {
            putExtra("session", id)
            putExtra("quality", selected.videoTitle)
        }

    companion object {
        // Extension callbacks and short-lived stream credentials stay in memory for the current player.
        var active: StreamSession? = null
        var pending: PendingStream? = null
        var queue: EpisodeQueue? = null
    }
}

internal class PendingStream(
    val id: String,
    val resolve: suspend () -> StreamSession,
)

internal class EpisodeQueue(
    val seriesTitle: String,
    val seriesEncoded: String,
    val episodes: List<eu.kanade.tachiyomi.animesource.model.SEpisode>,
    val currentEpisodeKey: String,
    val keyFor: (eu.kanade.tachiyomi.animesource.model.SEpisode) -> String,
    val seasons: List<eu.kanade.tachiyomi.animesource.model.SAnime> = emptyList(),
    val activeSeasonUrl: String? = null,
    val resolveEpisode: suspend (eu.kanade.tachiyomi.animesource.model.SEpisode) -> StreamSession,
    val loadSeasonEpisodes: suspend (eu.kanade.tachiyomi.animesource.model.SAnime) -> List<
        eu.kanade.tachiyomi.animesource.model.SEpisode,
        > = { emptyList() },
)
