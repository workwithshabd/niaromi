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
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import eu.kanade.tachiyomi.animesource.model.HttpServer
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import logcat.LogPriority
import niaromi.R
import niaromi.app.di.appGraph
import niaromi.core.common.util.system.logcat
import niaromi.data.notification.Notifications
import niaromi.util.lang.Hash
import okhttp3.Headers
import okhttp3.Request
import org.json.JSONObject
import java.io.File

internal class VideoDownloadStore(context: Context) {
    private val prefs = context.getSharedPreferences("watch_downloads", Context.MODE_PRIVATE)
    private val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir, "offline")

    fun targetFile(key: String): File {
        dir.mkdirs()
        return File(dir, "${Hash.sha256(key).take(24)}.mp4")
    }

    fun tempFile(key: String): File {
        dir.mkdirs()
        return File(dir, "${Hash.sha256(key).take(24)}.part")
    }

    fun file(key: String): File? {
        val path = prefs.getString(key, null) ?: return null
        val saved = File(path)
        return saved.takeIf { it.isFile && it.length() > 0L }
    }

    fun isDownloaded(key: String) = file(key) != null

    fun save(key: String, file: File) {
        prefs.edit { putString(key, file.absolutePath) }
    }

    fun remove(key: String) {
        prefs.getString(key, null)?.let { File(it).delete() }
        tempFile(key).delete()
        prefs.edit { remove(key) }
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
        val localServer = inputData.getBoolean(KEY_LOCAL_SERVER, false)
        val seriesEncoded = inputData.getString(KEY_SERIES)
        val notificationId = -2000 - (key.hashCode() and 0x7FFF)

        val temp = store.tempFile(key)
        val target = store.targetFile(key)
        var server: HttpServer? = null
        var sessionId: Long? = null

        fun updateProgress(percent: Int?, text: String) {
            val builder = NotificationCompat.Builder(applicationContext, Notifications.CHANNEL_DOWNLOADER_PROGRESS)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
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
            temp.delete()
            updateProgress(null, "Starting download…")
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
            val lower = url.substringBefore('?').lowercase()
            val adaptive = lower.endsWith(".m3u8") || lower.endsWith(".mpd") ||
                "manifest" in lower || audioUrl != null || localServer

            if (!adaptive) {
                downloadDirect(url, headerMap, temp) { percent ->
                    updateProgress(percent, if (percent != null) "Downloading… $percent%" else "Downloading…")
                }
            } else {
                val args = buildFfmpegArgs(url, audioUrl, headerMap, lower.endsWith(".m3u8"), temp.absolutePath)
                updateProgress(null, "Saving stream offline…")
                val session = FFmpegKit.executeWithArguments(args)
                sessionId = session.getSessionId()
                currentCoroutineContext().ensureActive()
                if (!ReturnCode.isSuccess(session.getReturnCode()) || !temp.isFile || temp.length() <= 0L) {
                    val detail = session.getFailStackTrace()?.lineSequence()?.firstOrNull()
                        ?: session.getOutput().trim().takeLast(120).ifEmpty { null }
                        ?: "Stream download failed"
                    error(detail)
                }
            }

            currentCoroutineContext().ensureActive()
            check(temp.isFile && temp.length() > 0L) { "Downloaded file is empty" }
            if (target.exists()) target.delete()
            check(temp.renameTo(target)) { "Could not save offline video" }
            store.save(key, target)
            finishNotification(true, "Saved offline")
            Result.success()
        } catch (e: CancellationException) {
            sessionId?.let(FFmpegKit::cancel)
            temp.delete()
            notifications?.cancel(notificationId)
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Offline video download failed for $title" }
            temp.delete()
            finishNotification(false, e.message?.take(120) ?: "Download failed")
            Result.failure()
        } finally {
            server?.stop()
        }
    }

    private suspend fun downloadDirect(
        url: String,
        headers: Map<String, String>,
        destination: File,
        onProgress: (Int?) -> Unit,
    ) {
        val request = Request.Builder().url(url).apply {
            headers.forEach { (name, value) -> header(name, value) }
        }.build()
        applicationContext.appGraph.networkHelper.client.newCall(request).execute().use { response ->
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
        private val LOCAL_PLACEHOLDER = Regex("http://localhost:1(?![0-9])")
        private const val KEY_EPISODE = "episodeKey"
        private const val KEY_TITLE = "title"
        private const val KEY_URL = "url"
        private const val KEY_HEADERS = "headers"
        private const val KEY_AUDIO = "audioUrl"
        private const val KEY_LOCAL_SERVER = "localServer"
        private const val KEY_SERIES = "series"

        private fun parseHeaders(raw: String?): Map<String, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            val obj = JSONObject(raw)
            return buildMap {
                obj.keys().forEach { name -> put(name, obj.optString(name)) }
            }
        }

        private fun encodeHeaders(headers: Headers?): String? {
            if (headers == null || headers.size == 0) return null
            val obj = JSONObject()
            headers.forEach { (name, value) -> obj.put(name, value) }
            return obj.toString()
        }

        private fun buildFfmpegArgs(
            url: String,
            audioUrl: String?,
            headers: Map<String, String>,
            isHls: Boolean,
            outputPath: String,
        ): Array<String> = buildList {
            add("-y")
            val headerLines = headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }
            if (headerLines.isNotEmpty()) {
                add("-headers")
                add(headerLines)
            }
            add("-i")
            add(url)
            if (!audioUrl.isNullOrBlank()) {
                if (headerLines.isNotEmpty()) {
                    add("-headers")
                    add(headerLines)
                }
                add("-i")
                add(audioUrl)
                add("-map")
                add("0:v:0")
                add("-map")
                add("1:a:0")
            }
            add("-c")
            add("copy")
            if (isHls) {
                add("-bsf:a")
                add("aac_adtstoasc")
            }
            add("-movflags")
            add("+faststart")
            add("-f")
            add("mp4")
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
            val data = Data.Builder()
                .putString(KEY_EPISODE, episodeKey)
                .putString(KEY_TITLE, title)
                .putString(KEY_URL, video.videoUrl)
                .putString(KEY_HEADERS, encodeHeaders(video.headers))
                .putString(KEY_AUDIO, primaryAudio)
                .putBoolean(KEY_LOCAL_SERVER, video.usesHttpServer())
                .putString(KEY_SERIES, seriesEncoded)
                .build()
            val request = OneTimeWorkRequestBuilder<VideoDownloadWorker>()
                .setInputData(data)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "watch-download-${Hash.sha256(episodeKey).take(16)}",
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }
}
