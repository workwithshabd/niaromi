package niaromi.ui.explore

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import dev.zacsweers.metrox.viewmodel.metroViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import niaromi.app.di.appGraph
import niaromi.core.navigation.LocalNavigator
import niaromi.core.navigation.MangaRoute
import niaromi.presentation.core.util.collectAsState
import niaromi.presentation.explore.ExploreScreen
import niaromi.ui.browse.source.globalsearch.GlobalSearchViewModel
import niaromi.ui.home.TopLevelRoute
import niaromi.ui.watch.AnimeLibrary
import niaromi.ui.watch.AnimeTitle
import niaromi.ui.watch.WatchBrowser

@Composable
fun ExploreTab(videoQuery: String?, consumed: () -> Unit) {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<ExploreViewModel>()
    LaunchedEffect(videoQuery) {
        videoQuery?.let {
            viewModel.setSearchQuery(it)
            consumed()
        }
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val searchViewModel = assistedMetroViewModel<GlobalSearchViewModel, GlobalSearchViewModel.Factory> {
        create(initialQuery = "", initialExtensionFilter = null, searchAllSources = true)
    }
    val searchState by searchViewModel.state.collectAsState()
    val feedListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    val query = state.searchQuery.trim()
    val listState = if (query.isEmpty()) feedListState else searchListState
    val search = remember(searchViewModel) {
        { text: String ->
            searchViewModel.updateSearchQuery(text.trim())
            searchViewModel.search()
        }
    }
    LaunchedEffect(query) {
        if (query.isNotEmpty()) {
            if (searchState.resultsQuery == query) return@LaunchedEffect
            searchListState.scrollToItem(0)
            delay(350)
            search(query)
        } else if (!searchState.resultsQuery.isNullOrEmpty()) {
            search("")
        }
    }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    ResultEffect<Unit>(resultKey = TopLevelRoute.Explore.reselectEventKey) {
        focusManager.clearFocus()
        viewModel.setSearchQuery("")
        scope.launch { feedListState.scrollToItem(0) }
    }

    val context = LocalContext.current
    val hideWatchPref by remember { context.appGraph.basePreferences.hideWatch }.collectAsState()
    val showWatch = !hideWatchPref
    val videos = viewModel.videoFeed
    LaunchedEffect(query, showWatch) {
        if (showWatch) videos.show(context.applicationContext, query)
    }
    var selected by remember { mutableStateOf<AnimeTitle?>(null) }
    val player = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    if (showWatch) {
        selected?.let { title ->
            WatchBrowser(title, remember { AnimeLibrary(context) }, null, { selected = null }, onSearch = {
                selected = null
                viewModel.setSearchQuery(it)
            }) { player.launch(it) }
            return
        }
    }
    ExploreScreen(
        videos = if (showWatch) videos.catalogs else emptyList(),
        showWatchFilter = showWatch,
        loadFailures = if (showWatch) videos.loadFailures else emptyList(),
        onVideoClick = { if (showWatch) selected = it },
        state = state,
        listState = listState,
        searchState = searchState,
        onMangaClick = { manga ->
            navigator.push(MangaRoute(manga.id, fromSource = query.isNotEmpty(), fromSearch = true))
        },
        onRefresh = {
            if (showWatch) videos.show(context.applicationContext, query, force = true, immediate = true)
            viewModel.refresh()
        },
        onSearchQueryChange = viewModel::setSearchQuery,
        onSearchExtensions = {
            if (showWatch) videos.show(context.applicationContext, query, force = true, immediate = true)
            search(it)
        },
        onLoadMore = viewModel::loadNextPage,
    )
}
