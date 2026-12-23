package niaromi.ui.watch

import android.app.NotificationManager
import android.content.Context
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import eu.kanade.tachiyomi.animesource.model.HttpServer
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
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
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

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
    val updatedAt: Long = System.currentTimeMillis(),
)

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
                        info?.state == WorkInfo.State.ENQUEUED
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
        val rawUrl = inputData.getString(KEY_URL) ?: return@withContext Result.failure()
        val headersJson = inputData.getString(KEY_HEADERS)
        val rawAudio = inputData.getString(KEY_AUDIO)
        val subtitlesJson = inputData.getString(KEY_SUBTITLES)
        val streamArgsJson = inputData.getString(KEY_STREAM_ARGS)
        val videoArgsJson = inputData.getString(KEY_VIDEO_ARGS)
        val localServer = inputData.getBoolean(KEY_LOCAL_SERVER, false)
        val seriesEncoded = inputData.getString(KEY_SERIES)
        val notificationId = -2000 - (key.hashCode() and 0x7FFF)
        val cancelIntent = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)

        val mp4Temp = store.tempFile(key, "mp4")
        val mkvTemp = store.tempFile(key, "mkv")
        val subsDir = File(store.ensureDir(), "${Hash.sha256(key).take(24)}.subs")
        var server: HttpServer? = null

        suspend fun report(status: VideoDownloadStatus, percent: Int?, text: String) {
            val pct = percent?.coerceIn(0, 100) ?: -1
            store.putJob(
                VideoDownloadRecord(
                    episodeKey = key,
                    title = title,
                    status = status,
                    progress = pct,
                    workId = id.toString(),
                ),
            )
            setProgress(
                workDataOf(
                    KEY_EPISODE to key,
                    KEY_TITLE to title,
                    KEY_STATUS to status.name,
                    KEY_PROGRESS to pct,
                ),
            )
            val builder = NotificationCompat.Builder(applicationContext, Notifications.CHANNEL_DOWNLOADER_PROGRESS)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
            if (percent != null) {
                builder.setProgress(100, percent.coerceIn(0, 100), false)
            } else {
                builder.setProgress(0, 0, true)
            }
            notifications?.notify(notificationId, builder.build())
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
            report(VideoDownloadStatus.Downloading, null, "Starting download…")
            if (localServer && !seriesEncoded.isNullOrBlank()) {
                val animeTitle = decodeTitle(seriesEncoded)
                val extensions = AnimeExtensions(applicationContext)
                val plugin = extensions.installed().first { it.pkg == animeTitle.pkg && extensions.trusted(it) }
                val source = extensions.sources(plugin).first { it.id == animeTitle.sourceId } as AnimeHttpSource
                val local = requireNotNull(source.createHttpServer())
                server = local
                local.start()
                check(local.isRunning() && local.listeningPort > 0)
            }
            val port = server?.listeningPort
            fun rewrite(url: String): String =
                if (port != null) url.replace(LOCAL_PLACEHOLDER, "http://127.0.0.1:$port") else url

            val url = rewrite(rawUrl)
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
            val lower = url.substringBefore('?').lowercase()
            val adaptive = lower.endsWith(".m3u8") || lower.endsWith(".mpd") ||
                lower.endsWith(".m3u") || audioUrl != null || localServer

            val resultFile: File
            val targetExt: String
            val isHls = lower.endsWith(".m3u8") || lower.endsWith(".m3u")
            val isSeparateAudio = audioUrl != null
            if (!adaptive && localSubs.isEmpty()) {
                targetExt = "mp4"
                resultFile = mp4Temp
                var lastReportedAt = 0L
                downloadDirect(url, headerMap, mp4Temp) { percent ->
                    val now = System.currentTimeMillis()
                    if (percent == 100 || now - lastReportedAt >= 500L) {
                        lastReportedAt = now
                        report(
                            VideoDownloadStatus.Downloading,
                            percent,
                            if (percent != null) "Downloading… $percent%" else "Downloading…",
                        )
                    }
                }
            } else if (isHls && !isSeparateAudio && (url.startsWith("https://") || url.startsWith("http://"))) {
                val hlsDir = File(mp4Temp.parentFile, "${mp4Temp.nameWithoutExtension}.hls")
                try {
                    var lastReportedAt = 0L
                    val localPlaylist = downloadHlsToLocal(url, headerMap, hlsDir) { percent ->
                        val now = System.currentTimeMillis()
                        if (percent == 100 || now - lastReportedAt >= 500L) {
                            lastReportedAt = now
                            report(VideoDownloadStatus.Downloading, percent, "Downloading… $percent%")
                        }
                    }
                    report(VideoDownloadStatus.Saving, 100, "Finalizing video…")
                    val remuxed = remuxWithFallbacks(
                        url = localPlaylist.absolutePath,
                        audioUrl = null,
                        headers = emptyMap(),
                        mp4Temp = mp4Temp,
                        mkvTemp = mkvTemp,
                        isHls = true,
                        caFile = null,
                        localOnly = true,
                        subtitles = localSubs,
                        streamArgs = streamArgs,
                        videoArgs = videoArgs,
                    )
                    resultFile = remuxed.first
                    targetExt = remuxed.second
                } finally {
                    hlsDir.deleteRecursively()
                }
            } else {
                report(VideoDownloadStatus.Saving, null, "Saving stream offline…")
                val caFile = if (url.startsWith("https://") || audioUrl?.startsWith("https://") == true) {
                    ensureCaBundle(applicationContext)
                } else {
                    null
                }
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
                )
                resultFile = remuxed.first
                targetExt = remuxed.second
            }

            currentCoroutineContext().ensureActive()
            check(resultFile.isFile && resultFile.length() > 0L) { "Downloaded file is empty" }
            val target = store.targetFile(key, targetExt)
            if (target.exists()) target.delete()
            check(resultFile.renameTo(target)) { "Could not save offline video" }
            store.save(key, target)
            finishNotification(true, "Saved offline")
            Result.success()
        } catch (e: CancellationException) {
            mp4Temp.delete()
            mkvTemp.delete()
            store.removeJob(key)
            notifications?.cancel(notificationId)
            throw e
        } catch (e: Exception) {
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

    private suspend fun runFfmpeg(args: Array<String>): FfmpegResult {
        val deferred = CompletableDeferred<FfmpegResult>()
        val session = FFmpegKit.executeWithArgumentsAsync(args) { completed ->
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
        }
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
        val client = downloadClient()
        return tracks.mapIndexedNotNull { index, (subUrl, lang) ->
            if (!subUrl.startsWith("http://") && !subUrl.startsWith("https://")) return@mapIndexedNotNull null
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
    ): Pair<File, String> {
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
            val result = runFfmpeg(mkvArgs)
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
        var ffmpegResult = runFfmpeg(mp4Args)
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
            ffmpegResult = runFfmpeg(retryNoBsf)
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
            ffmpegResult = runFfmpeg(mkvArgs)
            candidate = mkvTemp
            ext = "mkv"
        }
        currentCoroutineContext().ensureActive()
        if (!ffmpegResult.success || !candidate.isFile || candidate.length() <= 0L) {
            error(ffmpegResult.error ?: "Stream download failed")
        }
        return candidate to ext
    }

    private suspend fun downloadHlsToLocal(
        playlistUrlRaw: String,
        headers: Map<String, String>,
        dir: File,
        onProgress: suspend (Int) -> Unit,
    ): File {
        dir.deleteRecursively()
        dir.mkdirs()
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

        suspend fun fetchBinary(url: String, out: File) {
            var lastError: Exception? = null
            repeat(3) { attempt ->
                currentCoroutineContext().ensureActive()
                try {
                    client.newCall(buildRequest(url)).execute().use { response ->
                        check(response.isSuccessful) { "Segment HTTP ${response.code}" }
                        response.body.byteStream().use { input ->
                            out.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                        }
                    }
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    out.delete()
                    if (attempt < 2) kotlinx.coroutines.delay(500L * (attempt + 1))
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

        val lines = text.lines()
        val segmentCount = lines.count { it.trim().let { l -> l.isNotEmpty() && !l.startsWith("#") } }
        check(segmentCount > 0) { "Playlist has no segments" }
        onProgress(0)

        val uriAttr = Regex("""URI="([^"]+)"""")
        var keyIndex = 0
        var mapIndex = 0
        var segIndex = 0
        val rewritten = StringBuilder(text.length + 1024)

        for (raw in lines) {
            currentCoroutineContext().ensureActive()
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-KEY:") && uriAttr.containsMatchIn(line) -> {
                    val match = uriAttr.find(line)!!
                    val ref = match.groupValues[1]
                    val resolved = currentUrl.resolve(ref) ?: error("Invalid key URI")
                    val keyFile = File(dir, "key_${keyIndex++}.key")
                    fetchBinary(resolved.toString(), keyFile)
                    rewritten.append(line.replace(match.value, "URI=\"${keyFile.name}\"")).append('\n')
                }
                line.startsWith("#EXT-X-MAP:") && uriAttr.containsMatchIn(line) -> {
                    val match = uriAttr.find(line)!!
                    val ref = match.groupValues[1]
                    val resolved = currentUrl.resolve(ref) ?: error("Invalid init segment URI")
                    val initFile = File(dir, "init_${mapIndex++}.mp4")
                    fetchBinary(resolved.toString(), initFile)
                    rewritten.append(line.replace(match.value, "URI=\"${initFile.name}\"")).append('\n')
                }
                line.isNotEmpty() && !line.startsWith("#") -> {
                    val resolved = currentUrl.resolve(line) ?: error("Invalid segment URI")
                    val segFile = File(dir, "seg_${segIndex.toString().padStart(5, '0')}.ts")
                    fetchBinary(resolved.toString(), segFile)
                    segIndex++
                    val percent = ((segIndex * 100L) / segmentCount).toInt().coerceIn(0, 100)
                    onProgress(percent)
                    rewritten.append(segFile.name).append('\n')
                }
                else -> rewritten.append(raw).append('\n')
            }
        }

        val localPlaylist = File(dir, "index.m3u8")
        localPlaylist.writeText(rewritten.toString())
        return localPlaylist
    }

    private suspend fun downloadDirect(
        url: String,
        headers: Map<String, String>,
        destination: File,
        onProgress: suspend (Int?) -> Unit,
    ) {
        val request = Request.Builder().url(url).apply {
            headers.forEach { (name, value) -> header(name, value) }
        }.build()
        val client = downloadClient()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val body = response.body
            val total = body.contentLength()
            var copied = 0L
            var lastPercent = -1
            val buffer = ByteArray(64 * 1024)
            body.byteStream().use { input ->
                destination.outputStream().use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        copied += read
                        if (total > 0L) {
                            val percent = ((copied * 100L) / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val TAG = "niaromi_video_download"
        private const val MIN_DISK_SPACE = 200L * 1024 * 1024
        private val LOCAL_PLACEHOLDER = Regex("http://localhost:1(?![0-9])")
        const val KEY_EPISODE = "episodeKey"
        const val KEY_TITLE = "title"
        const val KEY_STATUS = "status"
        const val KEY_PROGRESS = "progress"
        private const val KEY_URL = "url"
        private const val KEY_HEADERS = "headers"
        private const val KEY_AUDIO = "audioUrl"
        private const val KEY_SUBTITLES = "subtitles"
        private const val KEY_STREAM_ARGS = "streamArgs"
        private const val KEY_VIDEO_ARGS = "videoArgs"
        private const val KEY_LOCAL_SERVER = "localServer"
        private const val KEY_SERIES = "series"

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
            val headerLines = headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }
            if (localOnly) {
                add("-protocol_whitelist")
                add("file,crypto,data")
            } else if (url.startsWith("http://") || url.startsWith("https://")) {
                add("-reconnect")
                add("1")
                add("-reconnect_streamed")
                add("1")
                add("-reconnect_delay_max")
                add("5")
                add("-rw_timeout")
                add("30000000")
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
                    add("-reconnect")
                    add("1")
                    add("-reconnect_streamed")
                    add("1")
                    add("-reconnect_delay_max")
                    add("5")
                    add("-rw_timeout")
                    add("30000000")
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
