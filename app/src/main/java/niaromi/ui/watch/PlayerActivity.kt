package niaromi.ui.watch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Log
import android.view.Gravity
import android.view.SurfaceHolder
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import eu.kanade.tachiyomi.animesource.model.HttpServer
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import `is`.xyz.mpv.BaseMPVView
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPV.mpvEvent
import `is`.xyz.mpv.MPVNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import niaromi.R
import niaromi.app.di.appGraph
import niaromi.ui.base.activity.BaseActivity
import java.io.File

internal fun videoIntent(context: Context, uri: Uri, title: String? = null, video: Video? = null): Intent {
    return Intent(context, PlayerActivity::class.java).setData(uri).apply {
        putExtra("title", title)
        if (video != null) {
            putExtra("localServer", video.usesHttpServer())
            putExtra(
                "audio",
                Bundle().apply {
                    video.audioTracks.forEach { putString(it.url, it.lang) }
                },
            )
            putExtra(
                "options",
                Bundle().apply {
                    video.mpvArgs.filter {
                        validPlayerOption(it.first, it.second)
                    }.forEach { putString(it.first, it.second) }
                },
            )
            putExtra(
                "headers",
                Bundle().apply {
                    video.headers?.forEach { (name, value) -> putString(name, value) }
                },
            )
            putExtra(
                "subtitles",
                Bundle().apply {
                    video.subtitleTracks.forEach { putString(it.url, it.lang) }
                },
            )
        }
    }
}

class PlayerActivity : BaseActivity(), MPV.EventObserver, MPV.LogObserver {
    private lateinit var engine: MPV
    private var server: HttpServer? = null
    private val episode by lazy { intent.getStringExtra("episode") }

    private fun startServer() {
        val title = decodeTitle(requireNotNull(intent.getStringExtra("series")))
        val extensions = AnimeExtensions(applicationContext)
        val plugin = extensions.installed().first { it.pkg == title.pkg && extensions.trusted(it) }
        val source = extensions.sources(plugin).first { it.id == title.sourceId } as AnimeHttpSource
        val local = requireNotNull(source.createHttpServer())
        server = local
        local.start()
        check(local.isRunning() && local.listeningPort > 0)
    }

    private fun streamUrl(raw: String): String {
        val port = server?.listeningPort ?: return raw
        return raw.replace(Regex("http://localhost:1(?![0-9])"), "http://127.0.0.1:$port")
    }

    private val audio by lazy { getSystemService(AudioManager::class.java)!! }
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setOnAudioFocusChangeListener { if (it < 0) pauseForAudio() }
            .build()
    }
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = pauseForAudio()
    }

    private fun pauseForAudio() {
        playing = false
        updatePlayback()
        showControls()
    }

    private val playerPrefs by lazy { getSharedPreferences("video_player", MODE_PRIVATE) }
    private val decoder by lazy {
        VideoDecoder.entries.firstOrNull { it.name == playerPrefs.getString("decoder", null) } ?: VideoDecoder.Auto
    }
    private var softwareRetry = false

    @Volatile private var decoderError = false

    @Volatile private var issue: String? = null
    override fun logMessage(prefix: String, level: Int, text: String) {
        if (level <= MPV.mpvLogLevel.MPV_LOG_LEVEL_ERROR &&
            (prefix.startsWith("vd") || "mediacodec" in text.lowercase() || "video decoder" in text.lowercase())
        ) {
            decoderError = true
        }
        val reason = when {
            "HTTP error" in text -> Regex("HTTP error [0-9]{3}").find(text)?.value ?: "HTTP error"
            "timed out" in text -> "Network timeout"
            "certificate" in text.lowercase() -> "Certificate error"
            "resolve hostname" in text -> "Host unavailable"
            else -> null
        }
        if (reason != null) {
            issue = reason
            Log.w("WatchMPV", reason)
        }
    }

    init {
        registerSecureActivity(this)
    }

    private val history by lazy { WatchHistory(this) }
    private val uri get() = requireNotNull(intent.data)
    private val titleText by lazy {
        intent.getStringExtra("title") ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "Video"
    }
    private val root by lazy { FrameLayout(this) }
    private val hud = PlayerHud()
    private var waitingSince: Long? = null
    private var connectingSince: Long? = null
    private var bufferTarget = 8
    private var surface: BaseMPVView? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var position = 0L
    private var playing = true
    private var ready = false
    private var resumed = false
    private var ended = false
    private var session: StreamSession? = null
    private val qualityLabel = mutableStateOf<String?>(null)
    private var switching = false
    private var lastChange = SystemClock.elapsedRealtime()
    private var fastSamples = 0
    private var choosing = false
    private var handingOff = false

    private val fitModeState = androidx.compose.runtime.mutableIntStateOf(0)
    private val zoomState = androidx.compose.runtime.mutableFloatStateOf(0f)
    private val volumeState = androidx.compose.runtime.mutableFloatStateOf(1f)
    private val canDownloadState = mutableStateOf(false)
    private val isDownloadingState = mutableStateOf(false)
    private val hasEpisodesState = mutableStateOf(false)
    private val sheetState = mutableStateOf<PlayerSheet?>(null)
    private var fitMode: Int
        get() = fitModeState.intValue
        set(value) {
            fitModeState.intValue = value
        }
    private var portrait = false

    override fun onCreate(savedInstanceState: Bundle?) {
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        super.onCreate(savedInstanceState)
        val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        volumeState.floatValue = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol
        hasEpisodesState.value = StreamSession.queue != null
        episode?.let { epKey ->
            lifecycleScope.launch {
                VideoDownloadStore.observeQueue(applicationContext).collect { jobs ->
                    val job = jobs.firstOrNull { it.episodeKey == epKey }
                    isDownloadingState.value = job?.status == VideoDownloadStatus.Queued ||
                        job?.status == VideoDownloadStatus.Downloading ||
                        job?.status == VideoDownloadStatus.Saving
                }
            }
        }
        session = StreamSession.active?.takeIf { it.id == intent.getStringExtra("session") }
        session?.let {
            val current = it.intent(this, titleText)
            intent.data = current.data
            intent.putExtras(current)
            qualityLabel.value = it.label
        }
        val pendingId = intent.getStringExtra("pendingStream")
        val pendingRequest = StreamSession.pending?.takeIf { it.id == pendingId }
        if (pendingRequest != null) StreamSession.pending = null
        val initialUri = intent.data
        position = savedInstanceState?.getLong("position") ?: if (appGraph.basePreferences.incognitoMode.get()) {
            0L
        } else {
            (
                episode?.let { history.position(it) }
                    ?: initialUri?.let { data -> history.lastVideo()?.takeIf { it.uri == data }?.position }
                    ?: 0
                ).toLong()
        }
        softwareRetry = savedInstanceState?.getBoolean("softwareRetry") == true
        playing = savedInstanceState?.getBoolean("playing") ?: true
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        volumeControlStream = AudioManager.STREAM_MUSIC
        buildControls()
        setContentView(root)
        lifecycleScope.launch {
            if (intent.data == null) {
                val request = pendingRequest
                if (request == null) {
                    fail()
                    return@launch
                }
                val resolved = try {
                    withContext(Dispatchers.IO) { request.resolve() }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.e("PlayerActivity", "Failed to resolve stream", e)
                    issue = e.message?.take(120) ?: "Unable to play video"
                    if (!isFinishing && !isDestroyed) fail()
                    return@launch
                }
                if (isFinishing || isDestroyed) return@launch
                StreamSession.active = resolved
                session = resolved
                val current = resolved.intent(this@PlayerActivity, titleText)
                intent.data = current.data
                intent.putExtras(current)
                qualityLabel.value = resolved.label
                canDownloadState.value = episode != null && intent.data?.scheme in listOf("http", "https")
            } else {
                canDownloadState.value = episode != null && uri.scheme in listOf("http", "https") && session != null
            }
            val dir = File(filesDir, "mpv")
            val path = try {
                withContext(Dispatchers.IO) {
                    dir.mkdirs()
                    val target = File(dir, "cacert.pem")
                    if (target.lastModified() < File(applicationInfo.sourceDir).lastModified()) {
                        assets.open("cacert.pem").use { input -> target.outputStream().use { input.copyTo(it) } }
                    }
                    if (intent.getBooleanExtra("localServer", false)) startServer()
                    when (uri.scheme) {
                        "content" -> {
                            val fd = requireNotNull(contentResolver.openFileDescriptor(uri, "r"))
                            descriptor = fd
                            "fd://${fd.fd}"
                        }
                        "file" -> requireNotNull(uri.path)
                        "https", "http" -> streamUrl(uri.toString())
                        else -> error("Unsupported video")
                    }
                }
            } catch (e: Exception) {
                Log.e("PlayerActivity", "Failed to prepare stream", e)
                if (!isDestroyed) fail() else releaseInput()
                return@launch
            }
            if (isFinishing || isDestroyed) return@launch
            val view = layoutInflater.inflate(R.layout.watch_surface, root, false) as WatchSurface
            engine = MPV(this@PlayerActivity) {
                it.setOptionString("config-dir", dir.path)
                it.setOptionString("gpu-shader-cache-dir", cacheDir.path)
                it.setOptionString("config", "no")
            }
            configure(dir)
            view.mpv = engine
            view.initialPath = path
            surface = view
            engine.addObserver(this@PlayerActivity)
            engine.addLogObserver(this@PlayerActivity)
            root.addView(view, 0)
            updatePlayback()
            root.post(refresh)
        }
    }

    private val lowMemory by lazy {
        val am = getSystemService(android.app.ActivityManager::class.java)
        val memInfo = android.app.ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        am?.isLowRamDevice == true || memInfo.totalMem in 1..(3L * 1024 * 1024 * 1024)
    }

    private var polling = false

    private fun configure(dir: File) {
        fun option(name: String, value: String) {
            engine.setOptionString(name, value)
        }
        option("profile", "fast")
        option("vo", "gpu")
        option("idle", "yes")
        option("hwdec", if (softwareRetry) VideoDecoder.Software.option else decoder.option)
        option("framedrop", "vo")
        option("scale", "bilinear")
        option("cscale", "bilinear")
        option("dscale", "bilinear")
        option("deband", "no")
        option("dither", "no")
        option("hr-seek", "no")
        if (lowMemory) {
            option("vd-lavc-fast", "yes")
            option("vd-lavc-skiploopfilter", "nonref")
        }
        option("sub-font", "sans-serif")
        option("sub-use-margins", "no")
        option("sub-scale-by-window", "no")
        option("ytdl", "no")
        option("tls-verify", "yes")
        option("tls-ca-file", File(dir, "cacert.pem").path)
        // Work around black or corrupted frames on some hardware decoders (mpv-player/mpv#14651).
        option("vd-lavc-film-grain", "cpu")
        option("slang", "en,eng")
        option("sub-auto", "no")
        option("cache", "auto")
        option("cache-secs", if (lowMemory) "30" else "60")
        option("demuxer-max-bytes", if (lowMemory) "20MiB" else "48MiB")
        option("demuxer-max-back-bytes", if (lowMemory) "8MiB" else "16MiB")
        option("cache-pause-initial", "yes")
        option("cache-pause-wait", bufferTarget.toString())
        option("network-timeout", "15")
        if (uri.scheme != "content") option("demuxer-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_delay_max=5")
        intent.getBundleExtra("options")?.let { options ->
            for (key in options.keySet()) option(key, options.getString(key).orEmpty())
        }
        if (position > 0) option("start", (position / 1000.0).toString())
        intent.getBundleExtra("headers")?.let { headers ->
            val fields = headers.keySet().mapNotNull { key ->
                val value = headers.getString(key) ?: return@mapNotNull null
                if (key.equals("User-Agent", true)) {
                    option("user-agent", value)
                    null
                } else {
                    "$key: ${value.replace(",", "\\,")}"
                }
            }
            option("http-header-fields", fields.joinToString(","))
        }
    }

    private fun showControls() = hud.show()

    private fun buildControls() {
        root.setBackgroundColor(Color.BLACK)
        root.addView(
            androidx.compose.ui.platform.ComposeView(this).apply {
                setContent {
                    val fitLabel = when (fitModeState.intValue) {
                        1 -> "Fill"
                        2 -> "Stretch"
                        else -> "Fit"
                    }
                    PlayerOverlay(
                        hud = hud,
                        title = titleText,
                        quality = qualityLabel.value,
                        fitLabel = fitLabel,
                        zoomLevel = zoomState.floatValue,
                        volume = volumeState.floatValue,
                        canDownload = canDownloadState.value,
                        isDownloading = isDownloadingState.value,
                        hasEpisodes = hasEpisodesState.value,
                        sheet = sheetState.value,
                        onDismissSheet = {
                            sheetState.value = null
                            choosing = false
                        },
                        chooseQuality = ::chooseQuality,
                        cycleFit = {
                            val next = (fitMode + 1) % 3
                            fitMode = next
                            applyVideoFit(next)
                        },
                        onZoomChange = { zoom ->
                            zoomState.floatValue = zoom
                            fitMode = if (zoom >= 0.97f) 1 else 0
                            if (surface != null && !isFinishing && !isDestroyed && ::engine.isInitialized) {
                                engine.setPropertyString("keepaspect", "yes")
                                engine.setPropertyDouble("panscan", zoom.toDouble())
                            }
                        },
                        onVolumeChange = { level ->
                            volumeState.floatValue = level
                            val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            audio.setStreamVolume(
                                AudioManager.STREAM_MUSIC,
                                (level * maxVol).toInt().coerceIn(0, maxVol),
                                0,
                            )
                        },
                        onDownload = {
                            val epKey = episode ?: return@PlayerOverlay
                            if (isDownloadingState.value) {
                                VideoDownloadWorker.cancel(applicationContext, epKey)
                                Toast.makeText(
                                    this@PlayerActivity,
                                    "Download cancelled",
                                    Toast.LENGTH_SHORT,
                                ).show()
                                return@PlayerOverlay
                            }
                            val active = session?.activeVideo ?: return@PlayerOverlay
                            VideoDownloadWorker.enqueue(
                                applicationContext,
                                epKey,
                                titleText,
                                active,
                                intent.getStringExtra("series"),
                            )
                            Toast.makeText(
                                this@PlayerActivity,
                                "Downloading for offline viewing…",
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        onEpisodes = ::chooseEpisodeOrSeason,
                        close = { finish() },
                        toggle = {
                            playing = !playing
                            updatePlayback()
                        },
                        seek = { seconds ->
                            if (ready) {
                                hud.seconds = seconds
                                hud.waiting = true
                                position = seconds * 1000L
                                lifecycleScope.launch(Dispatchers.IO) {
                                    if (surface != null && !isFinishing && !isDestroyed) {
                                        engine.command("seek", seconds.toString(), "absolute+keyframes")
                                    }
                                }
                            }
                        },
                        audio = { if (ready) tracks(false) },
                        captions = { if (ready) tracks(true) },
                        settings = { if (ready) playbackOptions() },
                        reconnect = {
                            saveTime()
                            recreate()
                        },
                        rotate = {
                            portrait = !portrait
                            requestedOrientation = if (portrait) {
                                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            } else {
                                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                            }
                        },
                    )
                }
            },
            FrameLayout.LayoutParams(-1, -1),
        )
    }

    private fun chooseEpisodeOrSeason(loading: Boolean = false, error: String? = null) {
        val queue = StreamSession.queue ?: return
        val hasSeasons = queue.seasons.size > 1
        sheetState.value = PlayerSheet.Episodes(
            title = if (hasSeasons) "Seasons & Episodes" else "Episodes",
            seasons = if (hasSeasons) {
                queue.seasons.mapIndexed { index, season ->
                    seasonLabel(season.title, index) to (season.url == queue.activeSeasonUrl)
                }
            } else {
                emptyList()
            },
            episodes = queue.episodes.map { ep ->
                ep.name to (queue.keyFor(ep) == queue.currentEpisodeKey)
            },
            loading = loading,
            error = error,
            onSeasonSelect = { seasonIndex ->
                val chosenSeason = queue.seasons.getOrNull(seasonIndex) ?: return@Episodes
                chooseEpisodeOrSeason(loading = true)
                lifecycleScope.launch {
                    try {
                        val eps = withContext(Dispatchers.IO) { queue.loadSeasonEpisodes(chosenSeason) }
                        if (eps.isEmpty()) {
                            chooseEpisodeOrSeason(error = "No episodes in this season")
                            return@launch
                        }
                        StreamSession.queue = EpisodeQueue(
                            seriesTitle = queue.seriesTitle,
                            seriesEncoded = queue.seriesEncoded,
                            episodes = eps,
                            currentEpisodeKey = queue.currentEpisodeKey,
                            keyFor = queue.keyFor,
                            seasons = queue.seasons,
                            activeSeasonUrl = chosenSeason.url,
                            resolveEpisode = queue.resolveEpisode,
                            loadSeasonEpisodes = queue.loadSeasonEpisodes,
                        )
                        chooseEpisodeOrSeason()
                    } catch (e: Exception) {
                        coroutineContext.ensureActive()
                        chooseEpisodeOrSeason(error = e.message?.take(100) ?: "Could not load season")
                    }
                }
            },
            onEpisodeSelect = { epIndex ->
                val chosenEp = queue.episodes.getOrNull(epIndex) ?: return@Episodes
                sheetState.value = null
                val epKey = queue.keyFor(chosenEp)
                val requestId = java.util.UUID.randomUUID().toString()
                saveTime()
                handingOff = true
                StreamSession.pending = PendingStream(requestId) { queue.resolveEpisode(chosenEp) }
                StreamSession.queue = EpisodeQueue(
                    seriesTitle = queue.seriesTitle,
                    seriesEncoded = queue.seriesEncoded,
                    episodes = queue.episodes,
                    currentEpisodeKey = epKey,
                    keyFor = queue.keyFor,
                    seasons = queue.seasons,
                    activeSeasonUrl = queue.activeSeasonUrl,
                    resolveEpisode = queue.resolveEpisode,
                    loadSeasonEpisodes = queue.loadSeasonEpisodes,
                )
                startActivity(
                    Intent(this, PlayerActivity::class.java).apply {
                        putExtra("title", "${queue.seriesTitle} · ${chosenEp.name}")
                        putExtra("pendingStream", requestId)
                        putExtra("episodeNumber", trackedNumber(chosenEp.episode_number))
                        putExtra("episode", epKey)
                        putExtra("series", queue.seriesEncoded)
                    },
                )
                finish()
            },
        )
    }

    private fun chooseQuality() {
        val streams = session ?: return
        if (switching || choosing) return
        choosing = true
        val labels = listOf("Auto · adjust to network") + streams.choices.map {
            it.videoTitle.ifBlank { if (it.height > 0) "${it.height}p" else "Original" }
        }
        val checked = if (streams.automatic) 0 else 1 + streams.choices.indexOf(streams.selected)
        sheetState.value = PlayerSheet.Choices(
            title = "Video quality",
            options = labels,
            selectedIndex = checked,
            onSelect = { index ->
                sheetState.value = null
                choosing = false
                streams.automatic = index == 0
                qualityLabel.value = streams.label
                val target = if (index == 0) {
                    streams.adaptiveChoice(networkKbps(this), streams.selected.requiredKbps > networkKbps(this))
                } else {
                    streams.choices[index - 1]
                }
                if (target != null && target !== streams.selected) changeQuality(target)
            },
        )
    }

    private fun restartPlayer() {
        switching = true
        saveTime()
        recreate()
    }

    private fun tryAutoFallback(): Boolean {
        if (switching || isFinishing || isDestroyed) return true
        if (shouldRetrySoftware(decoder, softwareRetry, decoderError)) {
            softwareRetry = true
            Toast.makeText(this, "Retrying with software decoding…", Toast.LENGTH_SHORT).show()
            restartPlayer()
            return true
        }
        val streams = session ?: return false
        if (!streams.automatic) return false
        switching = true
        Toast.makeText(this, "Checking other streams…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val recovered = try {
                kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                    withContext(Dispatchers.IO) { streams.recover() }
                } == true
            } catch (_: Exception) {
                coroutineContext.ensureActive()
                false
            } catch (_: LinkageError) {
                false
            }
            if (isDestroyed || isFinishing) return@launch
            if (recovered) {
                restartPlayer()
            } else {
                switching = false
                fail()
            }
        }
        return true
    }

    private fun changeQuality(target: Video) {
        val streams = session ?: return
        if (switching || isFinishing) return
        switching = true
        lastChange = SystemClock.elapsedRealtime()
        connectingSince = null
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { streams.switchTo(target) }
                saveTime()
                recreate()
            } catch (_: Exception) {
                coroutineContext.ensureActive()
                switching = false
                if (!ready && streams.automatic && tryAutoFallback()) return@launch
                Toast.makeText(this@PlayerActivity, "Quality unavailable", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun adapt(now: Long, stalledMs: Long) {
        val streams = session ?: return
        if (!streams.automatic || switching || choosing || !playing || !resumed) return
        val age = now - lastChange
        if (stalledMs >= 5000 && age >= 10000) {
            streams.adaptiveChoice(0, true)?.let(::changeQuality)
            return
        }
        if (!ready || hud.waiting || hud.buffered - hud.seconds < 15) {
            fastSamples = 0
            return
        }
        val kbps = (engine.getPropertyDouble("cache-speed") ?: 0.0).div(125).toInt()
        val higher = streams.adaptiveChoice(kbps, false)
        fastSamples = if (higher == null) 0 else fastSamples + 1
        if (higher != null && age >= 30000 && fastSamples >= 6) changeQuality(higher)
    }

    private fun playbackOptions() {
        val canDownload = episode != null && uri.scheme in listOf("http", "https") && session != null
        val downloadLabel = if (isDownloadingState.value) "Cancel download" else "Save offline"
        val names = buildList {
            add("Speed")
            add("Subtitle size")
            add("Subtitle delay")
            add("Audio delay")
            add("Video fit")
            val current = if (softwareRetry) "Auto (software)" else decoder.label
            add("Decoder · $current")
            if (session != null) add("Test current server")
            if (canDownload) add(downloadLabel)
        }
        sheetState.value = PlayerSheet.Choices(
            title = "Playback",
            options = names,
            onSelect = { index ->
                when (index) {
                    0 -> adjust(names[index], "speed", listOf(0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0), "×")
                    1 -> adjust(names[index], "sub-scale", listOf(0.75, 1.0, 1.25, 1.5, 2.0), "×")
                    2, 3 -> adjust(
                        names[index],
                        if (index == 2) "sub-delay" else "audio-delay",
                        (-8..8).map { it / 4.0 },
                        " s",
                    )
                    4 -> sheetState.value = PlayerSheet.Choices(
                        title = names[index],
                        options = listOf("Fit", "Fill", "Stretch"),
                        selectedIndex = fitMode,
                        onSelect = { choice ->
                            fitMode = choice
                            applyVideoFit(choice)
                            sheetState.value = null
                        },
                    )
                    5 -> sheetState.value = PlayerSheet.Choices(
                        title = "Video decoder",
                        options = VideoDecoder.entries.map { it.label },
                        selectedIndex = decoder.ordinal,
                        onSelect = { choice ->
                            val next = VideoDecoder.entries[choice]
                            sheetState.value = null
                            if (next != decoder || softwareRetry) {
                                softwareRetry = false
                                playerPrefs.edit { putString("decoder", next.name) }
                                restartPlayer()
                            }
                        },
                    )
                    6 -> {
                        sheetState.value = null
                        val active = session?.activeVideo ?: return@Choices
                        Toast.makeText(this, "Testing server…", Toast.LENGTH_SHORT).show()
                        lifecycleScope.launch {
                            videoCheck(CheckStage.Server, { result ->
                                Toast.makeText(this@PlayerActivity, result.summary, Toast.LENGTH_LONG).show()
                            }) {
                                probeServer(appGraph.networkHelper.client, active)
                            }
                        }
                    }
                    7 -> {
                        sheetState.value = null
                        val epKey = episode ?: return@Choices
                        if (isDownloadingState.value) {
                            VideoDownloadWorker.cancel(applicationContext, epKey)
                            Toast.makeText(this, "Download cancelled", Toast.LENGTH_SHORT).show()
                        } else {
                            val active = session?.activeVideo ?: return@Choices
                            VideoDownloadWorker.enqueue(
                                applicationContext,
                                epKey,
                                titleText,
                                active,
                                intent.getStringExtra("series"),
                            )
                            Toast.makeText(this, "Downloading for offline viewing…", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
        )
    }

    private fun applyVideoFit(choice: Int) {
        if (!::engine.isInitialized) return
        when (choice) {
            1 -> {
                zoomState.floatValue = 1f
                engine.setPropertyString("keepaspect", "yes")
                engine.setPropertyDouble("panscan", 1.0)
            }
            2 -> {
                zoomState.floatValue = 0f
                engine.setPropertyString("keepaspect", "no")
                engine.setPropertyDouble("panscan", 0.0)
            }
            else -> {
                zoomState.floatValue = 0f
                engine.setPropertyString("keepaspect", "yes")
                engine.setPropertyDouble("panscan", 0.0)
            }
        }
    }

    private fun adjust(title: String, property: String, values: List<Double>, unit: String) {
        val selected = values.indexOf(engine.getPropertyDouble(property))
        sheetState.value = PlayerSheet.Choices(
            title = title,
            options = values.map { "$it$unit" },
            selectedIndex = selected,
            onSelect = { index ->
                engine.setPropertyDouble(property, values[index])
                sheetState.value = null
            },
        )
    }

    private fun tracks(subs: Boolean) {
        val type = if (subs) "sub" else "audio"
        val property = if (subs) "sid" else "aid"
        val tracks = mutableListOf("no" to "Off")
        repeat(engine.getPropertyInt("track-list/count") ?: 0) { index ->
            val key = "track-list/$index"
            if (engine.getPropertyString("$key/type") == type) {
                val id = engine.getPropertyString("$key/id") ?: return@repeat
                val label = engine.getPropertyString("$key/title")
                    ?: engine.getPropertyString("$key/lang") ?: "Track $id"
                tracks.add(id to label)
            }
        }
        if (tracks.size == 1) {
            Toast.makeText(
                this,
                if (subs) "No selectable subtitles. Text in the picture cannot be changed." else "No audio tracks",
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        val current = engine.getPropertyString(property)
        sheetState.value = PlayerSheet.Choices(
            title = if (subs) "Subtitles" else "Audio",
            options = tracks.map { it.second },
            selectedIndex = tracks.indexOfFirst { it.first == current },
            onSelect = { index ->
                engine.setPropertyString(property, tracks[index].first)
                sheetState.value = null
            },
        )
    }

    private fun addTracks(subs: Boolean) {
        if (surface == null || isFinishing || isDestroyed) return
        val tracks = intent.getBundleExtra(if (subs) "subtitles" else "audio") ?: return
        val urls = tracks.keySet().filter { Uri.parse(it).scheme in listOf("http", "https") }
        if (urls.isEmpty()) return
        val preferred = if (subs) {
            urls.firstOrNull {
                tracks.getString(it).orEmpty().lowercase().substringBefore('-').substringBefore(' ') in
                    listOf("en", "eng", "english")
            } ?: urls.firstOrNull()
        } else {
            urls.firstOrNull()?.takeIf { engine.getPropertyInt("aid") == null }
        }
        urls.forEach { url ->
            if (surface == null || isFinishing || isDestroyed) return
            engine.command(
                if (subs) "sub-add" else "audio-add",
                streamUrl(url),
                if (url == preferred) "select" else "auto",
                tracks.getString(url).orEmpty(),
            )
        }
    }

    private val refresh = object : Runnable {
        override fun run() {
            if (surface == null || isFinishing || isDestroyed) return
            if (resumed && playing && shouldRetrySoftware(decoder, softwareRetry, decoderError) &&
                engine.getPropertyInt("video-params/w") == null && !switching
            ) {
                tryAutoFallback()
                return
            }
            if (!ready && resumed && playing && !switching && !choosing &&
                uri.scheme !in listOf("content", "file")
            ) {
                val now = SystemClock.elapsedRealtime()
                val start = connectingSince ?: now.also { connectingSince = it }
                if (now - start >= 10_000L && session?.automatic == true) {
                    connectingSince = now
                    tryAutoFallback()
                }
            }
            if (ready && !polling) {
                polling = true
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        if (surface == null || isFinishing || isDestroyed) return@launch
                        val timePos = if (!ended) engine.getPropertyDouble("time-pos") else null
                        val duration = engine.getPropertyInt("duration") ?: 0
                        val cacheDuration = engine.getPropertyInt("demuxer-cache-duration") ?: 0
                        val pausedForCache = engine.getPropertyBoolean("paused-for-cache") == true
                        val seeking = engine.getPropertyBoolean("seeking") == true
                        val now = SystemClock.elapsedRealtime()
                        val waitFlag = pausedForCache || seeking
                        withContext(Dispatchers.Main) {
                            if (surface == null || isFinishing || isDestroyed) return@withContext
                            timePos?.let { position = (it * 1000).toLong() }
                            hud.seconds = (position / 1000).toInt()
                            hud.duration = duration
                            hud.buffered = hud.seconds + cacheDuration
                            hud.waiting = waitFlag
                            val waiting = resumed && playing && hud.waiting &&
                                uri.scheme !in listOf("content", "file")
                            waitingSince = if (waiting) waitingSince ?: now else null
                            val elapsed = now - (waitingSince ?: now)
                            if (elapsed >= 20_000L && session?.automatic == true && !choosing) {
                                tryAutoFallback()
                            } else {
                                adapt(now, elapsed)
                            }
                            hud.retry = elapsed >= 20000L
                            val target = bufferSeconds(elapsed)
                            if (bufferTarget != target && ready) {
                                bufferTarget = target
                                lifecycleScope.launch(Dispatchers.IO) {
                                    if (surface != null && !isFinishing && !isDestroyed) {
                                        engine.setPropertyDouble("cache-pause-wait", target.toDouble())
                                    }
                                }
                            }
                        }
                    } finally {
                        polling = false
                    }
                }
            }
            root.postDelayed(this, 1000)
        }
    }

    private fun saveTime() {
        if (ready && !ended) engine.getPropertyDouble("time-pos")?.let { position = (it * 1000).toLong() }
    }

    private fun fail() {
        Toast.makeText(this, (issue ?: "Unable to play video") + ". Try another stream.", Toast.LENGTH_LONG).show()
        finish()
    }

    override fun event(eventId: Int, data: MPVNode) {
        root.post {
            if (surface == null || isFinishing || switching) return@post
            when (eventId) {
                mpvEvent.MPV_EVENT_FILE_LOADED -> {
                    ready = true
                    connectingSince = null
                    issue = null
                    showControls()
                    lifecycleScope.launch(Dispatchers.IO) {
                        addTracks(true)
                        addTracks(false)
                    }
                }
                mpvEvent.MPV_EVENT_END_FILE -> {
                    if (!ready || data["file_error"] != null) {
                        if (tryAutoFallback()) return@post
                        fail()
                    } else {
                        ended = true
                        position = 0
                        finish()
                    }
                }
            }
        }
    }
    override fun eventProperty(property: String) = Unit
    override fun eventProperty(property: String, value: Long) = Unit
    override fun eventProperty(property: String, value: Double) = Unit
    override fun eventProperty(property: String, value: Boolean) = Unit
    override fun eventProperty(property: String, value: String) = Unit
    override fun eventProperty(property: String, value: MPVNode) = Unit

    private fun updatePlayback() {
        if (surface == null) return
        if (resumed && playing) {
            playing = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            audio.abandonAudioFocusRequest(focus)
        }
        val active = resumed && playing
        root.keepScreenOn = active
        hud.playing = playing
        engine.setPropertyBoolean("pause", !active)
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this,
            unplugged,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        resumed = true
        updatePlayback()
    }

    override fun onPause() {
        unregisterReceiver(unplugged)
        resumed = false
        updatePlayback()
        saveTime()
        if (ready &&
            !appGraph.basePreferences.incognitoMode.get()
        ) {
            if (ended) {
                episode?.let { key ->
                    history.setWatched(key, true)
                    if (appGraph.trackPreferences.autoUpdateTrack.get()) {
                        intent.getStringExtra("series")?.let { series ->
                            AnimeProgressWorker.enqueue(
                                this,
                                decodeTitle(series).key,
                                intent.getIntExtra("episodeNumber", 0),
                            )
                        }
                    }
                }
            }
            if (intent.data != null) {
                history.save(
                    WatchedVideo(
                        uri,
                        titleText,
                        position.toInt(),
                        episode,
                        intent.getStringExtra("series"),
                        intent.getStringExtra("quality"),
                    ),
                )
            }
        }
        super.onPause()
    }

    override fun onDestroy() {
        if (isFinishing && session != null && session === StreamSession.active) StreamSession.active = null
        if (isFinishing && !handingOff && StreamSession.pending == null) StreamSession.queue = null
        root.removeCallbacks(refresh)
        surface?.let {
            surface = null
            engine.removeObserver(this)
            engine.removeLogObserver(this)
            it.mpv = null
            engine.close()
        }
        releaseInput()
        super.onDestroy()
    }

    private fun releaseInput() {
        server?.stop()
        server = null
        descriptor?.close()
        descriptor = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong("position", position)
        outState.putBoolean("playing", playing)
        outState.putBoolean("softwareRetry", softwareRetry)
        super.onSaveInstanceState(outState)
    }
}

internal class WatchSurface(context: Context, attrs: AttributeSet) : BaseMPVView(context, attrs) {
    var initialPath: String? = null
    override fun surfaceCreated(holder: SurfaceHolder) {
        super.surfaceCreated(holder)
        initialPath?.let {
            mpv?.command("loadfile", it, "replace")
            initialPath = null
        }
    }
}

internal fun validPlayerOption(key: String, value: String): Boolean {
    if (value.any { it.isISOControl() }) return false
    return when (key) {
        "user-agent", "referrer", "alang", "slang", "http-header-fields", "demuxer-lavf-format" -> true
        "audio-delay", "sub-delay", "sub-scale", "speed", "video-aspect-override",
        "hls-bitrate", "network-timeout",
        -> value.toDoubleOrNull()?.isFinite() == true
        "cache", "cache-pause", "http-persistent", "http-reconnect", "correct-pts" -> value in listOf(
            "auto",
            "yes",
            "no",
        )
        "demuxer-lavf-o" -> value.split(',').all {
            it.substringAfter('=', "").toIntOrNull() != null &&
                it.substringBefore('=') in listOf(
                    "reconnect",
                    "reconnect_streamed",
                    "reconnect_delay_max",
                    "reconnect_on_network_error",
                    "http_persistent",
                    "http_multiple",
                    "live_start_index",
                    "seekable",
                )
        }
        else -> false
    }
}

// Keep read-ahead independent of the amount required to restart after a long stall.
internal fun bufferSeconds(waitMs: Long): Int = if (waitMs >= 12000L) 4 else 8
