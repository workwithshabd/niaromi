package niaromi.ui.explore

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.animesource.AnimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import logcat.LogPriority
import niaromi.app.di.appGraph
import niaromi.core.common.util.system.logcat
import niaromi.presentation.explore.ExploreTitleCard
import niaromi.ui.watch.AnimeExtensions
import niaromi.ui.watch.AnimeTitle
import kotlin.coroutines.coroutineContext

internal class VideoCatalog(
    private val pkg: String,
    private val source: AnimeSource,
    private val query: String,
    val preferred: Boolean,
) {
    val name = source.name
    val id = "$pkg:${source.id}"
    var titles by mutableStateOf(emptyList<AnimeTitle>())
        private set
    var message by mutableStateOf("Loading…")
        private set
    private var page = 1
    var more by mutableStateOf(false)
        private set

    suspend fun load() {
        more = false
        message = "Loading…"
        try {
            val result = withTimeout(20000) {
                withContext(Dispatchers.IO) {
                    if (query.isEmpty()) {
                        source.getPopularAnime(page)
                    } else {
                        source.getSearchAnime(page, query, source.getFilterList())
                    }
                }
            }
            titles = (titles + result.animes.map { AnimeTitle(pkg, source.id, it) }).distinctBy { it.key }
            message = if (titles.isEmpty()) "No titles found" else ""
            more = result.hasNextPage
            page++
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            logcat(LogPriority.ERROR, e) { "Video catalog failed for $name ($pkg)" }
            val detail = e.message?.trim()?.take(120).orEmpty()
            message = when {
                detail.contains("token is required", true) -> {
                    "Token required. Open Extensions → $name → Source settings."
                }
                detail.isNotEmpty() -> "Unavailable: $detail. Pull down to retry."
                else -> "Unavailable. Pull down to retry."
            }
        } catch (e: LinkageError) {
            logcat(LogPriority.ERROR, e) { "Video catalog linkage error for $name ($pkg)" }
            val root = generateSequence<Throwable>(e) { it.cause }.last()
            val frame = root.stackTrace.firstOrNull()?.let {
                "${it.className.substringAfterLast('.')}.${it.methodName}"
            }
            val detail = listOfNotNull(
                e::class.simpleName,
                root.takeIf { it !== e }?.let { "${it::class.simpleName}: ${it.message?.take(80)}" }
                    ?: e.message?.take(100),
                frame,
            ).filter { it.isNotBlank() }.joinToString(" · ")
            message = if (detail.isNotEmpty()) {
                "Incompatible extension ($detail)"
            } else {
                "Incompatible extension"
            }
        }
    }
}

internal class ExploreVideos(private val scope: CoroutineScope) {
    var catalogs by mutableStateOf(emptyList<VideoCatalog>())
        private set
    private var feed = emptyList<VideoCatalog>()
    private var search = emptyList<VideoCatalog>()
    private var lastQuery: String? = null
    private var searchJob: Job? = null
    private var feedJob: Job? = null
    private var settings: List<Any>? = null

    fun show(context: Context, query: String, force: Boolean = false) {
        val service = AnimeExtensions(context)
        val preferences = context.appGraph.sourcePreferences
        val preferred = preferences.preferredExtensions.get()
        val languages = preferences.enabledLanguages.get()
        val disabled = preferences.disabledSources.get()
        val key = listOf(preferred, languages, disabled, AnimeExtensions.generation)
        if (key != settings) {
            settings = key
            feedJob?.cancel()
            searchJob?.cancel()
            feed = emptyList()
            search = emptyList()
            lastQuery = null
        }
        val sameSearch = query == lastQuery
        if (query.isNotEmpty() && !sameSearch) search = emptyList()
        lastQuery = query
        catalogs = if (query.isEmpty()) feed else search
        if (!force && (
                catalogs.isNotEmpty() || (sameSearch && searchJob?.isActive == true && query.isNotEmpty()) ||
                    (query.isEmpty() && feedJob?.isActive == true)
                )
        ) {
            return
        }
        if (query.isEmpty()) feedJob?.cancel() else searchJob?.cancel()
        val job = scope.launch {
            if (query.isNotEmpty()) delay(350)
            val sources = withContext(Dispatchers.IO) {
                service.installed().filter(service::trusted).sortedByDescending {
                    it.pkg in preferred
                }.flatMap { plugin ->
                    try {
                        service.sources(plugin).filter {
                            (it.lang == "all" || it.lang in languages) && it.id.toString() !in disabled
                        }.map { VideoCatalog(plugin.pkg, it, query, plugin.pkg in preferred) }
                    } catch (e: Exception) {
                        coroutineContext.ensureActive()
                        logcat(LogPriority.ERROR, e) { "Failed to load video sources for ${plugin.pkg}" }
                        emptyList()
                    } catch (e: LinkageError) {
                        logcat(LogPriority.ERROR, e) { "Linkage error loading video sources for ${plugin.pkg}" }
                        emptyList()
                    }
                }
            }
            if (query.isEmpty()) feed = sources else search = sources
            if (lastQuery == query) catalogs = sources
            val limit = Semaphore(4)
            sources.forEach { catalog -> launch { limit.withPermit { catalog.load() } } }
        }
        if (query.isEmpty()) feedJob = job else searchJob = job
    }
}

internal fun <T> mixExplore(books: List<T>, videos: List<T>): List<T> = buildList {
    var book = 0
    var video = 0
    while (book < books.size || video < videos.size) {
        val slot = size % 10
        if (book == books.size || (video < videos.size && (slot == 1 || slot == 4 || slot == 8))) {
            add(videos[video++])
        } else {
            add(books[book++])
        }
    }
}

@Composable
internal fun CatalogFilter(catalogs: List<VideoCatalog>, filter: String?, select: (String?) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val selected = catalogs.find { it.id == filter }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Explore", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = { menu = true }) {
            Text((selected?.name ?: if (filter == "video") "All video" else "All titles") + " ▾")
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("All titles") }, onClick = {
                select(null)
                menu = false
            })
            DropdownMenuItem(text = { Text("All video") }, onClick = {
                select("video")
                menu = false
            })
            catalogs.forEach { catalog ->
                DropdownMenuItem(
                    text = { Text("${catalog.name} · ${catalog.titles.size}") },
                    onClick = {
                        select(catalog.id)
                        menu = false
                    },
                )
            }
        }
    }
}
