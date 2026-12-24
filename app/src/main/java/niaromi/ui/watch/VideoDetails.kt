package niaromi.ui.watch

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import niaromi.app.di.appGraph
import niaromi.core.navigation.LocalNavigator
import niaromi.core.navigation.WebViewRoute
import niaromi.data.download.model.Download
import niaromi.domain.chapter.model.Chapter
import niaromi.domain.track.model.AutoTrackState
import niaromi.icons.materialsymbols.MaterialSymbols
import niaromi.icons.materialsymbols.rounded.Bookmark
import niaromi.icons.materialsymbols.rounded.Download
import niaromi.icons.materialsymbols.rounded.Error
import niaromi.icons.materialsymbols.rounded.Favorite
import niaromi.icons.materialsymbols.rounded.Public
import niaromi.icons.materialsymbols.rounded.Sync
import niaromi.icons.materialsymbols.roundedfilled.Bookmark
import niaromi.icons.materialsymbols.roundedfilled.CheckCircle
import niaromi.icons.materialsymbols.roundedfilled.Favorite
import niaromi.presentation.core.components.material.PullRefresh
import niaromi.presentation.manga.DetailTopBar
import niaromi.presentation.manga.EditorialDetailCount
import niaromi.presentation.manga.EditorialDetailHero
import niaromi.presentation.manga.MangaEditorialChapterRow
import niaromi.presentation.manga.components.ChapterDownloadAction
import niaromi.presentation.manga.components.ChapterDownloadIndicator
import niaromi.presentation.manga.components.ExpandableMangaDescription
import niaromi.presentation.manga.components.MangaActionButton
import niaromi.presentation.manga.components.MangaCover
import niaromi.util.system.copyToClipboard
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.time.Instant

@Composable
internal fun VideoDetails(
    title: AnimeTitle,
    source: AnimeSource?,
    library: AnimeLibrary,
    history: WatchHistory,
    episodes: List<SEpisode>?,
    seasons: List<SAnime>?,
    siblings: List<AnimeTitle>,
    onSelect: (AnimeTitle) -> Unit,
    revision: Int,
    loading: Boolean,
    error: String?,
    onChanged: () -> Unit,
    onRefresh: () -> Unit,
    onSearch: (String) -> Unit,
    back: () -> Unit,
    play: (SEpisode) -> Unit,
    season: (SAnime) -> Unit,
    activeSeason: SAnime? = null,
    relatedSeasons: List<AnimeTitle> = emptyList(),
    download: (SEpisode) -> Unit = {},
) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val downloads = remember(context) { VideoDownloadStore(context) }
    val activeJobs by remember(context) { VideoDownloadStore.observeQueue(context) }.collectAsState(emptyList())
    val activeJobByKey = remember(activeJobs) { activeJobs.associateBy { it.episodeKey } }
    var saved by remember { mutableStateOf(library.contains(title)) }
    var later by remember { mutableStateOf(library.contains(title, true)) }
    var notes by remember { mutableStateOf(library.notes(title)) }
    var draft by remember { mutableStateOf<String?>(null) }
    var collections by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(title.anime) }
    var link by remember { mutableStateOf<String?>(null) }
    var refresh by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(title.key, refresh, source) {
        if (source == null) return@LaunchedEffect
        val anime = title.anime
        if (source is AnimeHttpSource) {
            val home = source.getHomeUrl().toHttpUrlOrNull()
            link = home?.resolve(anime.url)?.takeIf {
                it.isHttps && it.host == home.host && it.query == null && it.username.isEmpty() &&
                    it.password.isEmpty()
            }?.toString()
        }
        val alreadyInitialized = refresh == 0 && (
            anime.initialized || (library.saved(title) && !details.thumbnail_url.isNullOrBlank())
            )
        if (alreadyInitialized) return@LaunchedEffect
        try {
            details = withContext(Dispatchers.IO) {
                if (anime.fetch_type == FetchType.Seasons) {
                    source.getAnimeSeasonUpdate(anime.copy(), emptyList(), true, false).anime
                } else {
                    source.getAnimeEpisodeUpdate(anime.copy(), emptyList(), true, false).anime
                }
            }
            library.metadata(title, details)
        } catch (_: Exception) {
            coroutineContext.ensureActive()
        } catch (_: LinkageError) {
            details = anime
        }
    }
    val poster = details.thumbnail_url ?: title.anime.thumbnail_url
    val name = title.anime.title
    var menu by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var tracking by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("All") }
    var reverse by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf<SEpisode?>(null) }
    var confirm by remember { mutableStateOf<SEpisode?>(null) }
    val list = rememberLazyListState()
    val group = remember(title) {
        if (siblings.any { it.key == title.key }) siblings else listOf(title)
    }
    val pager = rememberPagerState(initialPage = group.indexOfFirst { it.key == title.key }) { group.size }
    LaunchedEffect(pager.settledPage) {
        val item = group[pager.settledPage]
        if (item.key != title.key) onSelect(item)
    }
    val scope = rememberCoroutineScope()
    fun id(ep: SEpisode) = episodeKey(title.key, ep)
    val all = episodes.orEmpty()
    val watched = remember(episodes, revision) { all.filter { history.watched(id(it)) }.toSet() }
    val marked = remember(episodes, revision) { all.filter { history.bookmarked(id(it)) }.toSet() }
    val shown = remember(episodes, filter, reverse, revision) {
        all.filter {
            when (filter) {
                "Bookmarks" -> it in marked
                "Unwatched" -> it !in watched
                else -> true
            }
        }.let { if (reverse) it.reversed() else it }
    }
    val last = remember(revision, episodes) {
        val recent = history.lastVideo()?.episode
        all.find { id(it) == recent } ?: all.firstOrNull { history.position(id(it)) > 0 }
    }
    val scrolled by remember { androidx.compose.runtime.derivedStateOf { list.firstVisibleItemIndex > 0 } }
    fun scroll() {
        scope.launch { list.animateScrollToItem(1) }
    }
    fun favorite() {
        val adding = !saved
        library.toggle(title)
        saved = !saved
        library.metadata(title, details)
        onChanged()
        if (adding) {
            val rootName = baseTitle(name)
            val targetKey = seasonKey(title)
            scope.launch {
                val added = withContext(Dispatchers.IO) {
                    val discovered = mutableListOf<SAnime>()
                    siblings.filter { seasonKey(it) == targetKey && it.key != title.key }
                        .mapTo(discovered) { it.anime }
                    if (source != null) {
                        if (source.supportsRelatedAnime) {
                            runCatching { source.getRelatedAnimeList(title.anime) }
                                .getOrNull()
                                ?.flatMap { it.animes }
                                ?.filter { baseTitle(it.title).equals(rootName, true) && it.url != title.anime.url }
                                ?.let(discovered::addAll)
                        }
                        runCatching { source.getSearchAnime(1, rootName, AnimeFilterList()).animes }
                            .getOrNull()
                            ?.filter { baseTitle(it.title).equals(rootName, true) && it.url != title.anime.url }
                            ?.let(discovered::addAll)
                    }
                    discovered.distinctBy { it.url }.mapNotNull { candidate ->
                        val item = AnimeTitle(title.pkg, title.sourceId, candidate)
                        if (!library.contains(item)) {
                            library.toggle(item)
                            library.metadata(item, candidate)
                            item
                        } else {
                            null
                        }
                    }
                }
                if (added.isNotEmpty()) {
                    android.widget.Toast.makeText(
                        context,
                        "Added ${added.size} related season${if (added.size == 1) "" else "s"}",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                    onChanged()
                }
            }
        }
    }
    fun laterList() {
        library.toggle(title, true)
        later = !later
        library.metadata(title, details)
        onChanged()
    }
    fun reload() {
        refresh++
        onRefresh()
    }
    val watchLabel = if (later) "On watchlist" else "Watchlist"
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .navigationBarsPadding(),
    ) {
        DetailTopBar(
            categoryHeading = if (scrolled) {
                name
            } else {
                library.collections(title).firstOrNull()
                    ?: details.getGenres()?.firstOrNull() ?: name
            },
            categoryCollapseProgress = { 0f },
            onBack = back,
            onMenuClick = { menu = true },
            onTitleClick = ::scroll,
            onSlotMeasured = { _, _, _ -> },
            menu = {
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    @Composable
                    fun choice(label: String, select: () -> Unit) {
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            menu = false
                            select()
                        })
                    }
                    choice("Info") { info = true }
                    choice(if (saved) "Remove from library" else "Add to library", ::favorite)
                    choice(if (later) "Remove from watchlist" else "Add to watchlist", ::laterList)
                    choice("Tracking") { tracking = true }
                    choice("View all episodes") {
                        filter = "All"
                        scroll()
                    }
                    choice("Unwatched") {
                        filter = "Unwatched"
                        scroll()
                    }
                    choice("Bookmarks") {
                        filter = "Bookmarks"
                        scroll()
                    }
                    choice("Reverse order") {
                        reverse = !reverse
                        scroll()
                    }
                    choice("Refresh", ::reload)
                    if (saved) {
                        choice("Change collection") {
                            collections = library.collections(title).joinToString(", ")
                        }
                    }
                    choice("Notes") { draft = notes }
                    choice("Share") {
                        val share = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, listOfNotNull(name, link).joinToString("\n"))
                        context.startActivity(Intent.createChooser(share, name))
                    }
                    if (source is AnimeHttpSource) {
                        choice("Open in WebView") {
                            navigator.push(WebViewRoute(link ?: source.getHomeUrl(), name))
                        }
                    }
                }
            },
        )
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 24.dp))
        }
        PullRefresh(enabled = true, refreshing = loading && all.isNotEmpty(), onRefresh = ::reload) {
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 28.dp),
            ) {
                item {
                    val studio = details.author?.ifBlank { null } ?: details.artist?.ifBlank { null }
                    val sourceLabel = if (!saved && !later) {
                        source?.name?.ifBlank { null } ?: extensionLabel(title.pkg)
                    } else {
                        null
                    }
                    val subtitle = listOfNotNull(studio, sourceLabel).distinct().joinToString(" · ")
                    EditorialDetailHero(
                        title = name, author = subtitle,
                        favorite = saved, hasReadAny = watched.isNotEmpty() || last != null,
                        onReadButtonClick = {
                            val continuation = last?.takeIf { history.position(id(it)) > 0 }
                            val remaining = all.asReversed().firstOrNull { it !in watched }
                            val next = continuation ?: remaining ?: all.lastOrNull()
                            if (next != null) play(next) else scroll()
                        },
                        onAddToLibraryClicked = ::favorite, onSecondary = ::laterList,
                        scrollToChapters = ::scroll, cover = {
                            if (group[it].key ==
                                title.key
                            ) {
                                poster
                            } else {
                                group[it].anime.thumbnail_url
                            }
                        }, pagerState = pager,
                        pageKey = { group[it].key }, allowScroll = group.size > 1,
                        action = if (seasons != null &&
                            episodes == null
                        ) {
                            "Seasons"
                        } else {
                            "Watch Now"
                        },
                        secondary = watchLabel,
                        secondaryIcon = if (later) {
                            MaterialSymbols.RoundedFilled.Bookmark
                        } else {
                            MaterialSymbols.Rounded.Bookmark
                        },
                        onPreview = { preview = true },
                    )
                }
                val seasonList = seasons.orEmpty()
                if (seasonList.isNotEmpty() || relatedSeasons.size > 1) {
                    item {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (seasonList.isNotEmpty()) {
                                items(seasonList.size) { index ->
                                    val entry = seasonList[index]
                                    val selected =
                                        activeSeason?.url == entry.url || (activeSeason == null && index == 0)
                                    FilterChip(
                                        selected = selected,
                                        onClick = { if (!selected) season(entry) },
                                        label = { Text(seasonLabel(entry.title, index)) },
                                    )
                                }
                            } else {
                                val multiSource = relatedSeasons.map { it.pkg }.distinct().size > 1
                                items(relatedSeasons.size) { index ->
                                    val entry = relatedSeasons[index]
                                    val selected = entry.key == title.key
                                    val base = seasonLabel(entry.anime.title, index)
                                    val chipText = if (multiSource) "$base · ${extensionLabel(entry.pkg)}" else base
                                    FilterChip(
                                        selected = selected,
                                        onClick = { if (!selected) onSelect(entry) },
                                        label = { Text(chipText) },
                                    )
                                }
                            }
                        }
                    }
                }
                item {
                    if (episodes == null && seasons == null) {
                        library.counts(title)?.let { (total, left) ->
                            val seen = (total - left).coerceAtLeast(0)
                            EditorialDetailCount("Episodes ($total)", seen, "$seen / $total watched")
                        }
                    } else {
                        val label = (if (filter == "All") "Episodes" else filter) + " (${shown.size})"
                        EditorialDetailCount(label, watched.size.toLong(), "${watched.size} / ${all.size} watched")
                    }
                }
                items(shown) { ep ->
                    val epKey = id(ep)
                    val seconds = remember(ep, revision) { history.position(epKey) / 1000 }
                    val offline = remember(ep, revision, activeJobs) { downloads.isDownloaded(epKey) }
                    val job = activeJobByKey[epKey]
                    val isActiveDownload = job?.status == VideoDownloadStatus.Queued ||
                        job?.status == VideoDownloadStatus.Downloading ||
                        job?.status == VideoDownloadStatus.Saving
                    val statusText = when {
                        offline -> "Offline"
                        job?.status == VideoDownloadStatus.Queued -> "Queued"
                        job?.status == VideoDownloadStatus.Saving ->
                            if (job.progress >= 0) "Saving ${job.progress}%" else "Saving…"
                        job?.status == VideoDownloadStatus.Downloading -> {
                            val details = listOfNotNull(
                                if (job.progress >= 0) "${job.progress}%" else null,
                                job.speed,
                            ).joinToString(" · ")
                            if (details.isNotEmpty()) "Downloading $details" else "Downloading…"
                        }
                        job?.status == VideoDownloadStatus.Failed ->
                            job.error?.takeIf { it.isNotBlank() }?.let { "Failed: $it" } ?: "Download failed"
                        else -> null
                    }
                    val rowTitle = if (seconds > 0) "${playerTime(seconds)} · ${ep.name}" else ep.name
                    var showCancelMenu by remember(epKey) { mutableStateOf(false) }
                    MangaEditorialChapterRow(
                        Chapter.create().copy(
                            name = rowTitle,
                            read = ep in watched,
                            bookmark = ep in marked,
                            dateUpload = ep.date_upload.takeIf { it > 0 }?.let { Instant.fromEpochMilliseconds(it) },
                        ),
                        onClick = { play(ep) },
                        onLongClick = { action = ep },
                        trailingContent = {
                            when {
                                isActiveDownload -> {
                                    Box(
                                        modifier = Modifier
                                            .size(width = 44.dp, height = 36.dp)
                                            .clickable { showCancelMenu = true },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        val barModifier = Modifier
                                            .width(36.dp)
                                            .height(4.dp)
                                        if (job.status == VideoDownloadStatus.Queued || job.progress <= 0) {
                                            LinearProgressIndicator(modifier = barModifier)
                                        } else {
                                            LinearProgressIndicator(
                                                progress = { (job.progress / 100f).coerceIn(0f, 1f) },
                                                modifier = barModifier,
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = showCancelMenu,
                                            onDismissRequest = { showCancelMenu = false },
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("Cancel download") },
                                                onClick = {
                                                    showCancelMenu = false
                                                    VideoDownloadWorker.cancel(context, epKey)
                                                    onChanged()
                                                },
                                            )
                                        }
                                    }
                                }
                                offline -> {
                                    IconButton(
                                        onClick = {
                                            downloads.remove(epKey)
                                            onChanged()
                                        },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = MaterialSymbols.RoundedFilled.CheckCircle,
                                            contentDescription = "Downloaded - tap to delete",
                                            tint = Color(0xFF2E7D32),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                job?.status == VideoDownloadStatus.Failed -> {
                                    IconButton(
                                        onClick = { download(ep) },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = MaterialSymbols.Rounded.Error,
                                            contentDescription = "Download failed - tap to retry",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                else -> {
                                    IconButton(
                                        onClick = { download(ep) },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = MaterialSymbols.Rounded.Download,
                                            contentDescription = "Download episode",
                                            tint = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        },
                        bottomContent = if (statusText != null) {
                            {
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (job?.status == VideoDownloadStatus.Failed) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 2,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
                if (shown.isEmpty() && seasons.isNullOrEmpty() && !loading && (episodes != null || seasons != null)) {
                    item {
                        Text("No episodes available", Modifier.padding(24.dp))
                    }
                }
            }
        }
    }
    action?.let { episode ->
        val key = id(episode)
        AlertDialog(onDismissRequest = { action = null }, title = { Text(episode.name) }, text = {
            Column {
                TextButton(onClick = {
                    action = null
                    play(episode)
                }) { Text("Play") }
                val offline = downloads.isDownloaded(key)
                val job = activeJobByKey[key]
                val isDownloading = job?.status == VideoDownloadStatus.Queued ||
                    job?.status == VideoDownloadStatus.Downloading ||
                    job?.status == VideoDownloadStatus.Saving
                TextButton(onClick = {
                    action = null
                    when {
                        offline -> {
                            downloads.remove(key)
                            onChanged()
                        }
                        isDownloading -> {
                            VideoDownloadWorker.cancel(context, key)
                            onChanged()
                        }
                        else -> download(episode)
                    }
                }) {
                    Text(
                        when {
                            offline -> "Delete download"
                            isDownloading -> "Cancel download"
                            else -> "Download offline"
                        },
                    )
                }
                TextButton(onClick = {
                    val mark = episode !in watched
                    val number = trackedNumber(episode.episode_number)
                    history.setWatched(key, mark)
                    if (mark) {
                        when (context.appGraph.trackPreferences.autoUpdateTrackOnMarkRead.get()) {
                            AutoTrackState.ALWAYS -> AnimeProgressWorker.enqueue(context, title.key, number)
                            AutoTrackState.ASK -> if (context.animeTrackers().any {
                                    val service = AnimeTracking(context, it)
                                    service.linked(service.key(title.key)) > 0
                                }
                            ) {
                                confirm = episode
                            }
                            AutoTrackState.NEVER -> Unit
                        }
                    }
                    action = null
                    onChanged()
                }) { Text(if (episode in watched) "Mark unwatched" else "Mark watched") }
                TextButton(onClick = {
                    history.bookmark(key, episode !in marked)
                    action = null
                    onChanged()
                }) {
                    Text(if (episode in marked) "Remove bookmark" else "Bookmark")
                }
            }
        }, confirmButton = { TextButton(onClick = { action = null }) { Text("Close") } })
    }
    confirm?.let { ep ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Update trackers?") },
            confirmButton = {
                TextButton(onClick = {
                    AnimeProgressWorker.enqueue(context, title.key, trackedNumber(ep.episode_number))
                    confirm = null
                }) { Text("Update") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
    if (tracking) {
        val progress = watched.maxOfOrNull { trackedNumber(it.episode_number) } ?: 0
        TrackerDialog(title, progress) { tracking = false }
    }
    if (info) {
        val extName = source?.name?.ifBlank { null } ?: extensionLabel(title.pkg)
        AlertDialog(onDismissRequest = { info = false }, title = { Text(name) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Extension: $extName",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                ExpandableMangaDescription(
                    true,
                    details.description,
                    { details.getGenres() },
                    notes,
                    onSearch,
                    { context.copyToClipboard(it, it) },
                    { draft = notes },
                )
                TextButton(onClick = { context.copyToClipboard(name, name) }) { Text("Copy title") }
            }
        }, confirmButton = { TextButton(onClick = { info = false }) { Text("Close") } })
    }
    collections?.let { value ->
        AlertDialog(
            onDismissRequest = { collections = null },
            title = { Text("Library collections") },
            text = { OutlinedTextField(value, { collections = it }, label = { Text("Names separated by commas") }) },
            confirmButton = {
                TextButton(onClick = {
                    library.saveCollections(title, value)
                    collections = null
                    onChanged()
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { collections = null }) { Text("Cancel") } },
        )
    }
    if (preview) {
        Dialog(onDismissRequest = { preview = false }) {
            AsyncImage(poster, name, Modifier.fillMaxWidth().clickable { preview = false })
        }
    }
    draft?.let { value ->
        AlertDialog(
            onDismissRequest = { draft = null },
            title = { Text("Notes") },
            text = { OutlinedTextField(value, { draft = it }, minLines = 3) },
            confirmButton = {
                TextButton(onClick = {
                    library.saveNotes(title, value)
                    notes = value
                    draft = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { draft = null }) { Text("Cancel") } },
        )
    }
}
