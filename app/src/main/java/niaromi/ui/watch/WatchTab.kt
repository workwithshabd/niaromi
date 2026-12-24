package niaromi.ui.watch

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.result.ResultEffect
import androidx.work.WorkInfo
import niaromi.app.di.appGraph
import niaromi.presentation.core.components.material.PullRefresh
import niaromi.presentation.core.components.material.Scaffold
import niaromi.presentation.core.components.material.rememberSpringRefreshState
import niaromi.presentation.core.util.collectAsState
import niaromi.presentation.library.components.ChapterCounts
import niaromi.presentation.library.components.EditorialSearchBar
import niaromi.presentation.library.components.EditorialSearchRow
import niaromi.presentation.library.components.EditorialTitleCard
import niaromi.presentation.library.components.HomeShelf
import niaromi.presentation.library.components.HomeShelves
import niaromi.presentation.library.components.LatestUpdatesSummary
import niaromi.presentation.library.components.SearchHeaderHeight
import niaromi.presentation.library.components.TitlePlayButton
import niaromi.presentation.manga.components.MangaCover
import niaromi.presentation.more.onboarding.GETTING_STARTED_URL
import niaromi.ui.home.TopLevelRoute
import niaromi.util.system.workManager

@Composable
fun WatchTab(onExplore: (String?) -> Unit) {
    val context = LocalContext.current
    val library = remember { AnimeLibrary(context) }
    val history = remember { WatchHistory(context) }
    var recent by remember { mutableStateOf(history.lastVideo()) }
    var revision by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<AnimeTitle?>(null) }
    var resume by remember { mutableStateOf<WatchedVideo?>(null) }
    val player = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        recent = history.lastVideo()
        resume = null
    }
    var autoPlay by remember { mutableStateOf(false) }
    var showUpdates by rememberSaveable { mutableStateOf(false) }
    var homeReset by rememberSaveable { mutableIntStateOf(0) }
    val saved = remember(revision) { library.all() }
    val later = remember(revision) { library.all(true) }
    val titles = remember(saved, later) { (saved + later).distinctBy { it.key }.sortedBy { it.anime.title } }
    androidx.compose.runtime.LaunchedEffect(titles) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            titles.take(64).forEach { library.lists.read(it) }
        }
    }
    val releases = rememberReleases(titles)
    val groups = remember(releases) {
        groupEpisodes(releases)
            .groupBy { libraryGroupKey(it.first().series) }
            .values
            .map { merged ->
                merged.flatten().sortedByDescending { it.date }
            }
            .sortedByDescending { it.firstOrNull()?.date ?: 0L }
    }
    val uriHandler = LocalUriHandler.current
    val showCount by context.appGraph.libraryPreferences.newShowUpdatesCount.collectAsState()
    fun open(title: AnimeTitle, play: Boolean = false, release: EpisodeRelease? = null) {
        resume = if (release != null) {
            WatchedVideo("watch:episode".toUri(), release.name, 0, release.episode)
        } else {
            recent?.takeIf { play && it.series?.let(::decodeTitle)?.key == title.key && it.position > 0 }
        }
        autoPlay = play
        selected = title
    }

    @Composable
    fun BoxScope.Actions(title: AnimeTitle, updates: Int? = null) {
        val counts = remember(title.key, revision, releases, titles) {
            val key = libraryGroupKey(title)
            val group = titles.filter { libraryGroupKey(it) == key }
            val parts = group.mapNotNull { library.counts(it) }
            if (parts.isEmpty()) null else parts.sumOf { it.first } to parts.sumOf { it.second }
        }
        ChapterCounts(counts?.first, counts?.second, updates?.takeIf { showCount }, episodes = true)
        TitlePlayButton(title.anime.title, Modifier.align(Alignment.BottomEnd)) { open(title, true) }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var scheduleMenu by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var reverse by rememberSaveable { mutableStateOf(false) }
    var link by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistDialog by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) player.launch(videoIntent(context, uri))
    }
    LaunchedEffect(revision) { recent = history.lastVideo() }
    val jobs by remember { context.workManager.getWorkInfosForUniqueWorkFlow(EpisodeUpdateWorker.WORK) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val updating = jobs.any { it.state == WorkInfo.State.RUNNING }
    ResultEffect<Unit>(resultKey = TopLevelRoute.Watch.reselectEventKey) {
        selected = null
        resume = null
        query = ""
        showUpdates = false
        homeReset++
    }
    val pages = remember(query, reverse, titles, saved, later, revision) {
        val matches = titles.filter { it.anime.title.contains(query.trim(), true) }.let {
            if (reverse) it.reversed() else it
        }
        val grouped = groupLibrarySeries(matches).map { it.first() }
        buildList {
            add(HomeShelf(0L, if (query.isBlank()) "All titles" else "Results", grouped))
            val savedKeys = saved.map { libraryGroupKey(it) }.toSet()
            val laterKeys = later.map { libraryGroupKey(it) }.toSet()
            add(HomeShelf(1L, "Watchlist", grouped.filter { libraryGroupKey(it) in laterKeys }))
            add(HomeShelf(2L, "Library", grouped.filter { libraryGroupKey(it) in savedKeys }))
            val groups = library.playlists(titles)
            groups.forEachIndexed { index, name ->
                val playlistKeys = titles.filter { name in library.collections(it) }
                    .map { libraryGroupKey(it) }
                    .toSet()
                add(
                    HomeShelf(
                        index + 3L,
                        name,
                        grouped.filter { libraryGroupKey(it) in playlistKeys },
                    ),
                )
            }
            grouped.groupBy { it.pkg }.entries.sortedBy { it.key }.forEachIndexed { index, entry ->
                val name = entry.key.substringAfterLast('.').replaceFirstChar { it.titlecase() }
                add(HomeShelf(index + 3L + groups.size, name, entry.value))
            }
        }
    }
    BackHandler(query.isNotBlank()) { query = "" }
    val refresh = rememberSpringRefreshState()
    Scaffold(containerColor = MaterialTheme.colorScheme.primaryContainer) { padding ->
        PullRefresh(refreshing = updating, enabled = query.isBlank(), state = refresh, onRefresh = {
            revision++
            EpisodeUpdateWorker.enqueue(context)
        }) {
            Box(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
                if (query.isBlank()) {
                    key(homeReset) {
                        HomeShelves(
                            pages = pages,
                            refreshState = refresh,
                            itemKey = { it.key },
                            collectionLabel = "Lists and sources",
                            countLabel = "Collection",
                            summary = {
                                LatestUpdatesSummary(
                                    updates = groups,
                                    itemKey = { it.first().series.key },
                                    title = { it.first().series.anime.title },
                                    cover = { it.first().series.anime.thumbnail_url },
                                    open = { open(it.first().series) },
                                    onOpen = { showUpdates = true },
                                ) { group -> Actions(group.first().series, group.size) }
                            },
                            empty = {
                                Column(Modifier.padding(vertical = 8.dp)) {
                                    Text("No titles here", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Row {
                                        TextButton(onClick = { onExplore(null) }) { Text("Search extensions") }
                                        TextButton(onClick = { uriHandler.openUri(GETTING_STARTED_URL) }) {
                                            Text("Getting started")
                                        }
                                    }
                                }
                            },
                            card = { title, _, modifier ->
                                EditorialTitleCard(title.anime.title, title.anime.thumbnail_url, {
                                    open(title)
                                }, modifier) {
                                    Actions(title)
                                }
                            },
                        )
                    }
                } else {
                    val matches = pages.first().items
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
                        contentPadding = PaddingValues(top = SearchHeaderHeight, bottom = 96.dp),
                    ) {
                        item {
                            Text(
                                "IN YOUR LIBRARY (${matches.size})",
                                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        items(matches, key = { it.key }) { title ->
                            val key = libraryGroupKey(title)
                            val group = titles.filter { libraryGroupKey(it) == key }
                            val parts = group.mapNotNull { library.counts(it) }
                            val detail = if (parts.isEmpty()) {
                                ""
                            } else {
                                "${parts.sumOf { it.first }} episodes · ${parts.sumOf { it.second }} unwatched"
                            }
                            EditorialSearchRow(
                                title.anime.title,
                                title.anime.thumbnail_url,
                                detail,
                                title.anime.genre,
                                title.pkg.substringAfterLast('.'),
                                { open(title) },
                            ) {
                                TitlePlayButton(title.anime.title) { open(title, true) }
                            }
                        }
                        item {
                            TextButton(onClick = {
                                onExplore(query)
                            }, modifier = Modifier.padding(horizontal = 12.dp)) {
                                Text("Search extensions")
                            }
                        }
                    }
                }
                EditorialSearchBar(
                    query = query,
                    onQueryChange = { query = it },
                    onFilterClick = { menu = true },
                    placeholder = "",
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    filterMenu = {
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(if (reverse) "Sort A–Z" else "Sort Z–A") }, onClick = {
                                menu = false
                                reverse = !reverse
                            })
                            DropdownMenuItem(text = { Text("Custom playlist") }, onClick = {
                                menu = false
                                playlistDialog = true
                            })
                            DropdownMenuItem(text = { Text("Episode updates") }, onClick = {
                                menu = false
                                scheduleMenu = true
                            })
                            DropdownMenuItem(text = { Text("Open video file") }, onClick = {
                                menu = false
                                picker.launch(arrayOf("video/*"))
                            })
                            DropdownMenuItem(text = { Text("Play link") }, onClick = {
                                menu = false
                                link = ""
                            })
                            recent?.let { video ->
                                val historyTitle = video.series?.let(::decodeTitle)
                                val inLibrary = historyTitle != null && titles.any { it.key == historyTitle.key }
                                val subtitle = when {
                                    historyTitle != null && !inLibrary ->
                                        "${historyTitle.anime.title} · ${extensionLabel(historyTitle.pkg)}"
                                    historyTitle != null -> historyTitle.anime.title
                                    video.title.isNotBlank() -> video.title
                                    else -> null
                                }
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text("Continue watching")
                                            subtitle?.let {
                                                Text(
                                                    it,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    },
                                    onClick = {
                                        menu = false
                                        if (historyTitle == null) {
                                            player.launch(videoIntent(context, video.uri))
                                        } else {
                                            open(historyTitle, true)
                                        }
                                    },
                                )
                                DropdownMenuItem(text = { Text("Remove from history") }, onClick = {
                                    menu = false
                                    history.clear()
                                    recent = null
                                })
                            }
                        }
                    },
                )
            }
        }
    }
    if (showUpdates && selected == null) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            EpisodeUpdatesScreen(
                releases,
                updating,
                { showUpdates = false },
                { open(it) },
                { open(it.series, true, it) },
            ) { group -> Actions(group.first().series, group.size) }
        }
    }
    // Render WatchBrowser above HomeShelves so closing a title does not unmount shelves or rebind covers.
    selected?.let { title ->
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            key(title.key) {
                WatchBrowser(
                    title,
                    library,
                    resume,
                    onClose = {
                        selected = null
                        resume = null
                        revision++
                    },
                    siblings = if (showUpdates) groups.map { it.first().series } else titles,
                    onSelect = { open(it) },
                    autoPlay = autoPlay,
                    onSearch = {
                        selected = null
                        onExplore(it)
                    },
                ) { player.launch(it) }
            }
        }
    }
    if (playlistDialog) {
        var name by remember { mutableStateOf("") }
        val existing = remember(revision, titles) { library.playlists(titles) }
        var picked by remember { mutableStateOf(emptySet<String>()) }
        AlertDialog(
            onDismissRequest = { playlistDialog = false },
            title = { Text("Custom playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { next ->
                            name = next
                            picked = titles.filter { next.trim() in library.collections(it) }
                                .map { it.key }
                                .toSet()
                        },
                        label = { Text("Playlist name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (existing.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(existing, key = { it }) { item ->
                                TextButton(onClick = {
                                    name = item
                                    picked = titles.filter { item in library.collections(it) }
                                        .map { it.key }
                                        .toSet()
                                }) {
                                    Text(item)
                                }
                            }
                        }
                    }
                    if (titles.isNotEmpty()) {
                        LazyColumn(modifier = Modifier.height(220.dp)) {
                            items(titles, key = { it.key }) { title ->
                                val checked = title.key in picked
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            picked = if (checked) picked - title.key else picked + title.key
                                        }
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    androidx.compose.material3.Checkbox(
                                        checked = checked,
                                        onCheckedChange = {
                                            picked = if (it) picked + title.key else picked - title.key
                                        },
                                    )
                                    Text(
                                        title.anime.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            "Add titles to Watch to include them in a playlist.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            dismissButton = {
                if (name.trim() in existing) {
                    TextButton(onClick = {
                        library.deletePlaylist(name.trim(), titles)
                        revision++
                        playlistDialog = false
                    }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                } else {
                    TextButton(onClick = { playlistDialog = false }) { Text("Cancel") }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        library.savePlaylist(name, picked, titles)
                        revision++
                        playlistDialog = false
                    },
                ) { Text("Save") }
            },
        )
    }
    if (scheduleMenu) {
        AlertDialog(
            onDismissRequest = { scheduleMenu = false },
            title = { Text("Episode updates") },
            text = {
                Column {
                    val current = EpisodeUpdateWorker.interval(context)
                    for (hours in listOf(-1, 6, 12, 24, 48, 0)) {
                        val label = when (hours) {
                            -1 -> "Library interval or 12 hours"
                            0 -> "Manual only"
                            else -> "Every $hours hours"
                        }
                        TextButton(onClick = {
                            EpisodeUpdateWorker.change(context, hours)
                            scheduleMenu = false
                        }) { Text(if (hours == current) "✓  $label" else label) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { scheduleMenu = false }) { Text("Close") } },
        )
    }
    link?.let { value ->
        val uri = value.trim().toUri()
        AlertDialog(
            onDismissRequest = { link = null },
            title = { Text("Play link") },
            text = { OutlinedTextField(value, { link = it }, label = { Text("HTTPS video URL") }, singleLine = true) },
            confirmButton = {
                TextButton(
                    enabled =
                    uri.scheme == "https" && !uri.host.isNullOrBlank() && value.trim().none { it.isWhitespace() },
                    onClick = {
                        link = null
                        player.launch(videoIntent(context, uri))
                    },
                ) { Text("Play") }
            },
        )
    }
}
