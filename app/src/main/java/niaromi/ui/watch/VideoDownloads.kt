package niaromi.ui.watch

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.util.Xml
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.arthenica.ffmpegkit.StatisticsCallback
import eu.kanade.tachiyomi.animesource.model.HttpServer
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import niaromi.app.di.appGraph
import niaromi.core.common.util.system.logcat
import niaromi.data.notification.Notifications
import niaromi.util.lang.Hash
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class VideoDownloadStatus {
    Queued,
    Downloading,
    Saving,
    Failed,
}

data class VideoDownloadRecord(
    val episodeKey: String,
    val title: String,
    val status: VideoDownloadStatus,
    val progress: Int = -1,
    val error: String? = null,
    val workId: String? = null,
    val speed: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

internal enum class StreamKind {
    Direct,
    Hls,
    Dash,
}

internal fun classifyStreamKind(
    url: String,
    contentType: String? = null,
    bodyPrefix: String? = null,
): StreamKind {
    val lowerPath = url.substringBefore('?').lowercase()
    val mime = contentType.orEmpty().lowercase()
    val head = bodyPrefix.orEmpty().trimStart()
    return when {
        lowerPath.endsWith(".m3u8") ||
            lowerPath.endsWith(".m3u") ||
            mime.contains("mpegurl") ||
            head.startsWith("#EXTM3U") -> StreamKind.Hls
        lowerPath.endsWith(".mpd") ||
            mime.contains("dash+xml") ||
            head.startsWith("<MPD", ignoreCase = true) ||
            (head.startsWith("<?xml", ignoreCase = true) && head.contains("<MPD", ignoreCase = true)) -> StreamKind.Dash
        else -> StreamKind.Direct
    }
}

internal data class HlsPlaylistPlan(
    val tasks: List<Pair<String, String>>,
    val uniqueSegmentCount: Int,
    val rewrittenPlaylist: String,
    val isSingleBackingFile: Boolean,
)

// Deduplicate segment URLs so #EXT-X-BYTERANGE playlists download each backing file once instead of per range.
internal fun parseHlsPlaylist(text: String, baseUrl: HttpUrl): HlsPlaylistPlan {
    val lines = text.lines()
    val uriAttr = Regex("""URI="([^"]+)"""")
    val tasks = mutableListOf<Pair<String, String>>()
    val keyFiles = mutableMapOf<String, String>()
    val mapFiles = mutableMapOf<String, String>()
    val segmentFiles = mutableMapOf<String, String>()
    var hasByteRange = false
    val rewritten = StringBuilder(text.length + 1024)

    for (raw in lines) {
        val line = raw.trim()
        when {
            line.startsWith("#EXT-X-BYTERANGE:") -> {
                hasByteRange = true
                rewritten.append(raw).append('\n')
            }
            line.startsWith("#EXT-X-KEY:") && uriAttr.containsMatchIn(line) -> {
                val match = uriAttr.find(line)!!
                val resolved = (baseUrl.resolve(match.groupValues[1]) ?: error("Invalid key URI")).toString()
                val fileName = keyFiles.getOrPut(resolved) {
                    "key_${keyFiles.size}.key".also { tasks.add(resolved to it) }
                }
                rewritten.append(line.replace(match.value, "URI=\"$fileName\"")).append('\n')
            }
            line.startsWith("#EXT-X-MAP:") && uriAttr.containsMatchIn(line) -> {
                val match = uriAttr.find(line)!!
                val resolved = (baseUrl.resolve(match.groupValues[1]) ?: error("Invalid init segment URI")).toString()
                val fileName = mapFiles.getOrPut(resolved) {
                    "init_${mapFiles.size}.mp4".also { tasks.add(resolved to it) }
                }
                rewritten.append(line.replace(match.value, "URI=\"$fileName\"")).append('\n')
            }
            line.isNotEmpty() && !line.startsWith("#") -> {
                val resolved = (baseUrl.resolve(line) ?: error("Invalid segment URI")).toString()
                val fileName = segmentFiles.getOrPut(resolved) {
                    "seg_${segmentFiles.size.toString().padStart(5, '0')}.ts".also { tasks.add(resolved to it) }
                }
                rewritten.append(fileName).append('\n')
            }
            else -> rewritten.append(raw).append('\n')
        }
    }
    return HlsPlaylistPlan(
        tasks = tasks,
        uniqueSegmentCount = segmentFiles.size,
        rewrittenPlaylist = rewritten.toString(),
        isSingleBackingFile = hasByteRange && keyFiles.isEmpty() && mapFiles.isEmpty() && segmentFiles.size == 1,
    )
}

internal fun dashProgressPercent(
    videoDone: Int,
    videoTotal: Int,
    videoBandwidth: Long,
    audioDone: Int,
    audioTotal: Int,
    audioBandwidth: Long,
): Int {
    if (videoTotal <= 0 && audioTotal <= 0) return -1
    if (videoDone <= 0 && audioDone <= 0) return -1
    val hasVideo = videoTotal > 0
    val hasAudio = audioTotal > 0
    val videoWeight: Double
    val audioWeight: Double
    when {
        hasVideo && hasAudio && videoBandwidth > 0L && audioBandwidth > 0L -> {
            videoWeight = videoBandwidth.toDouble() * videoTotal
            audioWeight = audioBandwidth.toDouble() * audioTotal
        }
        hasVideo && hasAudio -> {
            // Video streams typically dominate file size when the MPD omits bandwidth.
            videoWeight = 0.95
            audioWeight = 0.05
        }
        hasVideo -> {
            videoWeight = 1.0
            audioWeight = 0.0
        }
        else -> {
            videoWeight = 0.0
            audioWeight = 1.0
        }
    }
    val totalWeight = videoWeight + audioWeight
    if (totalWeight <= 0.0) return -1
    val videoFraction = if (hasVideo) (videoDone.toDouble() / videoTotal).coerceIn(0.0, 1.0) else 0.0
    val audioFraction = if (hasAudio) (audioDone.toDouble() / audioTotal).coerceIn(0.0, 1.0) else 0.0
    return (((videoFraction * videoWeight + audioFraction * audioWeight) / totalWeight) * 100.0)
        .toInt()
        .coerceIn(0, 100)
}

internal fun formatDownloadSpeed(bytesPerSec: Long): String? = when {
    bytesPerSec <= 0L -> null
    bytesPerSec >= 1024L * 1024L -> "%.1f MB/s".format(bytesPerSec / (1024.0 * 1024.0))
    bytesPerSec >= 1024L -> "${bytesPerSec / 1024L} KB/s"
    else -> "$bytesPerSec B/s"
}

internal class DownloadSpeedTracker(private val minWindowMs: Long = 250L) {
    private var lastBytes = -1L
    private var lastTimeMs = -1L
    private var smoothedBps = 0.0

    @Synchronized
    fun reset() {
        lastBytes = -1L
        lastTimeMs = -1L
        smoothedBps = 0.0
    }

    @Synchronized
    fun sample(bytes: Long, nowMs: Long = System.currentTimeMillis()): String? {
        if (bytes < 0L) return formatDownloadSpeed(smoothedBps.toLong())
        if (lastBytes < 0L || bytes < lastBytes) {
            lastBytes = bytes
            lastTimeMs = nowMs
            return null
        }
        val dt = nowMs - lastTimeMs
        if (dt >= minWindowMs) {
            val instant = ((bytes - lastBytes) * 1000.0) / dt
            smoothedBps = if (smoothedBps <= 0.0) instant else 0.35 * instant + 0.65 * smoothedBps
            lastBytes = bytes
            lastTimeMs = nowMs
        }
        return formatDownloadSpeed(smoothedBps.toLong())
    }
}

internal class VideoDownloadStore(context: Context) {
    private val prefs = context.getSharedPreferences("watch_downloads", Context.MODE_PRIVATE)
    private val jobsPrefs = context.getSharedPreferences("watch_download_jobs", Context.MODE_PRIVATE)
    private val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir, "offline")

    fun ensureDir(): File {
        dir.mkdirs()
        // Keep offline episodes out of device gallery apps.
        val nomedia = File(dir, ".nomedia")
        if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
        return dir
    }

    fun availableSpaceBytes(): Long = ensureDir().usableSpace

    fun targetFile(key: String, ext: String = "mp4"): File =
        File(ensureDir(), "${Hash.sha256(key).take(24)}.$ext")

    fun tempFile(key: String, ext: String = "mp4"): File =
        File(ensureDir(), "${Hash.sha256(key).take(24)}.$ext.part")

    fun file(key: String): File? {
        val path = prefs.getString(key, null) ?: return null
        val saved = File(path)
        return saved.takeIf { it.isFile && it.length() > 0L }
    }

    fun isDownloaded(key: String) = file(key) != null

    fun save(key: String, file: File) {
        prefs.edit { putString(key, file.absolutePath) }
        removeJob(key)
    }

    fun remove(key: String) {
        prefs.getString(key, null)?.let { File(it).delete() }
        tempFile(key, "mp4").delete()
        tempFile(key, "mkv").delete()
        targetFile(key, "mp4").delete()
        targetFile(key, "mkv").delete()
        prefs.edit { remove(key) }
        removeJob(key)
    }

    fun putJob(record: VideoDownloadRecord) {
        val obj = JSONObject()
            .put("key", record.episodeKey)
            .put("title", record.title)
            .put("status", record.status.name)
            .put("progress", record.progress)
            .put("error", record.error.orEmpty())
            .put("workId", record.workId.orEmpty())
            .put("speed", record.speed.orEmpty())
            .put("updatedAt", record.updatedAt)
        jobsPrefs.edit { putString(record.episodeKey, obj.toString()) }
        jobsVersion.value++
    }

    fun getJob(key: String): VideoDownloadRecord? {
        val raw = jobsPrefs.getString(key, null) ?: return null
        return parseJob(raw)
    }

    fun allJobs(): List<VideoDownloadRecord> = jobsPrefs.all.values
        .mapNotNull { (it as? String)?.let(::parseJob) }
        .sortedByDescending { it.updatedAt }

    fun removeJob(key: String) {
        jobsPrefs.edit { remove(key) }
        jobsVersion.value++
    }

    private fun parseJob(raw: String): VideoDownloadRecord? = runCatching {
        val obj = JSONObject(raw)
        VideoDownloadRecord(
            episodeKey = obj.getString("key"),
            title = obj.optString("title", "Video"),
            status = VideoDownloadStatus.valueOf(obj.optString("status", VideoDownloadStatus.Queued.name)),
            progress = obj.optInt("progress", -1),
            error = obj.optString("error").ifBlank { null },
            workId = obj.optString("workId").ifBlank { null },
            speed = obj.optString("speed").ifBlank { null },
            updatedAt = obj.optLong("updatedAt", 0L),
        )
    }.getOrNull()

    companion object {
        private val jobsVersion = MutableStateFlow(0)

        fun observeQueue(context: Context): Flow<List<VideoDownloadRecord>> {
            val store = VideoDownloadStore(context)
            val workFlow = WorkManager.getInstance(context)
                .getWorkInfosByTagFlow(VideoDownloadWorker.TAG)
            return combine(workFlow, jobsVersion) { infos, _ ->
                val byWorkId = infos.associateBy { it.id.toString() }
                val activeByKey = mutableMapOf<String, VideoDownloadRecord>()
                infos.forEach { info ->
                    if (info.state == WorkInfo.State.ENQUEUED ||
                        info.state == WorkInfo.State.RUNNING ||
                        info.state == WorkInfo.State.BLOCKED
                    ) {
                        val key = info.progress.getString(VideoDownloadWorker.KEY_EPISODE)
                            ?: return@forEach
                        val title = info.progress.getString(VideoDownloadWorker.KEY_TITLE).orEmpty()
                            .ifBlank { store.getJob(key)?.title ?: "Video" }
                        val progress = info.progress.getInt(VideoDownloadWorker.KEY_PROGRESS, -1)
                        val stage = info.progress.getString(VideoDownloadWorker.KEY_STATUS)
                        val speed = info.progress.getString(VideoDownloadWorker.KEY_SPEED)?.ifBlank { null }
                        val status = when {
                            info.state == WorkInfo.State.ENQUEUED || info.state == WorkInfo.State.BLOCKED ->
                                VideoDownloadStatus.Queued
                            stage == VideoDownloadStatus.Saving.name -> VideoDownloadStatus.Saving
                            else -> VideoDownloadStatus.Downloading
                        }
                        activeByKey[key] = VideoDownloadRecord(
                            episodeKey = key,
                            title = title,
                            status = status,
                            progress = progress,
                            workId = info.id.toString(),
                            speed = speed,
                        )
                    }
                }
                val persisted = store.allJobs()
                persisted.forEach { job ->
                    val info = job.workId?.let(byWorkId::get)
                    if (job.episodeKey in activeByKey) return@forEach
                    if (info?.state == WorkInfo.State.CANCELLED || info?.state == WorkInfo.State.SUCCEEDED) {
                        return@forEach
                    }
                    if (job.status == VideoDownloadStatus.Failed ||
                        info?.state == WorkInfo.State.FAILED ||
                        info?.state == WorkInfo.State.RUNNING ||
                        info?.state == WorkInfo.State.ENQUEUED ||
                        (info == null && job.workId == null)
                    ) {
                        val status = if (info?.state == WorkInfo.State.FAILED) {
                            VideoDownloadStatus.Failed
                        } else {
                            job.status
                        }
                        activeByKey[job.episodeKey] = job.copy(status = status)
                    }
                }
                activeByKey.values.sortedByDescending { it.updatedAt }
            }
        }
    }
}

class VideoDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val store = VideoDownloadStore(context)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val key = inputData.getString(KEY_EPISODE) ?: return@withContext Result.failure()
        val title = inputData.getString(KEY_TITLE).orEmpty().ifBlank { "Video" }
        val inputUrl = inputData.getString(KEY_URL)
        val inputHeadersJson = inputData.getString(KEY_HEADERS)
        val inputAudio = inputData.getString(KEY_AUDIO)
        val inputSubtitlesJson = inputData.getString(KEY_SUBTITLES)
        val inputStreamArgsJson = inputData.getString(KEY_STREAM_ARGS)
        val inputVideoArgsJson = inputData.getString(KEY_VIDEO_ARGS)
        val inputLocalServer = inputData.getBoolean(KEY_LOCAL_SERVER, false)
        val seriesEncoded = inputData.getString(KEY_SERIES)
        val episodeUrl = inputData.getString(KEY_EPISODE_URL)
        val episodeName = inputData.getString(KEY_EPISODE_NAME).orEmpty()
        val episodeNumber = inputData.getFloat(KEY_EPISODE_NUMBER, -1f)
        val legacy = inputData.getBoolean(KEY_LEGACY, false)
        val kbps = inputData.getInt(KEY_KBPS, 4500)
        val maxHeight = inputData.getInt(KEY_MAX_HEIGHT, Int.MAX_VALUE)
        val notificationId = -2000 - (key.hashCode() and 0x7FFF)
        val cancelIntent = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)

        val mp4Temp = store.tempFile(key, "mp4")
        val mkvTemp = store.tempFile(key, "mkv")
        val subsDir = File(store.ensureDir(), "${Hash.sha256(key).take(24)}.subs")
        var server: HttpServer? = null

        suspend fun report(
            status: VideoDownloadStatus,
            percent: Int?,
            text: String,
            speed: String? = null,
        ) {
            val pct = percent?.takeIf { it >= 0 }?.coerceIn(0, 100) ?: -1
            store.putJob(
                VideoDownloadRecord(
                    episodeKey = key,
                    title = title,
                    status = status,
                    progress = pct,
                    workId = id.toString(),
                    speed = speed,
                ),
            )
            setProgress(
                workDataOf(
                    KEY_EPISODE to key,
                    KEY_TITLE to title,
                    KEY_STATUS to status.name,
                    KEY_PROGRESS to pct,
                    KEY_SPEED to speed.orEmpty(),
                ),
            )
            val builder = NotificationCompat.Builder(applicationContext, Notifications.CHANNEL_DOWNLOADER_PROGRESS)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
            if (pct >= 0) {
                builder.setProgress(100, pct, false)
            } else {
                builder.setProgress(0, 0, true)
            }
            val notification = builder.build()
            notifications?.notify(notificationId, notification)
            // Keep large/slow downloads alive past WorkManager's 10-minute background limit.
            runCatching {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    ForegroundInfo(notificationId, notification)
                }
                setForeground(info)
            }
        }

        fun finishNotification(success: Boolean, message: String) {
            val channel = if (success) {
                Notifications.CHANNEL_DOWNLOADER_PROGRESS
            } else {
                Notifications.CHANNEL_DOWNLOADER_ERROR
            }
            val icon = if (success) {
                android.R.drawable.stat_sys_download_done
            } else {
                android.R.drawable.stat_notify_error
            }
            val notification = NotificationCompat.Builder(applicationContext, channel)
                .setSmallIcon(icon)
                .setContentTitle(title)
                .setContentText(message)
                .setAutoCancel(true)
                .build()
            notifications?.notify(notificationId, notification)
        }

        try {
            mp4Temp.delete()
            mkvTemp.delete()
            subsDir.deleteRecursively()
            val freeBytes = store.availableSpaceBytes()
            check(freeBytes <= 0L || freeBytes >= MIN_DISK_SPACE) {
                "Not enough storage space (need at least 200 MB free)"
            }
            report(VideoDownloadStatus.Downloading, -1, "Starting download…")
            var resolvedSource: AnimeHttpSource? = null
            var resolvedHosts: List<eu.kanade.tachiyomi.animesource.model.Hoster> = emptyList()
            var resolvedInterface: eu.kanade.tachiyomi.animesource.AnimeSource? = null
            var expandedAllHosts = false
            val triedVideoUrls = mutableSetOf<String>()
            var streamSession: StreamSession? = null
            var rawUrl = inputUrl
            var headersJson = inputHeadersJson
            var rawAudio = inputAudio
            var subtitlesJson = inputSubtitlesJson
            var streamArgsJson = inputStreamArgsJson
            var videoArgsJson = inputVideoArgsJson
            var localServer = inputLocalServer
            // Resolve inside the worker so any extension-owned loopback HttpServer stays alive for FFmpeg.
            if (rawUrl.isNullOrBlank() && !episodeUrl.isNullOrBlank() && !seriesEncoded.isNullOrBlank()) {
                report(VideoDownloadStatus.Downloading, -1, "Finding stream…")
                val animeTitle = decodeTitle(seriesEncoded)
                val extensions = AnimeExtensions(applicationContext)
                val plugin = extensions.installed().first { it.pkg == animeTitle.pkg && extensions.trusted(it) }
                val source = extensions.sources(plugin).first { it.id == animeTitle.sourceId }
                resolvedInterface = source
                resolvedSource = source as? AnimeHttpSource
                val ep = SEpisode.create().apply {
                    url = episodeUrl
                    name = episodeName
                    episode_number = episodeNumber
                }
                val hosts = source.streams(ep, legacy)
                resolvedHosts = hosts
                val videos = source.videos(hosts, quickPlay = true)
                check(videos.isNotEmpty()) { "No streams for this episode" }
                streamSession = StreamSession(source, videos).also { it.start(kbps, maxHeight) }
            }

            fun applyVideo(video: Video) {
                triedVideoUrls.add("${video.videoTitle}|${video.videoUrl}")
                rawUrl = video.videoUrl
                headersJson = encodeHeaders(video.headers)
                rawAudio = video.audioTracks.firstOrNull {
                    it.url.startsWith("http://") || it.url.startsWith("https://")
                }?.url
                subtitlesJson = encodePairList(
                    video.subtitleTracks
                        .filter { it.url.startsWith("http://") || it.url.startsWith("https://") }
                        .map { it.url to it.lang },
                )
                streamArgsJson = encodePairList(video.ffmpegStreamArgs)
                videoArgsJson = encodePairList(video.ffmpegVideoArgs)
                localServer = video.usesHttpServer()
            }
            streamSession?.activeVideo?.let(::applyVideo)

            val hlsDir = File(mp4Temp.parentFile, "${mp4Temp.nameWithoutExtension}.hls")
            val dashDir = File(mp4Temp.parentFile, "${mp4Temp.nameWithoutExtension}.dash")
            var succeeded = false
            var resultFile: File? = null
            var targetExt = "mp4"
            var lastError: Throwable? = null

            while (true) {
                try {
                    val finalRawUrl = rawUrl?.takeIf { it.isNotBlank() } ?: error("Stream URL unavailable")
                    if (localServer && !seriesEncoded.isNullOrBlank()) {
                        val httpSource = resolvedSource ?: run {
                            val animeTitle = decodeTitle(seriesEncoded)
                            val extensions = AnimeExtensions(applicationContext)
                            val plugin = extensions.installed().first {
                                it.pkg == animeTitle.pkg && extensions.trusted(it)
                            }
                            extensions.sources(plugin).first { it.id == animeTitle.sourceId } as AnimeHttpSource
                        }
                        if (server == null) {
                            val local = httpSource.createHttpServer()
                            if (local != null) {
                                server = local
                                if (!local.isRunning()) local.start()
                            }
                        }
                    }
                    val port = server?.listeningPort?.takeIf { it > 0 }
                    fun rewrite(u: String): String =
                        if (port != null) {
                            u.replace(LOCAL_PLACEHOLDER, "http://127.0.0.1:$port")
                        } else {
                            u
                        }

                    val url = rewrite(finalRawUrl)
                    val audioUrl = rawAudio?.let(::rewrite)
                    val headerMap = parseHeaders(headersJson)
                    val streamArgs = parsePairList(streamArgsJson)
                    val videoArgs = parsePairList(videoArgsJson)
                    val subtitleTracks = parsePairList(subtitlesJson).map { (subUrl, lang) -> rewrite(subUrl) to lang }
                    val localSubs = if (subtitleTracks.isNotEmpty()) {
                        downloadSubtitles(subtitleTracks, headerMap, subsDir)
                    } else {
                        emptyList()
                    }
                    val kind = detectStreamKind(url, headerMap)
                    val isHls = kind == StreamKind.Hls
                    val isDash = kind == StreamKind.Dash
                    val isSeparateAudio = audioUrl != null
                    val adaptive = isHls || isDash || isSeparateAudio || localServer
                    val urlSummary =
                        url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}${it.encodedPath}" }
                            ?: url.substringBefore('?')
                    logcat(LogPriority.INFO) {
                        "VideoDownload start '$title' url=$urlSummary kind=$kind adaptive=$adaptive " +
                            "hls=$isHls dash=$isDash audio=$isSeparateAudio subs=${localSubs.size} " +
                            "localServer=$localServer"
                    }

                    if (!adaptive && localSubs.isEmpty()) {
                        targetExt = "mp4"
                        resultFile = mp4Temp
                        var lastReportedAt = 0L
                        val speedTracker = DownloadSpeedTracker()
                        downloadDirect(url, headerMap, mp4Temp) { percent, bytes ->
                            val now = System.currentTimeMillis()
                            if (percent == 100 || now - lastReportedAt >= 500L) {
                                lastReportedAt = now
                                val speed = speedTracker.sample(bytes, now)
                                val details = listOfNotNull(
                                    percent?.let { "$it%" },
                                    speed,
                                ).joinToString(" · ")
                                report(
                                    VideoDownloadStatus.Downloading,
                                    percent,
                                    if (details.isNotEmpty()) "Downloading… $details" else "Downloading…",
                                    speed = speed,
                                )
                            }
                        }
                    } else if (isDash && (url.startsWith("https://") || url.startsWith("http://"))) {
                        val lastReportedAt = AtomicLong(0L)
                        val speedTracker = DownloadSpeedTracker()
                        val dashResult = downloadDashToLocal(url, headerMap, dashDir) { percent, bytes ->
                            val now = System.currentTimeMillis()
                            val prev = lastReportedAt.get()
                            if (percent == 100 || (now - prev >= 500L && lastReportedAt.compareAndSet(prev, now))) {
                                val speed = speedTracker.sample(bytes, now)
                                val mb = "%.1f".format(bytes / (1024.0 * 1024.0))
                                val details = listOfNotNull(
                                    if (percent >= 0) "$percent%" else null,
                                    speed,
                                    "$mb MB",
                                ).joinToString(" · ")
                                report(
                                    VideoDownloadStatus.Downloading,
                                    percent.takeIf { it >= 0 },
                                    "Downloading… $details",
                                    speed = speed,
                                )
                            }
                        }
                        if (dashResult != null) {
                            val separateAudioPath = if (dashResult.audio != null) {
                                dashResult.audio.absolutePath
                            } else {
                                audioUrl
                            }
                            val audioIsRemote = separateAudioPath?.let {
                                it.startsWith("http://") || it.startsWith("https://")
                            } == true
                            report(VideoDownloadStatus.Saving, 100, "Finalizing video…")
                            val remuxed = remuxWithFallbacks(
                                url = dashResult.video.absolutePath,
                                audioUrl = separateAudioPath,
                                headers = if (audioIsRemote) headerMap else emptyMap(),
                                mp4Temp = mp4Temp,
                                mkvTemp = mkvTemp,
                                isHls = false,
                                caFile = if (audioIsRemote) ensureCaBundle(applicationContext) else null,
                                localOnly = !audioIsRemote,
                                subtitles = localSubs,
                                streamArgs = streamArgs,
                                videoArgs = videoArgs,
                                knownDurationMs = dashResult.durationMs,
                                onProgress = { pct, _ ->
                                    report(
                                        VideoDownloadStatus.Saving,
                                        pct,
                                        if (pct >= 0) "Finalizing… $pct%" else "Finalizing…",
                                    )
                                },
                            )
                            resultFile = remuxed.first
                            targetExt = remuxed.second
                        } else {
                            report(VideoDownloadStatus.Downloading, null, "Preparing stream…")
                            val caFile = ensureCaBundle(applicationContext)
                            var lastAt = 0L
                            val speedTracker = DownloadSpeedTracker()
                            val remuxed = remuxWithFallbacks(
                                url = url,
                                audioUrl = audioUrl,
                                headers = headerMap,
                                mp4Temp = mp4Temp,
                                mkvTemp = mkvTemp,
                                isHls = false,
                                caFile = caFile,
                                localOnly = false,
                                subtitles = localSubs,
                                streamArgs = streamArgs,
                                videoArgs = videoArgs,
                                onProgress = { pct, bytes ->
                                    val now = System.currentTimeMillis()
                                    if (pct == 100 || now - lastAt >= 500L) {
                                        lastAt = now
                                        val speed = speedTracker.sample(bytes, now)
                                        val details = listOfNotNull(
                                            if (pct >= 0) "$pct%" else null,
                                            speed,
                                            if (bytes > 0L) "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB" else null,
                                        ).joinToString(" · ")
                                        report(
                                            VideoDownloadStatus.Downloading,
                                            pct.takeIf { it >= 0 },
                                            if (details.isNotEmpty()) "Downloading… $details" else "Downloading…",
                                            speed = speed,
                                        )
                                    }
                                },
                            )
                            resultFile = remuxed.first
                            targetExt = remuxed.second
                        }
                    } else if (isHls && !isSeparateAudio && (url.startsWith("https://") || url.startsWith("http://"))) {
                        val lastReportedAt = AtomicLong(0L)
                        val speedTracker = DownloadSpeedTracker()
                        val hlsResult = downloadHlsToLocal(url, headerMap, hlsDir) { percent, bytes ->
                            val now = System.currentTimeMillis()
                            val prev = lastReportedAt.get()
                            if (percent == 100 || (now - prev >= 500L && lastReportedAt.compareAndSet(prev, now))) {
                                val speed = speedTracker.sample(bytes, now)
                                val mb = "%.1f".format(bytes / (1024.0 * 1024.0))
                                val details = listOfNotNull(
                                    if (percent >= 0) "$percent%" else null,
                                    speed,
                                    "$mb MB",
                                ).joinToString(" · ")
                                report(
                                    VideoDownloadStatus.Downloading,
                                    percent.takeIf { it >= 0 },
                                    "Downloading… $details",
                                    speed = speed,
                                )
                            }
                        }
                        report(VideoDownloadStatus.Saving, 100, "Finalizing video…")
                        val remuxed = remuxWithFallbacks(
                            url = hlsResult.file.absolutePath,
                            audioUrl = null,
                            headers = emptyMap(),
                            mp4Temp = mp4Temp,
                            mkvTemp = mkvTemp,
                            isHls = hlsResult.isPlaylist,
                            caFile = null,
                            localOnly = true,
                            subtitles = localSubs,
                            streamArgs = streamArgs,
                            videoArgs = videoArgs,
                            onProgress = { pct, _ ->
                                report(
                                    VideoDownloadStatus.Saving,
                                    pct,
                                    if (pct >= 0) "Finalizing… $pct%" else "Finalizing…",
                                )
                            },
                        )
                        resultFile = remuxed.first
                        targetExt = remuxed.second
                    } else {
                        report(VideoDownloadStatus.Downloading, null, "Preparing stream…")
                        // Export CA certs for all remote/DASH streams since a loopback .mpd can reference HTTPS fragments.
                        val caFile = ensureCaBundle(applicationContext)
                        var preflightDurationMs = 0L
                        if (isDash) {
                            val mpdCheck = runCatching {
                                val req = Request.Builder().url(url).apply {
                                    headerMap.forEach { (k, v) -> header(k, v) }
                                }.build()
                                val checkClient = applicationContext.appGraph.networkHelper.client.newBuilder()
                                    .callTimeout(10, TimeUnit.SECONDS)
                                    .connectTimeout(5, TimeUnit.SECONDS)
                                    .readTimeout(8, TimeUnit.SECONDS)
                                    .build()
                                checkClient.newCall(req).execute().use { resp ->
                                    val body = resp.body.string()
                                    val preview = body.take(280).replace('\n', ' ')
                                    logcat(LogPriority.INFO) { "MPD check HTTP ${resp.code}: $preview" }
                                    check(resp.isSuccessful) { "Stream manifest HTTP ${resp.code}" }
                                    preflightDurationMs = parseIsoDurationMs(body)
                                }
                            }
                            mpdCheck.onFailure { err ->
                                logcat(LogPriority.WARN, err) { "MPD preflight failed for $title" }
                                if (err.message?.startsWith("Stream manifest HTTP") == true) throw err
                            }
                        }
                        var lastReportedAt = 0L
                        val speedTracker = DownloadSpeedTracker()
                        val remuxed = remuxWithFallbacks(
                            url = url,
                            audioUrl = audioUrl,
                            headers = headerMap,
                            mp4Temp = mp4Temp,
                            mkvTemp = mkvTemp,
                            isHls = isHls,
                            caFile = caFile,
                            localOnly = false,
                            subtitles = localSubs,
                            streamArgs = streamArgs,
                            videoArgs = videoArgs,
                            knownDurationMs = preflightDurationMs,
                            onProgress = { pct, bytes ->
                                val now = System.currentTimeMillis()
                                if (pct == 100 || now - lastReportedAt >= 500L) {
                                    lastReportedAt = now
                                    val speed = speedTracker.sample(bytes, now)
                                    val details = listOfNotNull(
                                        if (pct >= 0) "$pct%" else null,
                                        speed,
                                        if (bytes > 0L) "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB" else null,
                                    ).joinToString(" · ")
                                    report(
                                        VideoDownloadStatus.Downloading,
                                        pct.takeIf { it >= 0 },
                                        if (details.isNotEmpty()) "Downloading… $details" else "Downloading…",
                                        speed = speed,
                                    )
                                }
                            },
                        )
                        resultFile = remuxed.first
                        targetExt = remuxed.second
                    }

                    currentCoroutineContext().ensureActive()
                    val finalFile = resultFile ?: error("Downloaded file is empty")
                    check(finalFile.isFile && finalFile.length() > 0L) {
                        "Downloaded file is empty"
                    }
                    val target = store.targetFile(key, targetExt)
                    if (target.exists()) target.delete()
                    check(finalFile.renameTo(target)) { "Could not save offline video" }
                    store.save(key, target)
                    succeeded = true
                    break
                } catch (e: CancellationException) {
                    File(mp4Temp.parentFile, "${mp4Temp.name}.tmp").delete()
                    hlsDir.deleteRecursively()
                    dashDir.deleteRecursively()
                    throw e
                } catch (e: Throwable) {
                    lastError = e
                    mp4Temp.delete()
                    File(mp4Temp.parentFile, "${mp4Temp.name}.tmp").delete()
                    mkvTemp.delete()
                    var next = streamSession?.nextFallbackChoice()
                    if (next == null && !expandedAllHosts && resolvedInterface != null && resolvedHosts.size > 1) {
                        expandedAllHosts = true
                        logcat(LogPriority.WARN, e) {
                            "VideoDownload expanding remaining hosts for $title"
                        }
                        report(VideoDownloadStatus.Downloading, -1, "Trying another host…")
                        val moreVideos = runCatching {
                            resolvedInterface.videos(resolvedHosts, quickPlay = false)
                        }.getOrDefault(emptyList())
                            .filter { "${it.videoTitle}|${it.videoUrl}" !in triedVideoUrls }
                        if (moreVideos.isNotEmpty()) {
                            streamSession = StreamSession(resolvedInterface, moreVideos).also {
                                runCatching { it.start(kbps, maxHeight) }
                            }
                            next = runCatching { streamSession.activeVideo }.getOrNull()
                        }
                    }
                    if (next == null) break
                    logcat(LogPriority.WARN, e) {
                        "VideoDownload host failed for $title; trying ${next.videoTitle}"
                    }
                    report(
                        VideoDownloadStatus.Downloading,
                        -1,
                        "Trying ${next.videoTitle.ifBlank { "another host" }}…",
                    )
                    try {
                        streamSession?.switchTo(next)
                        val active = streamSession?.activeVideo ?: next
                        applyVideo(active)
                    } catch (switchErr: CancellationException) {
                        throw switchErr
                    } catch (switchErr: Throwable) {
                        lastError = switchErr
                        continue
                    }
                }
            }

            if (succeeded) {
                hlsDir.deleteRecursively()
                dashDir.deleteRecursively()
                finishNotification(true, "Saved offline")
                Result.success()
            } else {
                val e = lastError ?: IllegalStateException("Download failed")
                logcat(LogPriority.ERROR, e) { "Offline video download failed for $title" }
                mp4Temp.delete()
                mkvTemp.delete()
                val message = e.message?.trim()?.take(120)?.ifEmpty { null } ?: "Download failed"
                store.putJob(
                    VideoDownloadRecord(
                        episodeKey = key,
                        title = title,
                        status = VideoDownloadStatus.Failed,
                        progress = -1,
                        error = message,
                        workId = id.toString(),
                    ),
                )
                finishNotification(false, message)
                Result.failure()
            }
        } catch (e: CancellationException) {
            mp4Temp.delete()
            mkvTemp.delete()
            store.removeJob(key)
            notifications?.cancel(notificationId)
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Offline video download failed for $title" }
            mp4Temp.delete()
            mkvTemp.delete()
            val message = e.message?.trim()?.take(120)?.ifEmpty { null } ?: "Download failed"
            store.putJob(
                VideoDownloadRecord(
                    episodeKey = key,
                    title = title,
                    status = VideoDownloadStatus.Failed,
                    progress = -1,
                    error = message,
                    workId = id.toString(),
                ),
            )
            finishNotification(false, message)
            Result.failure()
        } finally {
            subsDir.deleteRecursively()
            server?.stop()
        }
    }

    private data class FfmpegResult(val success: Boolean, val error: String?)

    private suspend fun runFfmpeg(
        args: Array<String>,
        durationMs: Long = 0L,
        onProgress: (suspend (Int, Long) -> Unit)? = null,
    ): FfmpegResult {
        val deferred = CompletableDeferred<FfmpegResult>()
        val scope = kotlinx.coroutines.CoroutineScope(currentCoroutineContext())
        val lastPct = java.util.concurrent.atomic.AtomicInteger(-1)
        val lastEmitMs = java.util.concurrent.atomic.AtomicLong(0L)
        val statsCallback = if (onProgress != null) {
            StatisticsCallback { stats ->
                val timeMs = stats.time.toLong()
                val sizeBytes = stats.size
                if (durationMs > 0L && timeMs > 0L) {
                    val pct = ((timeMs * 100L) / durationMs).toInt().coerceIn(0, 99)
                    if (pct > lastPct.getAndUpdate { maxOf(it, pct) }) {
                        scope.launch { onProgress(pct, sizeBytes) }
                    }
                } else if (sizeBytes > 0L) {
                    val now = System.currentTimeMillis()
                    val prev = lastEmitMs.get()
                    if (now - prev >= 1000L && lastEmitMs.compareAndSet(prev, now)) {
                        scope.launch { onProgress(-1, sizeBytes) }
                    }
                }
            }
        } else {
            null
        }
        val session = FFmpegKit.executeWithArgumentsAsync(
            args,
            { completed ->
                val ok = ReturnCode.isSuccess(completed.getReturnCode())
                val error = if (ok) {
                    null
                } else {
                    completed.getFailStackTrace()?.lineSequence()?.firstOrNull()
                        ?: completed.getOutput().lineSequence()
                            .lastOrNull { it.isNotBlank() }?.trim()?.take(160)
                        ?: "FFmpeg failed (code ${completed.getReturnCode()})"
                }
                if (!ok) {
                    logcat(LogPriority.ERROR) {
                        "FFmpeg download failed: ${completed.getOutput().takeLast(600)}"
                    }
                }
                deferred.complete(FfmpegResult(ok, error))
            },
            null,
            statsCallback,
        )
        val sessionId = session.getSessionId()
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            FFmpegKit.cancel(sessionId)
            throw e
        }
    }

    private fun downloadClient(): OkHttpClient =
        applicationContext.appGraph.networkHelper.client.newBuilder()
            .retryOnConnectionFailure(true)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

    private suspend fun downloadSubtitles(
        tracks: List<Pair<String, String>>,
        headers: Map<String, String>,
        dir: File,
    ): List<Pair<File, String>> {
        dir.deleteRecursively()
        dir.mkdirs()
        // Cap each subtitle fetch so a slow or dead caption track never stalls the video download.
        val client = applicationContext.appGraph.networkHelper.client.newBuilder()
            .callTimeout(10, TimeUnit.SECONDS)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
        val limiter = Semaphore(4)
        return coroutineScope {
            tracks.mapIndexed { index, (subUrl, lang) ->
                async {
                    if (!subUrl.startsWith("http://") && !subUrl.startsWith("https://")) return@async null
                    limiter.withPermit {
                        runCatching {
                            val request = Request.Builder().url(subUrl).apply {
                                headers.forEach { (name, value) -> header(name, value) }
                            }.build()
                            val ext = subUrl.substringBefore('?').substringAfterLast('.', "vtt")
                                .lowercase()
                                .takeIf { it in setOf("srt", "ass", "ssa", "vtt", "sub") }
                                ?: "vtt"
                            val out = File(dir, "sub_$index.$ext")
                            client.newCall(request).execute().use { response ->
                                check(response.isSuccessful)
                                response.body.byteStream().use { input ->
                                    out.outputStream().use { output -> input.copyTo(output) }
                                }
                            }
                            if (out.isFile && out.length() > 0L) out to lang else null
                        }.getOrNull()
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private suspend fun probeDurationMs(url: String, headers: Map<String, String>, caFile: File?): Long {
        val args = buildList {
            add("-v")
            add("error")
            if (url.startsWith("http://") || url.startsWith("https://")) {
                add("-rw_timeout")
                add("8000000")
            }
            if (url.startsWith("https://") && caFile != null) {
                add("-tls_verify")
                add("1")
                add("-ca_file")
                add(caFile.absolutePath)
            }
            val headerLines = headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }
            if (headerLines.isNotEmpty()) {
                add("-headers")
                add(headerLines)
            }
            add("-show_entries")
            add("format=duration")
            add("-of")
            add("default=noprint_wrappers=1:nokey=1")
            add(url)
        }.toTypedArray()
        val deferred = CompletableDeferred<Long>()
        val session = FFprobeKit.executeWithArgumentsAsync(args) { completed ->
            val seconds = if (ReturnCode.isSuccess(completed.getReturnCode())) {
                completed.getOutput().trim().toDoubleOrNull()
            } else {
                null
            }
            deferred.complete(seconds?.takeIf { it > 0.0 }?.times(1000.0)?.toLong() ?: 0L)
        }
        val sessionId = session.getSessionId()
        return try {
            withTimeoutOrNull(8_000L) { deferred.await() } ?: run {
                logcat(LogPriority.WARN) { "FFprobe duration probe timed out after 8s" }
                FFmpegKit.cancel(sessionId)
                0L
            }
        } catch (e: CancellationException) {
            FFmpegKit.cancel(sessionId)
            throw e
        }
    }

    private suspend fun remuxWithFallbacks(
        url: String,
        audioUrl: String?,
        headers: Map<String, String>,
        mp4Temp: File,
        mkvTemp: File,
        isHls: Boolean,
        caFile: File?,
        localOnly: Boolean,
        subtitles: List<Pair<File, String>> = emptyList(),
        streamArgs: List<Pair<String, String>> = emptyList(),
        videoArgs: List<Pair<String, String>> = emptyList(),
        knownDurationMs: Long = 0L,
        onProgress: (suspend (Int, Long) -> Unit)? = null,
    ): Pair<File, String> {
        val isLoopback = url.startsWith("http://127.0.0.1:") || url.startsWith("http://localhost:")
        val durationMs = when {
            knownDurationMs > 0L -> knownDurationMs
            onProgress != null && !localOnly && !isLoopback -> probeDurationMs(url, headers, caFile)
            else -> 0L
        }
        logcat(LogPriority.INFO) { "VideoDownload remux starting durationMs=$durationMs localOnly=$localOnly" }
        // Mux directly into Matroska when bundling external subtitles so track metadata stays intact.
        if (subtitles.isNotEmpty()) {
            mkvTemp.delete()
            val mkvArgs = buildFfmpegArgs(
                url = url,
                audioUrl = audioUrl,
                headers = headers,
                outputPath = mkvTemp.absolutePath,
                format = "matroska",
                useAacBsf = false,
                isHls = isHls,
                caFile = caFile,
                localOnly = localOnly,
                subtitles = subtitles,
                streamArgs = streamArgs,
                videoArgs = videoArgs,
            )
            val result = runFfmpeg(mkvArgs, durationMs, onProgress)
            if (result.success && mkvTemp.isFile && mkvTemp.length() > 0L) return mkvTemp to "mkv"
        }
        val mp4Args = buildFfmpegArgs(
            url = url,
            audioUrl = audioUrl,
            headers = headers,
            outputPath = mp4Temp.absolutePath,
            format = "mp4",
            useAacBsf = isHls,
            isHls = isHls,
            caFile = caFile,
            localOnly = localOnly,
            streamArgs = streamArgs,
            videoArgs = videoArgs,
        )
        var ffmpegResult = runFfmpeg(mp4Args, durationMs, onProgress)
        var candidate = mp4Temp
        var ext = "mp4"
        if (!ffmpegResult.success && isHls) {
            currentCoroutineContext().ensureActive()
            mp4Temp.delete()
            val retryNoBsf = buildFfmpegArgs(
                url = url,
                audioUrl = audioUrl,
                headers = headers,
                outputPath = mp4Temp.absolutePath,
                format = "mp4",
                useAacBsf = false,
                isHls = isHls,
                caFile = caFile,
                localOnly = localOnly,
                streamArgs = streamArgs,
                videoArgs = videoArgs,
            )
            ffmpegResult = runFfmpeg(retryNoBsf, durationMs, onProgress)
        }
        if (!ffmpegResult.success) {
            currentCoroutineContext().ensureActive()
            mp4Temp.delete()
            mkvTemp.delete()
            val mkvArgs = buildFfmpegArgs(
                url = url,
                audioUrl = audioUrl,
                headers = headers,
                outputPath = mkvTemp.absolutePath,
                format = "matroska",
                useAacBsf = false,
                isHls = isHls,
                caFile = caFile,
                localOnly = localOnly,
                streamArgs = streamArgs,
                videoArgs = videoArgs,
            )
            ffmpegResult = runFfmpeg(mkvArgs, durationMs, onProgress)
            candidate = mkvTemp
            ext = "mkv"
        }
        currentCoroutineContext().ensureActive()
        if (!ffmpegResult.success || !candidate.isFile || candidate.length() <= 0L) {
            error(ffmpegResult.error ?: "Stream download failed")
        }
        return candidate to ext
    }

    private data class DashLocalFiles(val video: File, val audio: File?, val durationMs: Long)

    private data class DashTrack(
        val isVideo: Boolean,
        val bandwidth: Long,
        val startNumber: Int,
        val initialization: String,
        val media: String,
        val segmentCount: Int,
    )

    private fun parseDashTracks(mpdXml: String, baseUrl: HttpUrl): List<DashTrack> {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(StringReader(mpdXml))
        }
        val tracks = mutableListOf<DashTrack>()
        var currentMime = ""
        var currentRepId = ""
        var currentBandwidth = 0L
        var startNumber = 0
        var initTemplate = ""
        var mediaTemplate = ""
        var segmentCount = 0
        var inTemplate = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name.substringAfter(':')) {
                        "AdaptationSet" -> {
                            currentMime = parser.getAttributeValue(null, "mimeType").orEmpty().lowercase()
                        }
                        "Representation" -> {
                            currentRepId = parser.getAttributeValue(null, "id").orEmpty().lowercase()
                            currentBandwidth = parser.getAttributeValue(null, "bandwidth")?.toLongOrNull() ?: 0L
                            startNumber = 0
                            initTemplate = ""
                            mediaTemplate = ""
                            segmentCount = 0
                        }
                        "SegmentTemplate" -> {
                            inTemplate = true
                            startNumber = parser.getAttributeValue(null, "startNumber")?.toIntOrNull() ?: 0
                            initTemplate = parser.getAttributeValue(null, "initialization").orEmpty()
                            mediaTemplate = parser.getAttributeValue(null, "media").orEmpty()
                            segmentCount = 0
                        }
                        "S" -> if (inTemplate) {
                            val repeat = parser.getAttributeValue(null, "r")?.toIntOrNull() ?: 0
                            if (repeat >= 0) segmentCount += 1 + repeat
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name.substringAfter(':')) {
                        "SegmentTemplate" -> {
                            inTemplate = false
                            if (initTemplate.isNotBlank() && mediaTemplate.contains("\$Number\$") &&
                                segmentCount > 0
                            ) {
                                val resolvedInit = baseUrl.resolve(initTemplate)?.toString() ?: initTemplate
                                val resolvedMedia = baseUrl.resolve(mediaTemplate)?.toString() ?: mediaTemplate
                                val isVideo = currentMime.startsWith("video/") ||
                                    (!currentMime.startsWith("audio/") && currentRepId.contains("video"))
                                val isAudio = currentMime.startsWith("audio/") ||
                                    (!currentMime.startsWith("video/") && currentRepId.contains("audio"))
                                if (isVideo || isAudio) {
                                    tracks.add(
                                        DashTrack(
                                            isVideo = isVideo,
                                            bandwidth = currentBandwidth,
                                            startNumber = startNumber,
                                            initialization = resolvedInit,
                                            media = resolvedMedia,
                                            segmentCount = segmentCount,
                                        ),
                                    )
                                }
                            }
                        }
                        "AdaptationSet" -> {
                            currentMime = ""
                        }
                    }
                }
            }
            event = parser.next()
        }
        val bestVideo = tracks.filter { it.isVideo }.maxByOrNull { it.bandwidth }
        val bestAudio = tracks.filter { !it.isVideo }.maxByOrNull { it.bandwidth }
        return listOfNotNull(bestVideo, bestAudio)
    }

    // Fetch SegmentTemplate DASH tracks directly with OkHttp to avoid FFmpeg timeouts on NanoHTTPD proxies.
    private suspend fun downloadDashToLocal(
        manifestUrlRaw: String,
        headers: Map<String, String>,
        dir: File,
        onProgress: suspend (Int, Long) -> Unit,
    ): DashLocalFiles? {
        val baseUrl = manifestUrlRaw.toHttpUrlOrNull() ?: return null
        val client = downloadClient()
        fun buildRequest(targetUrl: String): Request = Request.Builder().url(targetUrl).apply {
            headers.forEach { (name, value) -> header(name, value) }
        }.build()

        val mpdBody = client.newCall(buildRequest(baseUrl.toString())).execute().use { response ->
            check(response.isSuccessful) { "Stream manifest HTTP ${response.code}" }
            response.body.string()
        }
        val tracks = runCatching { parseDashTracks(mpdBody, baseUrl) }.getOrDefault(emptyList())
        val videoTrack = tracks.firstOrNull { it.isVideo } ?: return null
        val audioTrack = tracks.firstOrNull { !it.isVideo }
        val durationMs = parseIsoDurationMs(mpdBody)
        logcat(LogPriority.INFO) {
            "DASH OkHttp download: videoSegs=${videoTrack.segmentCount} audioSegs=${audioTrack?.segmentCount ?: 0} " +
                "durationMs=$durationMs"
        }

        val isLoopback = baseUrl.host == "127.0.0.1" || baseUrl.host.equals("localhost", ignoreCase = true)
        val resumeKey = if (isLoopback) {
            "local:${videoTrack.segmentCount}:${audioTrack?.segmentCount ?: 0}:$durationMs"
        } else {
            manifestUrlRaw
        }
        val sourceMarker = File(dir, "source.url")
        val existingMarker = sourceMarker.takeIf { it.isFile }?.readText()
        // Loopback proxy ports and UUIDs change on retry, so match the manifest shape instead.
        val matchesExisting = existingMarker == resumeKey ||
            (
                isLoopback &&
                    existingMarker != null &&
                    (existingMarker.startsWith("http://127.0.0.1:") || existingMarker.startsWith("http://localhost:"))
                )
        if (!matchesExisting) {
            dir.deleteRecursively()
            dir.mkdirs()
        }
        sourceMarker.writeText(resumeKey)
        val totalBytes = AtomicLong(0L)
        val videoDone = AtomicInteger(0)
        val audioDone = AtomicInteger(0)
        val audioTotal = audioTrack?.segmentCount ?: 0
        val audioBandwidth = audioTrack?.bandwidth ?: 0L

        fun currentPercent(cap: Int = 100): Int = dashProgressPercent(
            videoDone = videoDone.get(),
            videoTotal = videoTrack.segmentCount,
            videoBandwidth = videoTrack.bandwidth,
            audioDone = audioDone.get(),
            audioTotal = audioTotal,
            audioBandwidth = audioBandwidth,
        ).let { if (it >= 0) it.coerceAtMost(cap) else -1 }

        suspend fun downloadSegmentToFile(targetUrl: String, outFile: File) {
            var lastError: Exception? = null
            repeat(6) { attempt ->
                currentCoroutineContext().ensureActive()
                var fileBytes = 0L
                try {
                    client.newCall(buildRequest(targetUrl)).execute().use { response ->
                        check(response.isSuccessful) { "DASH segment HTTP ${response.code}" }
                        val buffer = ByteArray(64 * 1024)
                        response.body.byteStream().use { input ->
                            outFile.outputStream().use { output ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    output.write(buffer, 0, read)
                                    fileBytes += read
                                    val total = totalBytes.addAndGet(read.toLong())
                                    onProgress(currentPercent(cap = 99), total)
                                }
                            }
                        }
                    }
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    totalBytes.addAndGet(-fileBytes)
                    lastError = e
                    outFile.delete()
                    if (attempt < 5) kotlinx.coroutines.delay(minOf(500L * (1 shl attempt), 8_000L))
                }
            }
            throw lastError ?: IllegalStateException("DASH segment download failed")
        }

        suspend fun downloadTrack(track: DashTrack, outFile: File) {
            val trackDone = if (track.isVideo) videoDone else audioDone
            val doneMarker = File(dir, "${outFile.nameWithoutExtension}.done")
            val resumedIndex = doneMarker.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
                ?.takeIf { it in 0..track.segmentCount && outFile.isFile && outFile.length() > 0L } ?: 0
            if (resumedIndex == 0) outFile.delete()
            totalBytes.addAndGet(if (outFile.isFile) outFile.length() else 0L)
            trackDone.set(resumedIndex)
            java.io.FileOutputStream(outFile, resumedIndex > 0).buffered(256 * 1024).use { output ->
                if (resumedIndex == 0) {
                    val initFile = File(dir, "${outFile.nameWithoutExtension}_init.tmp")
                    try {
                        downloadSegmentToFile(track.initialization, initFile)
                        initFile.inputStream().use { it.copyTo(output, 64 * 1024) }
                        output.flush()
                    } finally {
                        initFile.delete()
                    }
                }
                var index = resumedIndex
                val batchSize = 3
                while (index < track.segmentCount) {
                    currentCoroutineContext().ensureActive()
                    val end = minOf(index + batchSize, track.segmentCount)
                    val chunkFiles = coroutineScope {
                        (index until end).map { offset ->
                            val segNumber = track.startNumber + offset
                            val segUrl = track.media.replace("\$Number\$", segNumber.toString())
                            val chunk = File(dir, "${outFile.nameWithoutExtension}_$offset.tmp")
                            async {
                                downloadSegmentToFile(segUrl, chunk)
                                chunk
                            }
                        }.awaitAll()
                    }
                    chunkFiles.forEach { chunk ->
                        try {
                            chunk.inputStream().use { it.copyTo(output, 64 * 1024) }
                        } finally {
                            chunk.delete()
                        }
                        trackDone.incrementAndGet()
                        onProgress(currentPercent(), totalBytes.get())
                    }
                    output.flush()
                    index = end
                    doneMarker.writeText(index.toString())
                }
            }
        }

        val videoFile = File(dir, "video.mp4")
        downloadTrack(videoTrack, videoFile)
        val audioFile = audioTrack?.let { track ->
            File(dir, "audio.mp4").also { downloadTrack(track, it) }
        }
        return DashLocalFiles(videoFile, audioFile, durationMs)
    }

    private data class HlsDownloadResult(val file: File, val isPlaylist: Boolean)

    private suspend fun downloadHlsToLocal(
        playlistUrlRaw: String,
        headers: Map<String, String>,
        dir: File,
        onProgress: suspend (Int, Long) -> Unit,
    ): HlsDownloadResult {
        val sourceMarker = File(dir, "source.url")
        if (!sourceMarker.isFile || sourceMarker.readText() != playlistUrlRaw) {
            dir.deleteRecursively()
            dir.mkdirs()
            sourceMarker.writeText(playlistUrlRaw)
        }
        val client = downloadClient()

        fun buildRequest(url: String): Request = Request.Builder().url(url).apply {
            headers.forEach { (name, value) -> header(name, value) }
        }.build()

        suspend fun fetchText(url: String): String {
            currentCoroutineContext().ensureActive()
            client.newCall(buildRequest(url)).execute().use { response ->
                check(response.isSuccessful) { "Playlist HTTP ${response.code}" }
                return response.body.string()
            }
        }

        val totalBytes = AtomicLong(0L)
        suspend fun fetchBinary(url: String, out: File, onBytes: (suspend (Long, Long) -> Unit)? = null) {
            if (out.isFile && out.length() > 0L) return
            val tmp = File(out.parentFile, "${out.name}.tmp")
            var lastError: Exception? = null
            repeat(6) { attempt ->
                currentCoroutineContext().ensureActive()
                var fileBytes = 0L
                try {
                    client.newCall(buildRequest(url)).execute().use { response ->
                        check(response.isSuccessful) { "Segment HTTP ${response.code}" }
                        val contentLength = response.body.contentLength()
                        val buffer = ByteArray(64 * 1024)
                        response.body.byteStream().use { input ->
                            tmp.outputStream().use { output ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    output.write(buffer, 0, read)
                                    fileBytes += read
                                    val total = totalBytes.addAndGet(read.toLong())
                                    onBytes?.invoke(total, contentLength)
                                }
                            }
                        }
                        check(contentLength <= 0L || fileBytes == contentLength) {
                            "Incomplete download ($fileBytes/$contentLength bytes)"
                        }
                    }
                    // Commit only completed responses so resume never treats a truncated file as done.
                    if (out.exists()) out.delete()
                    check(tmp.renameTo(out)) { "Could not save segment file" }
                    return
                } catch (e: CancellationException) {
                    tmp.delete()
                    throw e
                } catch (e: Exception) {
                    totalBytes.addAndGet(-fileBytes)
                    lastError = e
                    tmp.delete()
                    if (attempt < 5) kotlinx.coroutines.delay(minOf(500L * (1 shl attempt), 8_000L))
                }
            }
            throw lastError ?: IllegalStateException("Segment download failed")
        }

        var currentUrl = playlistUrlRaw.toHttpUrlOrNull() ?: error("Invalid stream URL")
        var text = fetchText(currentUrl.toString())

        // Follow master playlist to a playable media playlist.
        if (text.contains("#EXT-X-STREAM-INF")) {
            val lines = text.lines()
            var bestUrl: HttpUrl? = null
            var bestBandwidth = -1L
            var pendingBandwidth = -1L
            for (raw in lines) {
                val line = raw.trim()
                when {
                    line.startsWith("#EXT-X-STREAM-INF:") -> {
                        pendingBandwidth = Regex("""BANDWIDTH=(\d+)""").find(line)?.groupValues?.get(1)
                            ?.toLongOrNull() ?: 0L
                    }
                    line.isNotEmpty() && !line.startsWith("#") && pendingBandwidth >= 0L -> {
                        val candidate = currentUrl.resolve(line)
                        if (candidate != null && pendingBandwidth > bestBandwidth) {
                            bestBandwidth = pendingBandwidth
                            bestUrl = candidate
                        }
                        pendingBandwidth = -1L
                    }
                }
            }
            currentUrl = bestUrl ?: error("No variant stream in playlist")
            text = fetchText(currentUrl.toString())
        }

        val plan = parseHlsPlaylist(text, currentUrl)
        val tasks = plan.tasks.map { (taskUrl, fileName) -> taskUrl to File(dir, fileName) }
        val segmentCount = plan.uniqueSegmentCount
        check(segmentCount > 0) { "Playlist has no segments" }

        // Single unencrypted byte-range file (e.g. KissKH) can be remuxed directly and avoids malformed last-range tags.
        if (plan.isSingleBackingFile) {
            val (backingUrl, backingFile) = tasks.single()
            if (!backingFile.isFile || backingFile.length() <= 0L) {
                fetchBinary(backingUrl, backingFile) { bytes, contentLength ->
                    val pct = if (contentLength > 0L) ((bytes * 100L) / contentLength).toInt().coerceIn(0, 99) else -1
                    onProgress(pct, bytes)
                }
            }
            onProgress(100, backingFile.length())
            return HlsDownloadResult(backingFile, isPlaylist = false)
        }

        var existingSegments = 0
        var existingBytes = 0L
        for ((_, file) in tasks) {
            if (file.isFile && file.length() > 0L) {
                existingBytes += file.length()
                if (file.name.startsWith("seg_")) existingSegments++
            }
        }
        totalBytes.set(existingBytes)
        val completedSegments = AtomicInteger(existingSegments)
        val startPct = if (existingSegments >
            0
        ) {
            ((existingSegments * 100L) / segmentCount).toInt().coerceIn(0, 99)
        } else {
            -1
        }
        onProgress(startPct, existingBytes)

        // Cap concurrency at 3 so flaky Wi-Fi/cellular connections don't starve segments into timeouts.
        val limiter = Semaphore(3)
        coroutineScope {
            tasks.map { (taskUrl, outFile) ->
                val isSegment = outFile.name.startsWith("seg_")
                val alreadySaved = outFile.isFile && outFile.length() > 0L
                async {
                    if (alreadySaved) return@async
                    limiter.withPermit {
                        fetchBinary(taskUrl, outFile) { bytes, _ ->
                            val done = completedSegments.get()
                            val pct = if (done > 0) ((done * 100L) / segmentCount).toInt().coerceIn(0, 99) else -1
                            onProgress(pct, bytes)
                        }
                        if (isSegment) {
                            val done = completedSegments.incrementAndGet()
                            val pct = ((done * 100L) / segmentCount).toInt().coerceIn(0, 100)
                            onProgress(pct, totalBytes.get())
                        }
                    }
                }
            }.awaitAll()
        }

        val localPlaylist = File(dir, "index.m3u8")
        localPlaylist.writeText(plan.rewrittenPlaylist)
        return HlsDownloadResult(localPlaylist, isPlaylist = true)
    }

    private fun detectStreamKind(url: String, headers: Map<String, String>): StreamKind {
        val byPath = classifyStreamKind(url)
        if (byPath != StreamKind.Direct) return byPath
        if (!url.startsWith("http://") && !url.startsWith("https://")) return StreamKind.Direct
        // Probe extensionless endpoints so HLS/DASH proxies aren't saved as raw playlists.
        return runCatching {
            val req = Request.Builder().url(url).apply {
                headers.forEach { (name, value) -> header(name, value) }
                header("Range", "bytes=0-511")
            }.build()
            val probeClient = downloadClient().newBuilder()
                .callTimeout(8, TimeUnit.SECONDS)
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .build()
            probeClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@use StreamKind.Direct
                val contentType = response.header("Content-Type")
                val byMime = classifyStreamKind(url, contentType = contentType)
                if (byMime != StreamKind.Direct) return@use byMime
                val buf = ByteArray(512)
                val read = response.body.byteStream().read(buf)
                val prefix = if (read > 0) String(buf, 0, read, Charsets.UTF_8) else null
                classifyStreamKind(url, contentType = contentType, bodyPrefix = prefix)
            }
        }.getOrDefault(StreamKind.Direct)
    }

    private suspend fun downloadDirect(
        url: String,
        headers: Map<String, String>,
        destination: File,
        onProgress: suspend (Int?, Long) -> Unit,
    ) {
        val client = downloadClient()
        val tmp = File(destination.parentFile, "${destination.name}.tmp")
        var lastError: Exception? = null
        repeat(6) { attempt ->
            currentCoroutineContext().ensureActive()
            val existing = tmp.takeIf { it.isFile }?.length() ?: 0L
            try {
                val request = Request.Builder().url(url).apply {
                    headers.forEach { (name, value) -> header(name, value) }
                    if (existing > 0L) header("Range", "bytes=$existing-")
                }.build()
                client.newCall(request).execute().use { response ->
                    if (response.code == 416 && existing > 0L) {
                        tmp.delete()
                        error("HTTP 416")
                    }
                    val resumed = existing > 0L && response.code == 206
                    check(response.isSuccessful) { "HTTP ${response.code}" }
                    val body = response.body
                    val contentLength = body.contentLength()
                    val total = if (contentLength > 0L) {
                        if (resumed) existing + contentLength else contentLength
                    } else {
                        -1L
                    }
                    var copied = if (resumed) existing else 0L
                    var lastPercent = -1
                    var lastReportAt = 0L
                    val buffer = ByteArray(64 * 1024)
                    body.byteStream().use { input ->
                        java.io.FileOutputStream(tmp, resumed).use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                copied += read
                                val now = System.currentTimeMillis()
                                val percent = if (total > 0L) ((copied * 100L) / total).toInt() else null
                                if ((percent != null && percent != lastPercent) || now - lastReportAt >= 500L) {
                                    if (percent != null) lastPercent = percent
                                    lastReportAt = now
                                    onProgress(percent, copied)
                                }
                            }
                        }
                    }
                    check(total <= 0L || copied == total) {
                        "Incomplete download ($copied/$total bytes)"
                    }
                }
                if (destination.exists()) destination.delete()
                check(tmp.renameTo(destination)) { "Could not save offline video" }
                return
            } catch (e: CancellationException) {
                tmp.delete()
                throw e
            } catch (e: Exception) {
                lastError = e
                if (attempt < 5) kotlinx.coroutines.delay(minOf(500L * (1 shl attempt), 8_000L))
            }
        }
        throw lastError ?: IllegalStateException("Download failed")
    }

    companion object {
        const val TAG = "niaromi_video_download"
        private const val MIN_DISK_SPACE = 200L * 1024 * 1024
        private val LOCAL_PLACEHOLDER = Regex("http://localhost:1(?![0-9])")
        private val MPD_DURATION = Regex("""mediaPresentationDuration="PT(?:(\d+)H)?(?:(\d+)M)?([\d.]+)S"""")

        private fun parseIsoDurationMs(mpd: String): Long {
            val m = MPD_DURATION.find(mpd) ?: return 0L
            val h = m.groupValues[1].toDoubleOrNull() ?: 0.0
            val min = m.groupValues[2].toDoubleOrNull() ?: 0.0
            val s = m.groupValues[3].toDoubleOrNull() ?: 0.0
            return ((h * 3600.0 + min * 60.0 + s) * 1000.0).toLong()
        }
        const val KEY_EPISODE = "episodeKey"
        const val KEY_TITLE = "title"
        const val KEY_STATUS = "status"
        const val KEY_PROGRESS = "progress"
        const val KEY_SPEED = "speed"
        private const val KEY_URL = "url"
        private const val KEY_HEADERS = "headers"
        private const val KEY_AUDIO = "audioUrl"
        private const val KEY_SUBTITLES = "subtitles"
        private const val KEY_STREAM_ARGS = "streamArgs"
        private const val KEY_VIDEO_ARGS = "videoArgs"
        private const val KEY_LOCAL_SERVER = "localServer"
        private const val KEY_SERIES = "series"
        private const val KEY_EPISODE_URL = "episodeUrl"
        private const val KEY_EPISODE_NAME = "episodeName"
        private const val KEY_EPISODE_NUMBER = "episodeNumber"
        private const val KEY_LEGACY = "legacy"
        private const val KEY_KBPS = "kbps"
        private const val KEY_MAX_HEIGHT = "maxHeight"

        private fun encodePairList(pairs: List<Pair<String, String>>): String? {
            if (pairs.isEmpty()) return null
            val array = JSONArray()
            pairs.forEach { (k, v) ->
                array.put(JSONArray().put(k).put(v))
            }
            return array.toString()
        }

        private fun parsePairList(raw: String?): List<Pair<String, String>> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                List(array.length()) { i ->
                    val entry = array.getJSONArray(i)
                    entry.optString(0) to entry.optString(1)
                }.filter { it.first.isNotBlank() }
            }.getOrDefault(emptyList())
        }

        private fun uniqueName(episodeKey: String) = "watch-download-${Hash.sha256(episodeKey).take(16)}"

        private fun parseHeaders(raw: String?): Map<String, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            val obj = JSONObject(raw)
            return buildMap {
                obj.keys().forEach { name ->
                    val value = obj.optString(name)
                    if (value.isNotBlank()) put(name, value)
                }
            }
        }

        private fun encodeHeaders(headers: Headers?): String? {
            if (headers == null || headers.size == 0) return null
            val obj = JSONObject()
            headers.forEach { (name, value) -> obj.put(name, value) }
            return obj.toString()
        }

        private fun ensureCaBundle(context: Context): File? = runCatching {
            val bundle = File(context.filesDir, "ca-bundle.pem")
            val maxAgeMs = 7L * 24 * 60 * 60 * 1000
            if (bundle.isFile && bundle.length() > 1024L &&
                System.currentTimeMillis() - bundle.lastModified() < maxAgeMs
            ) {
                runCatching { android.system.Os.setenv("SSL_CERT_FILE", bundle.absolutePath, true) }
                return@runCatching bundle
            }
            val keyStore = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            val encoder = Base64.getMimeEncoder(64, byteArrayOf('\n'.code.toByte()))
            val pem = buildString {
                val aliases = keyStore.aliases()
                while (aliases.hasMoreElements()) {
                    val alias = aliases.nextElement()
                    val cert = keyStore.getCertificate(alias) as? X509Certificate ?: continue
                    append("-----BEGIN CERTIFICATE-----\n")
                    append(encoder.encodeToString(cert.encoded))
                    append("\n-----END CERTIFICATE-----\n")
                }
            }
            if (pem.isBlank()) return@runCatching null
            val temp = File(context.filesDir, "ca-bundle.pem.part")
            temp.writeText(pem)
            if (bundle.exists()) bundle.delete()
            check(temp.renameTo(bundle))
            runCatching { android.system.Os.setenv("SSL_CERT_FILE", bundle.absolutePath, true) }
            bundle
        }.onFailure {
            logcat(LogPriority.WARN, it) { "Failed to export AndroidCAStore for FFmpeg" }
        }.getOrNull()

        private fun buildFfmpegArgs(
            url: String,
            audioUrl: String?,
            headers: Map<String, String>,
            outputPath: String,
            format: String,
            useAacBsf: Boolean,
            isHls: Boolean,
            caFile: File?,
            localOnly: Boolean = false,
            subtitles: List<Pair<File, String>> = emptyList(),
            streamArgs: List<Pair<String, String>> = emptyList(),
            videoArgs: List<Pair<String, String>> = emptyList(),
        ): Array<String> = buildList {
            add("-y")
            add("-loglevel")
            add("warning")
            val headerLines = headers.entries
                .filterNot { it.key.equals("User-Agent", ignoreCase = true) }
                .joinToString("") { "${it.key}: ${it.value}\r\n" }
            val userAgent = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
            if (localOnly) {
                add("-protocol_whitelist")
                add("file,crypto,data")
            } else if (url.startsWith("http://") || url.startsWith("https://")) {
                val isLoopback = url.startsWith("http://127.0.0.1:") || url.startsWith("http://localhost:")
                if (!isLoopback) {
                    add("-reconnect")
                    add("1")
                    add("-reconnect_streamed")
                    add("1")
                    add("-reconnect_delay_max")
                    add("5")
                }
                add("-rw_timeout")
                add("15000000")
            }
            if (!localOnly && url.startsWith("https://") && caFile != null) {
                add("-tls_verify")
                add("1")
                add("-ca_file")
                add(caFile.absolutePath)
            }
            if (isHls) {
                add("-allowed_extensions")
                add("ALL")
                add("-allowed_segment_extensions")
                add("ALL")
                add("-extension_picky")
                add("0")
            }
            if (!localOnly && !userAgent.isNullOrBlank()) {
                add("-user_agent")
                add(userAgent)
            }
            if (!localOnly && headerLines.isNotEmpty()) {
                add("-headers")
                add(headerLines)
            }
            streamArgs.forEach { (k, v) ->
                if (k.isNotBlank()) {
                    add("-$k")
                    if (v.isNotEmpty()) add(v)
                }
            }
            add("-i")
            add(url)
            if (!audioUrl.isNullOrBlank()) {
                if (audioUrl.startsWith("http://") || audioUrl.startsWith("https://")) {
                    val isLoopback = audioUrl.startsWith("http://127.0.0.1:") ||
                        audioUrl.startsWith("http://localhost:")
                    if (!isLoopback) {
                        add("-reconnect")
                        add("1")
                        add("-reconnect_streamed")
                        add("1")
                        add("-reconnect_delay_max")
                        add("5")
                    }
                    add("-rw_timeout")
                    add("15000000")
                }
                if (audioUrl.startsWith("https://") && caFile != null) {
                    add("-tls_verify")
                    add("1")
                    add("-ca_file")
                    add(caFile.absolutePath)
                }
                if (audioUrl.substringBefore('?').lowercase().let { it.endsWith(".m3u8") || it.endsWith(".m3u") }) {
                    add("-allowed_extensions")
                    add("ALL")
                    add("-allowed_segment_extensions")
                    add("ALL")
                    add("-extension_picky")
                    add("0")
                }
                if (headerLines.isNotEmpty()) {
                    add("-headers")
                    add(headerLines)
                }
                add("-i")
                add(audioUrl)
            }
            subtitles.forEach { (file, _) ->
                add("-i")
                add(file.absolutePath)
            }
            if (!audioUrl.isNullOrBlank()) {
                add("-map")
                add("0:v:0")
                add("-map")
                add("1:a:0")
            } else if (subtitles.isNotEmpty()) {
                add("-map")
                add("0:v")
                add("-map")
                add("0:a?")
                add("-map")
                add("0:s?")
            }
            val subInputOffset = if (!audioUrl.isNullOrBlank()) 2 else 1
            subtitles.forEachIndexed { index, (_, lang) ->
                add("-map")
                add("${subInputOffset + index}:s")
                if (lang.isNotBlank()) {
                    add("-metadata:s:s:$index")
                    add("title=$lang")
                }
            }
            add("-c")
            add("copy")
            if (useAacBsf) {
                add("-bsf:a")
                add("aac_adtstoasc")
            }
            if (format == "mp4") {
                add("-movflags")
                add("+faststart")
            }
            videoArgs.forEach { (k, v) ->
                if (k.isNotBlank()) {
                    add("-$k")
                    if (v.isNotEmpty()) add(v)
                }
            }
            add("-f")
            add(format)
            add(outputPath)
        }.toTypedArray()

        fun enqueueEpisode(
            context: Context,
            episodeKey: String,
            title: String,
            seriesEncoded: String,
            episode: SEpisode,
            legacy: Boolean,
            kbps: Int,
            maxHeight: Int,
        ) {
            val workId = UUID.randomUUID()
            val data = Data.Builder()
                .putString(KEY_EPISODE, episodeKey)
                .putString(KEY_TITLE, title)
                .putString(KEY_SERIES, seriesEncoded)
                .putString(KEY_EPISODE_URL, episode.url)
                .putString(KEY_EPISODE_NAME, episode.name)
                .putFloat(KEY_EPISODE_NUMBER, episode.episode_number)
                .putBoolean(KEY_LEGACY, legacy)
                .putInt(KEY_KBPS, kbps)
                .putInt(KEY_MAX_HEIGHT, maxHeight)
                .build()
            val request = OneTimeWorkRequestBuilder<VideoDownloadWorker>()
                .setId(workId)
                .addTag(TAG)
                .setInputData(data)
                .build()
            VideoDownloadStore(context).putJob(
                VideoDownloadRecord(
                    episodeKey = episodeKey,
                    title = title,
                    status = VideoDownloadStatus.Queued,
                    progress = -1,
                    workId = workId.toString(),
                ),
            )
            WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueName(episodeKey),
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun enqueue(
            context: Context,
            episodeKey: String,
            title: String,
            video: Video,
            seriesEncoded: String?,
        ) {
            val primaryAudio = video.audioTracks.firstOrNull {
                it.url.startsWith("http://") || it.url.startsWith("https://")
            }?.url
            val subPairs = video.subtitleTracks
                .filter { it.url.startsWith("http://") || it.url.startsWith("https://") }
                .map { it.url to it.lang }
            val workId = UUID.randomUUID()
            val data = Data.Builder()
                .putString(KEY_EPISODE, episodeKey)
                .putString(KEY_TITLE, title)
                .putString(KEY_URL, video.videoUrl)
                .putString(KEY_HEADERS, encodeHeaders(video.headers))
                .putString(KEY_AUDIO, primaryAudio)
                .putString(KEY_SUBTITLES, encodePairList(subPairs))
                .putString(KEY_STREAM_ARGS, encodePairList(video.ffmpegStreamArgs))
                .putString(KEY_VIDEO_ARGS, encodePairList(video.ffmpegVideoArgs))
                .putBoolean(KEY_LOCAL_SERVER, video.usesHttpServer())
                .putString(KEY_SERIES, seriesEncoded)
                .build()
            val request = OneTimeWorkRequestBuilder<VideoDownloadWorker>()
                .setId(workId)
                .addTag(TAG)
                .setInputData(data)
                .build()
            VideoDownloadStore(context).putJob(
                VideoDownloadRecord(
                    episodeKey = episodeKey,
                    title = title,
                    status = VideoDownloadStatus.Queued,
                    progress = -1,
                    workId = workId.toString(),
                ),
            )
            WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueName(episodeKey),
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun cancel(context: Context, episodeKey: String) {
            WorkManager.getInstance(context).cancelUniqueWork(uniqueName(episodeKey))
            VideoDownloadStore(context).removeJob(episodeKey)
            val notificationId = -2000 - (episodeKey.hashCode() and 0x7FFF)
            context.getSystemService(NotificationManager::class.java)?.cancel(notificationId)
        }

        fun cancelAll(context: Context) {
            val store = VideoDownloadStore(context)
            val nm = context.getSystemService(NotificationManager::class.java)
            store.allJobs().forEach { job ->
                val notificationId = -2000 - (job.episodeKey.hashCode() and 0x7FFF)
                nm?.cancel(notificationId)
                store.removeJob(job.episodeKey)
            }
            WorkManager.getInstance(context).cancelAllWorkByTag(TAG)
        }
    }
}
