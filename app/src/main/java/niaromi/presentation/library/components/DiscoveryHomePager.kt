package niaromi.presentation.library.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isUnspecified
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import niaromi.app.di.appGraph
import niaromi.domain.library.model.LibraryManga
import niaromi.presentation.components.DropdownMenu
import niaromi.presentation.core.components.material.SpringRefreshState
import niaromi.presentation.core.components.material.rememberRefreshPull
import niaromi.presentation.core.util.collectAsState
import niaromi.presentation.manga.components.MangaCover
import niaromi.ui.updates.HomeUpdate
import kotlin.math.roundToInt

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun DiscoveryHomePager(
    sections: List<DiscoveryCategorySection>,
    onSectionChanged: (Long) -> Unit,
    refreshState: SpringRefreshState,
    allTitles: List<LibraryManga>,
    latestUpdates: List<HomeUpdate>,
    onClickManga: (Long, Long?, String?) -> Unit,
    onLatestChapters: () -> Unit,
    onSearchSources: () -> Unit,
    onGettingStarted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pages = remember(sections, allTitles) {
        val browsable = sections.filterNot {
            it.id == LATEST_CHAPTERS_SECTION_ID ||
                (it.id == NO_GENRE_SECTION_ID && it.items.size == allTitles.size)
        }
        listOf(DiscoveryCategorySection(0L, "All titles", allTitles)) +
            browsable.filter { it.id < 0L } + browsable.filter { it.id > 0L }
    }
    val libraryPreferences = LocalContext.current.appGraph.libraryPreferences
    val separateSort by libraryPreferences.categorizedDisplaySettings.collectAsState()
    val density = LocalDensity.current
    val resumeHandler = rememberResumeReadingHandler()
    val showUpdatesCount by libraryPreferences.newShowUpdatesCount.collectAsState()
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val cardTitleStyle = remember(typography.labelMedium, colorScheme.onBackground) {
        typography.labelMedium.copy(
            fontWeight = FontWeight.Medium,
            color = colorScheme.onBackground,
        )
    }
    val cardTitleLineHeight = cardTitleStyle.lineHeight.takeUnless { it.isUnspecified } ?: 16.sp
    val cardMinTitleHeight = with(density) { (cardTitleLineHeight * 2).toDp() }
    val badgeUnreadBg = colorScheme.tertiary
    val badgeUnreadFg = colorScheme.onTertiary
    val badgeFontSize = typography.bodySmall.fontSize

    HomeShelves(
        pages = remember(pages) { pages.map { HomeShelf(it.id, it.name, it.items) } },
        refreshState = refreshState,
        modifier = modifier,
        onSectionChanged = onSectionChanged,
        itemKey = { it.id },
        sorted = { section ->
            val page = if (separateSort && section.id > 0) {
                val preference = remember(section.id) { libraryPreferences.discoverySortFor(section.id) }
                val sort by preference.collectAsState()
                remember(section, sort) {
                    section.copy(items = sortDiscoveryTitles(section.items, sort, section.id))
                }
            } else {
                section
            }
            page
        },
        summary = {
            LatestChaptersSummary(
                updates = latestUpdates,
                showUpdatesCount = showUpdatesCount,
                resumeHandler = resumeHandler,
                onClickManga = { onClickManga(it, LATEST_CHAPTERS_SECTION_ID, "Latest Chapters") },
                onOpen = onLatestChapters,
            )
        },
        empty = {
            Column(Modifier.padding(vertical = 8.dp)) {
                Text("No titles here", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row {
                    TextButton(onClick = onSearchSources) { Text("Search extensions") }
                    TextButton(onClick = onGettingStarted) { Text("Getting started") }
                }
            }
        },
        card = { item, page, cardModifier ->
            EditorialMangaCard(
                item = item,
                modifier = cardModifier,
                onClick = { onClickManga(item.id, page.id, page.name) },
                resumeHandler = resumeHandler,
                titleStyle = cardTitleStyle,
                minTitleHeight = cardMinTitleHeight,
                badgeUnreadBg = badgeUnreadBg,
                badgeUnreadFg = badgeUnreadFg,
                badgeFontSize = badgeFontSize,
            )
        },
    )
}

internal data class HomeShelf<T>(val id: Long, val name: String, val items: List<T>)

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun <T> HomeShelves(
    pages: List<HomeShelf<T>>,
    refreshState: SpringRefreshState,
    itemKey: (T) -> Any,
    summary: @Composable () -> Unit,
    empty: @Composable () -> Unit,
    card: @Composable (T, HomeShelf<T>, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    onSectionChanged: (Long) -> Unit = {},
    sorted: @Composable (HomeShelf<T>) -> HomeShelf<T> = { it },
    collectionLabel: String = "Collections",
    countLabel: String = "Collection",
) {
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val panel = MaterialTheme.colorScheme.surface
    val pull by rememberRefreshPull(refreshState)
    val selectedPage = pages[pager.currentPage.coerceIn(pages.indices)]
    LaunchedEffect(selectedPage.id) { onSectionChanged(selectedPage.id) }
    var sectionMenuOpen by remember { mutableStateOf(false) }
    var collapsed by remember { mutableFloatStateOf(0f) }
    var collapseAnimation by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(pager.currentPage, pages.size) {
        if (pager.currentPage !in pages.indices) {
            pager.scrollToPage(pager.currentPage.coerceIn(pages.indices))
        }
    }

    val heroColor = MaterialTheme.colorScheme.primaryContainer
    val panelExpanded by remember { derivedStateOf { collapsed < 1f } }
    val density = LocalDensity.current
    val searchHeaderPx = with(density) { SearchHeaderHeight.roundToPx() }
    val maxHeroPx = with(density) { 294.dp.roundToPx() }
    var heroPixels by remember { mutableFloatStateOf(1f) }
    val movePanel = remember {
        move@{ pixels: Float ->
            if (pixels == 0f) return@move 0f
            collapseAnimation?.cancel()
            val before = collapsed
            collapsed = (before - pixels / heroPixels).coerceIn(0f, 1f)
            (before - collapsed) * heroPixels
        }
    }
    val scroll = remember(movePanel) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                Offset(0f, movePanel(available.y.coerceAtMost(0f)))

            // Expand only after the titles list reaches its top.
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset = Offset(0f, movePanel(available.y.coerceAtLeast(0f)))
        }
    }
    Layout(
        modifier = modifier.fillMaxSize().clipToBounds()
            .drawBehind { drawRect(lerp(heroColor, panel, collapsed)) },
        content = {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .nestedScroll(scroll)
                    .scrollable(
                        state = rememberScrollableState { 0f },
                        orientation = Orientation.Vertical,
                    )
                    .graphicsLayer {
                        translationY = -(heroPixels * 0.15f + SearchHeaderHeight.toPx()) * collapsed +
                            38.dp.toPx() * pull
                        alpha = 1f - collapsed
                        transformOrigin = TransformOrigin(0.5f, 0f)
                        scaleX = 1f - 0.025f * pull
                        scaleY = 1f + 0.045f * pull
                    },
                color = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                summary()
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .offset {
                        val panelTop = SearchHeaderHeight.toPx() + heroPixels * (1f - collapsed) + 50.dp.toPx() * pull
                        IntOffset(0, panelTop.roundToInt())
                    }
                    .nestedScroll(scroll)
                    .background(panel, PanelShape),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .scrollable(rememberScrollableState { 0f }, Orientation.Vertical)
                        .padding(start = 12.dp, end = 12.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        TextButton(onClick = { sectionMenuOpen = true }) {
                            Text(
                                text = selectedPage.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f, fill = false),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text("▾", Modifier.padding(start = 6.dp))
                        }
                        DropdownMenu(expanded = sectionMenuOpen, onDismissRequest = { sectionMenuOpen = false }) {
                            pages.forEachIndexed { index, page ->
                                val isCollection = page.id > 0L
                                val isFirstInGroup = index > 0 &&
                                    (index == 1 || (pages[index - 1].id > 0L) != isCollection)
                                if (isFirstInGroup) {
                                    Text(
                                        text = if (isCollection) collectionLabel else "Genres",
                                        modifier = Modifier.padding(start = 12.dp, top = 12.dp, bottom = 4.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(page.name) },
                                    onClick = {
                                        sectionMenuOpen = false
                                        collapseAnimation?.cancel()
                                        collapseAnimation = scope.launch {
                                            animate(collapsed, 1f, animationSpec = tween(260)) { value, _ ->
                                                collapsed = value
                                            }
                                        }
                                        scope.launch {
                                            pager.animateScrollToPage(index, animationSpec = tween(240))
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                HorizontalPager(
                    state = pager,
                    key = { index -> pages.getOrNull(index)?.navigationKey() ?: "pending-page:$index" },
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                ) { index ->
                    val section = pages.getOrNull(index) ?: return@HorizontalPager
                    val page = sorted(section)
                    val featured = remember(page.items) { page.items.take(4).takeIf { it.size == 4 }.orEmpty() }
                    // The panel resets on return from a title. Do not restore a scrolled list into an expanded panel.
                    val titles = remember(page.navigationKey()) {
                        LazyGridState(cacheWindow = LazyLayoutCacheWindow(ahead = 180.dp, behind = 90.dp))
                    }
                    LaunchedEffect(pager.currentPage == index, panelExpanded) {
                        if (pager.currentPage == index && panelExpanded && titles.canScrollBackward) {
                            titles.scrollToItem(0)
                        }
                    }
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(HOME_GRID_COLUMNS),
                        horizontalArrangement = Arrangement.spacedBy(HOME_GRID_GAP),
                        state = titles,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 100.dp),
                    ) {
                        if (featured.isNotEmpty()) {
                            item(key = "featured", contentType = "featured", span = { GridItemSpan(maxLineSpan) }) {
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(HOME_GRID_GAP),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            if (page.id > 0L) countLabel else "From your library",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            page.items.size.toString(),
                                            style = MaterialTheme.typography.displayMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text("Titles", style = MaterialTheme.typography.bodyMedium)
                                    }
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        featured.chunked(2).forEach { covers ->
                                            Row(horizontalArrangement = Arrangement.spacedBy(HOME_GRID_GAP)) {
                                                covers.forEach { item ->
                                                    card(item, page, Modifier.weight(1f))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (page.items.isEmpty()) {
                            item(key = "empty", contentType = "empty", span = { GridItemSpan(maxLineSpan) }) {
                                empty()
                            }
                        }
                        items(
                            count = page.items.size - featured.size,
                            key = { itemKey(page.items[it + featured.size]) },
                            contentType = { "grid_title" },
                        ) { indexInGrid ->
                            val item = page.items[indexInGrid + featured.size]
                            card(item, page, Modifier.padding(vertical = 8.dp))
                        }
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val availableHeightPx = (constraints.maxHeight - searchHeaderPx).coerceAtLeast(0)
        val heroHeightPx = (availableHeightPx * 0.39f).roundToInt().coerceAtMost(maxHeroPx).coerceAtLeast(0)
        heroPixels = heroHeightPx.toFloat().coerceAtLeast(1f)
        val heroPlaceable = measurables[0].measure(
            constraints.copy(minHeight = heroHeightPx, maxHeight = heroHeightPx),
        )
        val panelPlaceable = measurables[1].measure(
            constraints.copy(minHeight = availableHeightPx, maxHeight = availableHeightPx),
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            heroPlaceable.placeRelative(0, searchHeaderPx)
            panelPlaceable.placeRelative(0, 0)
        }
    }
}

private const val HOME_PREVIEW_SIZE = 10
private const val HOME_GRID_COLUMNS = 4
private val HOME_GRID_GAP = 8.dp
private val PanelShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

private fun HomeShelf<*>.navigationKey(): String =
    if (id < NO_GENRE_SECTION_ID) "genre:$name" else "section:$id"

@Composable
private fun LatestChaptersSummary(
    updates: List<HomeUpdate>,
    showUpdatesCount: Boolean,
    resumeHandler: ResumeReadingHandler,
    onClickManga: (Long) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LatestUpdatesSummary(
        updates = updates,
        itemKey = { it.update.mangaId },
        title = { it.update.mangaTitle },
        cover = { it.update.coverData },
        open = { onClickManga(it.update.mangaId) },
        onOpen = onOpen,
        modifier = modifier,
    ) { chapters ->
        LatestChapterActions(first = chapters, showUpdatesCount = showUpdatesCount, handler = resumeHandler)
    }
}

@Composable
internal fun <T> LatestUpdatesSummary(
    updates: List<T>,
    itemKey: (T) -> Any,
    title: (T) -> String,
    cover: (T) -> Any?,
    open: (T) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable androidx.compose.foundation.layout.BoxScope.(T) -> Unit,
) {
    val buttonColors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current)
    val covers = rememberLazyListState()
    val preview = remember(updates) {
        updates.take(HOME_PREVIEW_SIZE)
    }
    LaunchedEffect(preview.firstOrNull()?.let(itemKey)) {
        covers.scrollToItem(0)
    }
    val short = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
    Column(
        modifier = modifier.fillMaxWidth().padding(
            top = if (short) 4.dp else 20.dp,
            bottom = if (short) 0.dp else 10.dp,
        ),
        verticalArrangement = Arrangement.Top,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            val titleHeight = with(LocalDensity.current) { MaterialTheme.typography.labelMedium.lineHeight.toDp() }
            val coverWidth = (maxWidth / 3.65f).coerceAtMost(118.dp)
                .coerceAtMost((maxHeight - (if (short) 0.dp else titleHeight + 4.dp)) * 2f / 3f)
            if (coverWidth >= 32.dp) {
                LazyRow(
                    state = covers,
                    contentPadding = PaddingValues(horizontal = 22.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    items(
                        items = preview,
                        key = itemKey,
                        contentType = { "latest_title" },
                    ) { item ->
                        Column(Modifier.width(coverWidth)) {
                            Box {
                                MangaCover.Book(
                                    data = cover(item),
                                    animateCover = false,
                                    modifier = Modifier.fillMaxWidth(),
                                    contentDescription = title(item),
                                    shape = RoundedCornerShape(10.dp),
                                    onClick = { open(item) },
                                    contentScale = ContentScale.Crop,
                                )
                                actions(item)
                            }
                            if (!short) {
                                Text(
                                    text = title(item),
                                    modifier = Modifier.padding(top = 4.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
        TextButton(onClick = onOpen, modifier = Modifier.padding(start = 12.dp), colors = buttonColors) {
            Text("View all updates")
        }
    }
}
