package niaromi.presentation.explore

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import niaromi.domain.manga.model.Manga
import niaromi.domain.manga.model.asMangaCover
import niaromi.icons.materialsymbols.rounded.Close
import niaromi.icons.materialsymbols.rounded.Explore
import niaromi.icons.materialsymbols.rounded.Refresh
import niaromi.icons.materialsymbols.rounded.Search
import niaromi.presentation.core.components.material.PullRefresh
import niaromi.presentation.core.components.material.refreshStretch
import niaromi.presentation.core.components.material.rememberRefreshPull
import niaromi.presentation.core.components.material.rememberSpringRefreshState
import niaromi.presentation.library.components.EditorialSearchBar
import niaromi.presentation.library.components.SearchHeaderHeight
import niaromi.presentation.library.components.searchBackdrop
import niaromi.presentation.manga.components.MangaCover
import niaromi.ui.browse.source.globalsearch.SearchItemResult
import niaromi.ui.browse.source.globalsearch.SearchViewModel
import niaromi.ui.explore.CatalogFilter
import niaromi.ui.explore.ExploreItem
import niaromi.ui.explore.ExploreState
import niaromi.ui.explore.SourceFilterItem
import niaromi.ui.explore.VideoCatalog
import niaromi.ui.explore.mixExplore
import niaromi.ui.explore.searchMatchScore
import niaromi.ui.watch.AnimeTitle
import niaromi.ui.watch.groupSeries

private val ExploreBg: Color
    @Composable get() = MaterialTheme.colorScheme.background

private val ExploreCardBg: Color
    @Composable get() = MaterialTheme.colorScheme.surfaceContainer

private val ExploreBorder: Color
    @Composable get() = MaterialTheme.colorScheme.outlineVariant

private val ExploreText: Color
    @Composable get() = MaterialTheme.colorScheme.onBackground

private val ExploreMuted: Color
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

private val AmberGold: Color
    @Composable get() = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
        Color(0xFFFBBF24)
    } else {
        Color(0xFFD97706)
    }

private val AmberBg: Color
    @Composable get() = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
        Color(0xFF38230B)
    } else {
        Color(0xFFFEF3C7)
    }

@Composable
internal fun ExploreScreen(
    state: ExploreState,
    searchState: SearchViewModel.State,
    onMangaClick: (Manga) -> Unit,
    onRefresh: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSearchExtensions: (String) -> Unit,
    modifier: Modifier = Modifier,
    listState: androidx.compose.foundation.lazy.LazyListState =
        androidx.compose.foundation.lazy.rememberLazyListState(),
    onLoadMore: () -> Unit = {},
    videos: List<VideoCatalog>,
    showWatchFilter: Boolean = videos.isNotEmpty(),
    loadFailures: List<String> = emptyList(),
    onVideoClick: (AnimeTitle) -> Unit,
) {
    val shouldLoadMore by remember(listState) {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > 0 && lastVisible >= totalItems - 6
        }
    }

    val refreshState = rememberSpringRefreshState()
    val pull = rememberRefreshPull(refreshState, state.isRefreshing)
    val query = state.searchQuery.trim()
    val searchResults = remember(searchState.items, searchState.resultsQuery, query, state.preferredIds) {
        if (searchState.resultsQuery != query) {
            emptyList()
        } else {
            searchState.items.flatMap { (source, result) ->
                (result as? SearchItemResult.Success)?.result.orEmpty().map { manga ->
                    ExploreItem(
                        manga = manga,
                        sourceId = source.id,
                        sourceName = source.name,
                        isPreferredSource = source.id in state.preferredIds,
                    )
                }
            }.distinctBy { it.manga.id }.sortedWith(
                compareByDescending<ExploreItem> { searchMatchScore(it.manga.title, query) }
                    .thenByDescending { it.isPreferredSource }
                    .thenBy { it.manga.title.length },
            )
        }
    }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = videos.find { it.id == filter }
    val videoOnly = selected != null || filter == "video" || (filter != null && videos.isEmpty())
    val scope = rememberCoroutineScope()
    val manga = if (videoOnly) {
        emptyList()
    } else if (query.isEmpty()) {
        state.allItems
    } else {
        searchResults
    }
    val visible = selected?.let { listOf(it) } ?: videos
    val rows = remember(manga, visible, visible.map { it.titles }, query) {
        val books = manga.map { Result.Book(it) }
        val groupedBySource = visible.associate { it.id to groupSeries(it.titles).map { g -> g.first() } }
        val shows = visible.groupBy { it.preferred }.toSortedMap(reverseOrder()).values.flatMap { sources ->
            val maxLen = sources.maxOfOrNull { groupedBySource[it.id]?.size ?: 0 } ?: 0
            buildList {
                for (i in 0 until maxLen) {
                    sources.forEach { source ->
                        groupedBySource[source.id]?.getOrNull(i)?.let { add(Result.Video(it, source)) }
                    }
                }
            }
        }
        val combined = if (query.isEmpty()) {
            mixExplore<Result>(books, shows)
        } else {
            val rankedShows = shows.sortedWith(
                compareByDescending<Result.Video> { searchMatchScore(it.title.anime.title, query) }
                    .thenByDescending { it.catalog.preferred }
                    .thenBy { it.title.anime.title.length },
            )
            // Group by relevance tier so exact matches stay at the top while keeping books and videos mixed.
            val booksByScore = books.groupBy { searchMatchScore(it.item.manga.title, query) }
            val showsByScore = rankedShows.groupBy { searchMatchScore(it.title.anime.title, query) }
            (3 downTo 0).flatMap { score ->
                mixExplore<Result>(booksByScore[score].orEmpty(), showsByScore[score].orEmpty())
            }
        }
        combined.chunked(3)
    }
    val lastRow by remember(listState) {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
    }
    val videoCount = visible.sumOf { it.titles.size }
    val needsVideo = query.isEmpty() && !videoOnly && visible.isNotEmpty() &&
        !state.isLoading && !state.isRefreshing &&
        videoCount <= (lastRow + 6) * 9 / 10
    var lastVideoLoadCount by remember(filter, query) { mutableStateOf(-1) }
    LaunchedEffect(needsVideo, visible.size) {
        if (needsVideo && lastVideoLoadCount != videoCount) {
            lastVideoLoadCount = videoCount
            visible.filter { it.more && it.message.isEmpty() }.forEach { catalog ->
                scope.launch { catalog.load() }
            }
        }
    }
    LaunchedEffect(shouldLoadMore, query, state.isRefreshing, state.isLoadingMore, videoOnly) {
        if (!videoOnly && query.isEmpty() && shouldLoadMore && !state.isLoading && !state.isLoadingMore &&
            state.hasMorePages
        ) {
            onLoadMore()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ExploreBg),
    ) {
        PullRefresh(
            refreshing = state.isRefreshing,
            state = refreshState,
            enabled = !state.isLoading && !listState.canScrollBackward,
            indicatorPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()),
            onRefresh = { if (query.isEmpty()) onRefresh() else onSearchExtensions(query) },
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize().statusBarsPadding().refreshStretch(pull)) {
                val scrolled by remember(listState) {
                    derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().searchBackdrop(scrolled),
                    contentPadding = PaddingValues(top = SearchHeaderHeight, bottom = 100.dp),
                ) {
                    if (showWatchFilter || videos.isNotEmpty() || filter != null) {
                        item(key = "filter") {
                            CatalogFilter(videos, filter) {
                                filter = it
                                scope.launch { listState.scrollToItem(0) }
                            }
                        }
                    }
                    if (loadFailures.isNotEmpty()) {
                        item(key = "video-load-errors") {
                            Text(
                                "Could not load ${loadFailures.joinToString()}. Open Extensions → Watch → Test.",
                                modifier = Modifier.padding(16.dp),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    items(
                        items = rows,
                        key = { row ->
                            row.joinToString("|") { card ->
                                when (card) {
                                    is Result.Book -> "b:${card.item.manga.id}"
                                    is Result.Video -> "v:${card.title.key}"
                                }
                            }
                        },
                    ) { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            row.forEach { card ->
                                Box(Modifier.weight(1f)) {
                                    when (card) {
                                        is Result.Book -> ExploreGridCard(card.item, { onMangaClick(card.item.manga) })
                                        is Result.Video -> ExploreTitleCard(
                                            card.title.anime.title,
                                            card.title.anime.thumbnail_url,
                                            "▶ ${card.catalog.name}",
                                            card.catalog.preferred,
                                            { onVideoClick(card.title) },
                                        )
                                    }
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    if (selected?.more == true) {
                        item { TextButton(onClick = { scope.launch { selected.load() } }) { Text("Load more") } }
                    }
                    val searching = if (query.isEmpty()) {
                        state.isLoading || state.isLoadingMore
                    } else {
                        searchState.resultsQuery != query || searchState.progress < searchState.total
                    }
                    if ((!videoOnly && searching) || visible.any { it.message == "Loading…" }) {
                        item { ExploreLoadingIndicator("Loading titles…") }
                    } else if (rows.isEmpty() || !selected?.message.isNullOrEmpty()) {
                        item {
                            val message = selected?.message ?: when {
                                visible.any { it.message.isNotEmpty() && it.message != "No titles found" } ||
                                    (
                                        query.isNotEmpty() && searchState.items.values.any {
                                            it is SearchItemResult.Error
                                        }
                                        ) ->
                                    "Some sources are unavailable. Select a source for details."
                                !videoOnly && query.isEmpty() -> state.errorMessage ?: "No titles found"
                                else -> "No titles found"
                            }
                            ExploreEmptyState(message, {
                                if (query.isEmpty()) onRefresh() else onSearchExtensions(query)
                            })
                        }
                    }
                }
                EditorialSearchBar(
                    query = state.searchQuery,
                    onQueryChange = onSearchQueryChange,
                    onSearch = { onSearchExtensions(query) },
                    placeholder = "",
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
            }
        }
    }
}

private sealed interface Result {

    class Book(val item: ExploreItem) : Result

    class Video(val title: AnimeTitle, val catalog: VideoCatalog) : Result
}

@Composable
private fun ExploreGridCard(
    item: ExploreItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ExploreTitleCard(
        item.manga.title,
        item.manga.asMangaCover(),
        item.sourceName,
        item.isPreferredSource,
        onClick,
        modifier,
    )
}

@Composable
internal fun ExploreTitleCard(
    title: String,
    cover: Any?,
    sourceName: String,
    preferred: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth()) {
            MangaCover.Book(
                data = cover,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(6.dp),
                contentDescription = title,
            )

            // Source Badge overlay
            val badgeBg = if (preferred) AmberBg else Color(0xCC171717)
            val badgeTextCol = if (preferred) AmberGold else Color.White
            val badgeLabel = if (preferred) "★ $sourceName" else sourceName

            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(badgeBg)
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            ) {
                Text(
                    text = badgeLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeTextCol,
                    ),
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = title,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall,
            color = ExploreText,
        )
    }
}

@Composable
private fun ExploreLoadingIndicator(
    message: String = "Gathering fresh titles across extensions...",
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(message, style = MaterialTheme.typography.labelMedium, color = ExploreMuted)
        repeat(2) {
            Row(
                Modifier.fillMaxWidth().padding(top = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                repeat(3) {
                    Column(Modifier.weight(1f)) {
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                                .background(ExploreCardBg, RoundedCornerShape(8.dp)),
                        )
                        Spacer(
                            Modifier.padding(top = 8.dp).fillMaxWidth(0.72f).height(9.dp)
                                .background(ExploreCardBg, RoundedCornerShape(5.dp)),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExploreEmptyState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 64.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = niaromi.icons.materialsymbols.MaterialSymbols.Rounded.Explore,
                contentDescription = null,
                tint = ExploreMuted,
                modifier = Modifier.size(48.dp),
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = message,
                textAlign = TextAlign.Center,
                style = TextStyle(
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = ExploreMuted,
                ),
            )
            Spacer(modifier = Modifier.height(20.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "Retry",
                    style = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    ),
                )
            }
        }
    }
}
