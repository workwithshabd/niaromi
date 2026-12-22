package niaromi.ui.watch

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import niaromi.icons.materialsymbols.MaterialSymbols
import niaromi.icons.materialsymbols.rounded.FilterList
import niaromi.presentation.components.AppBar
import niaromi.presentation.core.components.material.Scaffold
import niaromi.presentation.updates.UpdatesGrid

internal fun groupEpisodes(releases: List<EpisodeRelease>, query: String = ""): List<List<EpisodeRelease>> {
    val search = query.trim()
    return releases.filter { it.series.anime.title.contains(search, true) || it.name.contains(search, true) }
        .groupBy { it.series.key }.values.toList()
}

@Composable
internal fun EpisodeUpdatesScreen(
    releases: List<EpisodeRelease>,
    updating: Boolean,
    back: () -> Unit,
    open: (AnimeTitle) -> Unit,
    play: (EpisodeRelease) -> Unit,
    actions: @Composable BoxScope.(List<EpisodeRelease>) -> Unit,
) {
    val context = LocalContext.current
    val feed = remember { EpisodeFeed(context) }
    val history = remember { WatchHistory(context) }
    var query by rememberSaveable { mutableStateOf("") }
    var unwatched by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<String?>(null) }
    val groups = remember(releases, query, unwatched) {
        groupEpisodes(releases.filterNot { unwatched && history.watched(it.episode) }, query)
    }
    BackHandler(onBack = back)
    Scaffold(topBar = { behavior ->
        AppBar(title = "Latest Episodes", navigateUp = back, scrollBehavior = behavior, actions = {
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(MaterialSymbols.Rounded.FilterList, "Update options")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (unwatched) "Show all" else "Unwatched only") }, onClick = {
                        unwatched = !unwatched
                        menu = false
                    })
                    DropdownMenuItem(text = { Text("Update library") }, onClick = {
                        EpisodeUpdateWorker.enqueue(context)
                        menu = false
                    })
                }
            }
        })
    }) { padding ->
        UpdatesGrid(
            padding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom =
                padding.calculateBottomPadding() + 80.dp,
            ),
            query = query, onQueryChange = { query = it }, placeholder = "Search latest episodes",
            refresh = { EpisodeUpdateWorker.enqueue(context) }, refreshing = updating,
            hasActiveFilters = unwatched,
            lastUpdated = feed.prefs.getLong("lastUpdate", 0L),
            groups = groups,
            itemKey = { it.first().series.key },
            title = { it.first().series.anime.title },
            cover = { it.first().series.anime.thumbnail_url },
            onClick = { open(it.first().series) },
            onLongClick = { selected = it.first().series.key },
            actions = actions,
        )
    }
    groups.find { it.first().series.key == selected }?.let { group ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(group.first().series.anime.title) },
            text = {
                LazyColumn {
                    items(group, key = { it.episode }) { entry ->
                        TextButton(modifier = Modifier.fillMaxWidth(), onClick = {
                            selected = null
                            play(entry)
                        }) { Text(entry.name) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text("Done") } },
        )
    }
}
