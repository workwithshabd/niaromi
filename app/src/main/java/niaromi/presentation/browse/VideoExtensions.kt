package niaromi.presentation.browse

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import niaromi.app.di.appGraph
import niaromi.core.navigation.LocalNavigator
import niaromi.core.navigation.VideoSourceRoute
import niaromi.domain.extension.model.ExtensionStore
import niaromi.icons.materialsymbols.MaterialSymbols
import niaromi.icons.materialsymbols.roundedfilled.PlayArrow
import niaromi.presentation.browse.components.BaseBrowseItem
import niaromi.ui.browse.extension.ExtensionUiModel
import niaromi.ui.watch.AnimeApk
import niaromi.ui.watch.AnimeExtensions
import niaromi.ui.watch.AnimePlugin
import niaromi.util.system.LocaleHelper
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import tachiyomi.i18n.MR

internal data class VideoRow(
    val name: String,
    val pkg: String,
    val detail: String,
    val action: String,
    val browse: Boolean = false,
    val click: () -> Unit,
)

internal data class VideoRows(
    val groups: Map<ExtensionUiModel.Header, List<VideoRow>>,
    val loading: Boolean,
    val failures: List<String>,
)

private object VideoListing {
    var stores: List<ExtensionStore>? = null
    var complete = false
    var rows = emptyList<AnimeApk>()

    fun key(store: ExtensionStore) = "${store.indexUrl}|${store.signingKey}|${store.isLegacy}"

    fun encode(rows: List<AnimeApk>): String {
        val data = JSONArray()
        rows.forEach { data.put(JSONArray().put(it.name).put(it.pkg).put(it.url.toString()).put(it.signer)) }
        return data.toString()
    }

    fun decode(value: String): List<AnimeApk> {
        val data = JSONArray(value)
        return List(data.length()) {
            val fields = data.getJSONArray(it)
            AnimeApk(fields.getString(0), fields.getString(1), fields.getString(2).toHttpUrl(), fields.getString(3))
        }
    }
}

@Composable
internal fun rememberVideoRows(query: String?, refreshing: Boolean): VideoRows {
    val context = LocalContext.current
    val service = remember(context) { AnimeExtensions(context) }
    val scope = rememberCoroutineScope()
    val stores by remember { context.appGraph.extensionStoreRepository.getAllAsFlow() }
        .collectAsStateWithLifecycle(VideoListing.stores)
    var installed by remember { mutableStateOf(AnimeExtensions.snapshot.orEmpty()) }
    var available by remember { mutableStateOf(VideoListing.rows) }
    var loading by remember { mutableStateOf(VideoListing.stores == null) }
    var failures by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(emptySet<String>()) }
    var removing by remember { mutableStateOf<AnimePlugin?>(null) }

    LaunchedEffect(refreshing) {
        installed = withContext(Dispatchers.IO) {
            if (refreshing) service.installed() else AnimeExtensions.snapshot ?: service.installed()
        }
    }
    var refreshCount by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(refreshing) { if (refreshing) refreshCount++ }
    LaunchedEffect(stores, refreshCount) {
        val current = stores ?: return@LaunchedEffect
        if (refreshCount == 0 && current == VideoListing.stores && failures.isEmpty() &&
            VideoListing.complete
        ) {
            return@LaunchedEffect
        }
        val cache = context.getSharedPreferences("video_listings", android.content.Context.MODE_PRIVATE)
        val saved = withContext(Dispatchers.IO) {
            current.associateWith { store ->
                cache.getString(VideoListing.key(store), null)?.let {
                    runCatching { VideoListing.decode(it) }.getOrNull()
                }
            }
        }
        available = saved.values.filterNotNull().flatten().distinctBy { it.pkg }
        val missing = current.filter { refreshCount > 0 || saved[it] == null }
        loading = available.isEmpty() && missing.isNotEmpty()
        val catalogs = missing.map { store ->
            async(Dispatchers.IO) {
                store to runCatching {
                    val rows = service.catalog(store)
                    cache.edit { putString(VideoListing.key(store), VideoListing.encode(rows)) }
                    rows
                }
            }
        }.awaitAll().toMap()
        if (catalogs.isNotEmpty()) failures = catalogs.filterValues { it.isFailure }.keys.map { it.name }
        available = current.flatMap { catalogs[it]?.getOrNull() ?: saved[it].orEmpty() }.distinctBy { it.pkg }
        VideoListing.complete = failures.isEmpty()
        VideoListing.stores = current
        VideoListing.rows = available
        loading = false
    }

    fun change(pkg: String, task: () -> Unit) {
        if (pkg in busy) return
        busy = busy + pkg
        scope.launch {
            try {
                withContext(Dispatchers.IO) { task() }
                installed = withContext(Dispatchers.IO) { service.installed() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "Extension operation failed", Toast.LENGTH_LONG).show()
            } finally {
                busy = busy - pkg
            }
        }
    }

    removing?.let { plugin ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${plugin.name}?") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    change(plugin.pkg) { service.remove(plugin) }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }

    val groups = remember(available, installed, query, busy) {
        val result = mutableMapOf<ExtensionUiModel.Header, MutableList<VideoRow>>()
        val packages = installed.map { it.pkg }.toSet()
        fun matches(name: String, pkg: String) = query.orEmpty().split(',').any {
            "$name $pkg video anime".contains(it.trim(), true)
        }
        installed.filter { matches(it.name, it.pkg) }.forEach { plugin ->
            val local = service.isPrivate(plugin)
            result.getOrPut(ExtensionUiModel.Header.Resource(MR.strings.ext_installed)) { mutableListOf() }
                .add(
                    VideoRow(
                        plugin.name,
                        plugin.pkg,
                        "Video · Trust and settings",
                        if (local) "Remove" else "Settings",
                        browse = true,
                    ) {
                        if (local) removing = plugin
                    },
                )
        }
        available.filter { it.pkg !in packages && matches(it.name, it.pkg) }.forEach { apk ->
            val lang = apk.pkg.substringBeforeLast('.').substringAfterLast('.')
            val label = LocaleHelper.getSourceDisplayName(lang, context)
            val detail = if (apk.signer.isBlank()) "Unverified publisher" else apk.url.host
            val action = if (apk.pkg in busy) "Installing…" else "Install"
            result.getOrPut(ExtensionUiModel.Header.Text(label)) { mutableListOf() }
                .add(
                    VideoRow(apk.name, apk.pkg, "Video · $detail", action) {
                        change(apk.pkg) { service.install(apk) }
                    },
                )
        }
        result
    }
    return VideoRows(groups, loading, failures)
}

@Composable
internal fun VideoExtensionItem(row: VideoRow) {
    val navigator = LocalNavigator.current
    val open: () -> Unit = { navigator.push(VideoSourceRoute(row.pkg)) }
    BaseBrowseItem(
        onClickItem = if (row.browse) open else row.click,
        icon = {
            Icon(MaterialSymbols.RoundedFilled.PlayArrow, "Video", Modifier.size(40.dp))
        },
        action = { TextButton(onClick = if (row.action == "Settings") open else row.click) { Text(row.action) } },
    ) {
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(row.name, style = MaterialTheme.typography.titleMedium)
            Text(row.detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}
