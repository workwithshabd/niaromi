package niaromi.ui.watch

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.navigation3.runtime.result.LocalResultEventBus
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import niaromi.core.common.util.system.logcat
import niaromi.core.navigation.LocalNavigator
import niaromi.core.navigation.WebViewRoute
import niaromi.presentation.core.util.isTabletUi
import niaromi.ui.browse.extension.details.SourcePreferencesScreen
import niaromi.ui.home.ShowBottomNavEvent
import okhttp3.HttpUrl.Companion.toHttpUrl

private sealed class Page(val label: String) {
    data object Opening : Page("Opening source…")
    class Configure(val source: ConfigurableAnimeSource) : Page(source.name)
    class Sources(val plugin: AnimePlugin, val list: List<AnimeSource>) : Page(plugin.name)
    class SourceInfo(val plugin: AnimePlugin, val source: AnimeSource) : Page(source.name)
    class Details(
        val origin: SourceInfo?,
        val title: AnimeTitle,
        cached: EpisodeList? = null,
    ) : Page(title.anime.title) {
        val restored = cached
        var episodes by mutableStateOf(cached?.episodes)
        var seasons by mutableStateOf(cached?.seasons)
        var activeSeason by mutableStateOf<SAnime?>(
            cached?.seasons?.find { it.url == cached.activeSeasonUrl } ?: cached?.seasons?.firstOrNull(),
        )
    }
}

@Composable
internal fun VideoSourceScreen(pkg: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val library = remember { AnimeLibrary(context) }
    val player = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    WatchBrowser(null, library, null, onClose, pkg) { player.launch(it) }
}

@Composable
internal fun WatchBrowser(
    initial: AnimeTitle?,
    library: AnimeLibrary,
    resume: WatchedVideo?,
    onClose: () -> Unit,
    pkg: String = requireNotNull(initial).pkg,
    onSearch: (String) -> Unit = {},
    siblings: List<AnimeTitle> = emptyList(),
    onSelect: (AnimeTitle) -> Unit = {},
    autoPlay: Boolean = false,
    play: (Intent) -> Unit,
) {
    val context = LocalContext.current
    val resultEventBus = LocalResultEventBus.current
    DisposableEffect(resultEventBus) {
        resultEventBus.sendResult(ShowBottomNavEvent(false))
        onDispose { resultEventBus.sendResult(ShowBottomNavEvent(true)) }
    }
    val history = remember { WatchHistory(context) }
    var pending by remember { mutableStateOf(resume) }
    var startNext by remember { mutableStateOf(autoPlay) }
    val extensions = remember { AnimeExtensions(context) }
    val stack = remember {
        mutableStateListOf<Page>(Page.Opening).apply {
            if (initial != null && library.saved(initial)) {
                library.lists.peek(initial)?.let { add(Page.Details(null, initial, it)) }
            }
        }
    }
    val page = stack.last()
    val scope = rememberCoroutineScope()
    var task by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var trust by remember { mutableStateOf<AnimePlugin?>(null) }
    val navigator = LocalNavigator.current
    var revision by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        revision++
        onPauseOrDispose {}
    }
    val episodes = (page as? Page.Details)?.episodes
    val seasons = (page as? Page.Details)?.seasons
    val activeSeason = (page as? Page.Details)?.activeSeason
    val saved = remember(page, revision) { page is Page.Details && library.saved(page.title) }
    LaunchedEffect(page, episodes, seasons, activeSeason, saved) {
        if (page is Page.Details && saved && (episodes != null || seasons != null)) {
            if (episodes === page.restored?.episodes && seasons === page.restored?.seasons &&
                activeSeason?.url == page.restored?.activeSeasonUrl
            ) {
                return@LaunchedEffect
            }
            withContext(Dispatchers.IO) {
                library.lists.save(page.title, EpisodeList(episodes, seasons, activeSeason?.url))
            }
        }
    }
    LaunchedEffect(page, episodes, revision) {
        if (page is Page.Details && episodes != null) {
            library.updateCounts(
                page.title,
                episodes.size,
                episodes.count {
                    !history.watched(episodeKey(page.title.key, it))
                },
            )
            if (saved && (page.origin != null || !EpisodeFeed(context).prefs.contains(page.title.key))) {
                EpisodeFeed(context).record(page.title, page.title, episodes)
            }
        }
    }

    fun back() {
        task?.cancel()
        error = null
        if (stack.size <= 2) {
            onClose()
        } else {
            stack.removeAt(stack.lastIndex)
        }
    }
    BackHandler { back() }

    fun <T> load(fetch: suspend () -> T, done: (T) -> Unit) {
        task?.cancel()
        error = null
        task = scope.launch {
            try {
                done(withContext(Dispatchers.IO) { fetch() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: LinkageError) {
                logcat(LogPriority.ERROR, e) { "Extension linkage error on $pkg" }
                val detail = listOfNotNull(e::class.simpleName, e.message?.take(100))
                    .filter { it.isNotBlank() }
                    .joinToString(": ")
                error = if (detail.isNotEmpty()) {
                    "This extension requires a different version of the anime API ($detail)."
                } else {
                    "This extension requires a different version of the anime API."
                }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "WatchBrowser load failed on $pkg" }
                error = e.message?.take(180) ?: "Could not load this source."
            } finally {
                if (task == coroutineContext[Job]) task = null
            }
        }
    }

    fun open(plugin: AnimePlugin, title: AnimeTitle? = null) {
        if (!extensions.trusted(plugin)) {
            trust = plugin
            return
        }
        load({ extensions.sources(plugin) }) { sources ->
            if (title != null) {
                val source =
                    sources.firstOrNull { it.id == title.sourceId } ?: kotlin.error("Source no longer available")
                stack.add(Page.Details(Page.SourceInfo(plugin, source), title))
            } else if (sources.size == 1) {
                stack.add(Page.SourceInfo(plugin, sources.first()))
            } else {
                stack.add(Page.Sources(plugin, sources))
            }
        }
    }

    LaunchedEffect(Unit) {
        if (page is Page.Details) return@LaunchedEffect
        if (initial != null && library.saved(initial)) {
            val cached = withContext(Dispatchers.IO) { library.lists.read(initial) }
            if (cached != null) {
                stack.add(Page.Details(null, initial, cached))
                return@LaunchedEffect
            }
        }
        load({ extensions.installed() }) { plugins ->
            val plugin = plugins.find { it.pkg == pkg } ?: kotlin.error("Reinstall $pkg in Extensions.")
            open(plugin, initial)
        }
    }

    trust?.let { plugin ->
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text("Trust ${plugin.name}?") },
            text = {
                Text(
                    "Extensions run inside Niaromi. Only trust publishers you recognize.\n\n${plugin.pkg}\n\nSHA-256\n${plugin.signer}",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    trust = null
                    extensions.trust(plugin)
                    open(plugin, initial?.takeIf { it.pkg == plugin.pkg })
                }) { Text("Trust and open") }
            },
            dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
        )
    }

    fun origin(target: Page.Details): Page.SourceInfo {
        target.origin?.let { return it }
        val plugin = (AnimeExtensions.snapshot ?: extensions.installed()).firstOrNull { it.pkg == pkg }
            ?: kotlin.error("Reinstall $pkg in Extensions.")
        val source = extensions.sources(plugin).first { it.id == target.title.sourceId }
        return Page.SourceInfo(plugin, source)
    }

    fun details(target: Page.Details, selectedSeason: SAnime? = null) {
        val title = target.title
        val anime = title.anime
        load({
            val source = origin(target).source
            if (anime.fetch_type == FetchType.Seasons) {
                val seasons = target.seasons?.takeIf { selectedSeason != null }
                    ?: source.getAnimeSeasonUpdate(anime, emptyList(), false, true).seasons
                val chosen = selectedSeason
                    ?: target.activeSeason?.let { prev -> seasons.find { it.url == prev.url } }
                    ?: seasons.firstOrNull()
                val episodes = chosen?.let { season ->
                    source.getAnimeEpisodeUpdate(season, emptyList(), false, true).episodes
                }.orEmpty()
                Triple(seasons, chosen, episodes)
            } else {
                val episodes = source.getAnimeEpisodeUpdate(anime, emptyList(), false, true).episodes
                Triple<List<SAnime>?, SAnime?, List<SEpisode>>(null, null, episodes)
            }
        }) { (seasons, chosen, episodes) ->
            if (episodes.isEmpty() && seasons.isNullOrEmpty() &&
                (target.episodes != null || target.seasons != null)
            ) {
                error = "No updates returned. Keeping saved episodes."
            } else {
                target.seasons = seasons
                target.activeSeason = chosen
                target.episodes = episodes
                if (target.origin == null && library.saved(title)) {
                    EpisodeFeed(context).record(title, title, episodes)
                }
            }
        }
    }

    fun streams(target: Page.Details, episode: SEpisode) {
        val id = episodeKey(target.title.key, episode)
        val offlineFile = VideoDownloadStore(context).file(id)
        if (offlineFile != null) {
            play(
                Intent(context.applicationContext, PlayerActivity::class.java)
                    .setData(android.net.Uri.fromFile(offlineFile))
                    .apply {
                        putExtra("title", "${target.label} · ${episode.name}")
                        putExtra("episodeNumber", trackedNumber(episode.episode_number))
                        putExtra("episode", id)
                        putExtra("series", target.title.encode())
                    },
            )
            return
        }
        val requestId = java.util.UUID.randomUUID().toString()
        val seriesEncoded = target.title.encode()
        val appContext = context.applicationContext
        val kbps = networkKbps(context)
        val maxHeight = maxAutoHeight(context)
        val episodeNumber = trackedNumber(episode.episode_number)
        val savedList = library.lists
        val titleKey = target.title.key
        val titleLabel = target.label
        val seasonsList = target.seasons.orEmpty()
        val episodesList = target.episodes.orEmpty()
        val activeSeasonUrl = target.activeSeason?.url
        suspend fun resolveForEpisode(item: SEpisode): StreamSession {
            val origin = origin(target)
            val source = origin.source
            suspend fun resolve(ep: SEpisode): StreamSession {
                val hosts = source.streams(ep, origin.plugin.legacy)
                val videos = source.videos(hosts, quickPlay = true)
                check(videos.isNotEmpty()) { "No streams for this episode" }
                val session = StreamSession(source, videos)
                session.start(kbps, maxHeight)
                return session
            }
            return try {
                resolve(item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (target.origin != null) throw e
                val items = source.getAnimeEpisodeUpdate(target.title.anime, emptyList(), false, true).episodes
                val itemKey = episodeKey(titleKey, item)
                val fresh = items.firstOrNull { episodeKey(titleKey, it) == itemKey }
                    ?: items.singleOrNull { it.name == item.name && it.episode_number == item.episode_number }
                    ?: throw e
                savedList.save(target.title, EpisodeList(episodes = items))
                resolve(fresh)
            }
        }
        val pendingStream = PendingStream(requestId) { resolveForEpisode(episode) }
        StreamSession.pending = pendingStream
        StreamSession.queue = if (episodesList.size > 1 || seasonsList.size > 1) {
            EpisodeQueue(
                seriesTitle = titleLabel,
                seriesEncoded = seriesEncoded,
                episodes = episodesList,
                currentEpisodeKey = id,
                keyFor = { ep -> episodeKey(titleKey, ep) },
                seasons = seasonsList,
                activeSeasonUrl = activeSeasonUrl,
                resolveEpisode = ::resolveForEpisode,
                loadSeasonEpisodes = { season ->
                    origin(target).source.getAnimeEpisodeUpdate(season, emptyList(), false, true).episodes
                },
            )
        } else {
            null
        }
        play(
            Intent(appContext, PlayerActivity::class.java).apply {
                putExtra("title", "$titleLabel · ${episode.name}")
                putExtra("pendingStream", requestId)
                putExtra("episodeNumber", episodeNumber)
                putExtra("episode", id)
                putExtra("series", seriesEncoded)
            },
        )
    }

    if (page == Page.Opening && initial != null && (library.contains(initial) || library.contains(initial, true))) {
        VideoDetails(
            initial, null, library, history, null, null, siblings, onSelect, revision, false, error,
            { revision++ }, { }, onSearch, ::back, { }, { },
        )
        return
    }

    if (page is Page.Details) {
        LaunchedEffect(page.episodes) {
            val episodes = page.episodes ?: return@LaunchedEffect
            val recent = pending
            if (recent == null && !startNext) return@LaunchedEffect
            startNext = false
            pending = null
            val ep = if (recent != null) {
                episodes.firstOrNull { episodeKey(page.title.key, it) == recent.episode }
            } else {
                episodes.firstOrNull { history.position(episodeKey(page.title.key, it)) > 0 }
                    ?: episodes.asReversed().firstOrNull { !history.watched(episodeKey(page.title.key, it)) }
                    ?: episodes.lastOrNull()
            }
            if (ep == null) error = "Episode unavailable" else streams(page, ep)
        }
    }

    LaunchedEffect(page) {
        if (page is Page.Details && page.episodes == null && page.seasons == null) details(page)
    }

    if (page is Page.Details) {
        val relatedSeasons = remember(siblings, page.title.key) {
            val targetKey = libraryGroupKey(page.title)
            val matches = siblings.filter { libraryGroupKey(it) == targetKey }
            if (matches.any { it.key == page.title.key }) matches else matches + page.title
        }.sortedWith(
            compareBy<AnimeTitle> { it.anime.season_number.takeIf { n -> n > 0 } ?: Double.MAX_VALUE }
                .thenBy { it.anime.title.length }
                .thenBy { it.anime.title },
        )
        key(page) {
            VideoDetails(
                page.title, page.origin?.source, library, history, page.episodes, page.seasons,
                siblings, onSelect,
                revision, task != null, error,
                { revision++ }, { details(page, page.activeSeason) }, onSearch, ::back,
                { ep -> streams(page, ep) },
                { season -> details(page, season) },
                activeSeason = page.activeSeason,
                relatedSeasons = relatedSeasons,
                download = { ep ->
                    val id = episodeKey(page.title.key, ep)
                    val seriesEncoded = page.title.encode()
                    val titleText = "${page.label} · ${ep.name}"
                    val kbps = networkKbps(context)
                    val maxHeight = maxAutoHeight(context)
                    android.widget.Toast.makeText(context, "Preparing download…", android.widget.Toast.LENGTH_SHORT)
                        .show()
                    scope.launch {
                        try {
                            val activeVideo = withContext(Dispatchers.IO) {
                                val origin = origin(page)
                                val source = origin.source
                                val hosts = source.streams(ep, origin.plugin.legacy)
                                val videos = source.videos(hosts, quickPlay = true)
                                check(videos.isNotEmpty()) { "No streams for this episode" }
                                val session = StreamSession(source, videos)
                                session.start(kbps, maxHeight)
                                session.activeVideo
                            }
                            VideoDownloadWorker.enqueue(
                                context.applicationContext,
                                id,
                                titleText,
                                activeVideo,
                                seriesEncoded,
                            )
                            android.widget.Toast.makeText(
                                context,
                                "Downloading ${ep.name}…",
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            android.widget.Toast.makeText(
                                context,
                                e.message?.take(120) ?: "Could not start download",
                                android.widget.Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                },
            )
        }
        return
    }
    if (page is Page.Configure) {
        SourcePreferencesScreen(page.source.id, page.source, ::back)
        return
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 20.dp)
            .padding(bottom = if (isTabletUi()) 0.dp else 72.dp),
    ) {
        TextButton(onClick = ::back) { Text("‹  Back") }
        Text(page.label, style = MaterialTheme.typography.headlineSmall, maxLines = 2)
        if (task != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        key(page) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (page) {
                    Page.Opening -> Unit
                    is Page.Configure -> Unit
                    is Page.Sources -> items(page.list) { source ->
                        WatchRow(source.name, source.lang) { stack.add(Page.SourceInfo(page.plugin, source)) }
                    }
                    is Page.SourceInfo -> {
                        if (page.source is AnimeHttpSource) {
                            item {
                                TextButton(onClick = {
                                    navigator.push(WebViewRoute(page.source.getHomeUrl(), page.source.name))
                                }) { Text("Open in WebView") }
                            }
                        }
                        if (page.source is ConfigurableAnimeSource) {
                            item {
                                FilledTonalButton(onClick = {
                                    error = null
                                    task?.cancel()
                                    stack.add(Page.Configure(page.source))
                                }) { Text("Source settings") }
                            }
                        }
                        item { Text("Find titles and search this source in Explore.") }
                    }
                    is Page.Details -> Unit
                }
            }
        }
    }
}

@Composable
internal fun WatchRow(name: String, detail: String, cover: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!cover.isNullOrBlank()) {
            AsyncImage(cover, null, Modifier.size(56.dp, 76.dp), contentScale = ContentScale.Crop)
        }
        Column {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}
