package niaromi.presentation.browse

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
    val openOnAction: Boolean = false,
    val busy: Boolean = false,
    val test: (() -> Unit)? = null,
    val remove: (() -> Unit)? = null,
    val click: () -> Unit,
)

internal data class VideoRows(
    val groups: Map<ExtensionUiModel.Header, List<VideoRow>>,
    val loading: Boolean,
    val failures: List<String>,
    val refresh: () -> Unit,
)

private object VideoListing {
    var stores: List<ExtensionStore>? = null
    var rows = emptyList<AnimeApk>()

    fun key(store: ExtensionStore) = "${store.indexUrl}|${store.signingKey}|${store.isLegacy}"

    fun encode(rows: List<AnimeApk>): String {
        val data = JSONArray()
        rows.forEach {
            data.put(
                JSONArray().put(it.name).put(it.pkg).put(it.url.toString()).put(it.signer).put(it.code).put(it.version),
            )
        }
        return data.toString()
    }

    fun decode(value: String): List<AnimeApk> {
        val data = JSONArray(value)
        return List(data.length()) {
            val fields = data.getJSONArray(it)
            AnimeApk(
                fields.getString(0),
                fields.getString(1),
                fields.getString(2).toHttpUrl(),
                fields.getString(3),
                fields.getLong(4),
                fields.getString(5),
            )
        }
    }
}

@Composable
internal fun rememberVideoRows(query: String?): VideoRows {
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
    var testing by remember { mutableStateOf<AnimePlugin?>(null) }
    var privateUpdate by remember { mutableStateOf<Pair<AnimePlugin, AnimeApk>?>(null) }
    var removing by remember { mutableStateOf<AnimePlugin?>(null) }

    var refreshCount by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(refreshCount) {
        val scan = scope.launch {
            installed = withContext(Dispatchers.IO) { service.installed() }
        }
        onPauseOrDispose { scan.cancel() }
    }
    LaunchedEffect(stores, refreshCount) {
        val current = stores ?: return@LaunchedEffect
        val cache = context.getSharedPreferences("video_listings", android.content.Context.MODE_PRIVATE)
        val saved = withContext(Dispatchers.IO) {
            current.associateWith { store ->
                cache.getString(VideoListing.key(store), null)?.let {
                    runCatching { VideoListing.decode(it) }.getOrNull()
                }
            }
        }
        available = saved.values.filterNotNull().flatten()
        loading = current.isNotEmpty()
        val catalogs = current.map { store ->
            async(Dispatchers.IO) {
                store to runCatching {
                    val rows = service.catalog(store)
                    cache.edit { putString(VideoListing.key(store), VideoListing.encode(rows)) }
                    rows
                }
            }
        }.awaitAll().toMap()
        failures = catalogs.filterValues { it.isFailure }.keys.map { it.name }
        available = current.flatMap { catalogs[it]?.getOrNull() ?: saved[it].orEmpty() }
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

    testing?.let { plugin -> VideoHealthDialog(plugin, service) { testing = null } }
    privateUpdate?.let { (plugin, update) ->
        AlertDialog(
            onDismissRequest = { privateUpdate = null },
            title = { Text("Update ${plugin.name} in Niaromi?") },
            text = {
                Text(
                    "Niaromi will use a private copy. Other apps will keep using the device version. " +
                        "Remove the private copy to use the device version again.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    privateUpdate = null
                    change(plugin.pkg) { service.install(update, plugin) }
                }) { Text("Update") }
            },
            dismissButton = { TextButton(onClick = { privateUpdate = null }) { Text("Cancel") } },
        )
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

    val groups = remember(available, installed, query, busy, AnimeExtensions.generation) {
        val result = mutableMapOf<ExtensionUiModel.Header, MutableList<VideoRow>>()
        val packages = installed.map { it.pkg }.toSet()
        val listings = available.groupBy { it.pkg }
        fun matches(name: String, pkg: String) = query.orEmpty().split(',').any {
            "$name $pkg video anime watch".contains(it.trim(), true)
        }
        installed.filter { matches(it.name, it.pkg) }.forEach { plugin ->
            val local = service.isPrivate(plugin)
            val trusted = service.trusted(plugin)
            val update = listings[plugin.pkg].orEmpty()
                .filter { it.isUpdateFor(plugin.code, plugin.signer) }
                .maxByOrNull { it.code }
            val heading = when {
                update != null -> MR.strings.ext_updates_pending
                !trusted -> MR.strings.ext_not_loaded
                else -> MR.strings.ext_installed
            }
            val current = plugin.info.versionName ?: plugin.code.toString()
            val version = update?.let { "$current → ${it.version.ifBlank { it.code.toString() }}" } ?: current
            val detail = if (trusted) "Trusted" else "Trust required"
            val working = plugin.pkg in busy
            result.getOrPut(ExtensionUiModel.Header.Resource(heading)) { mutableListOf() }
                .add(
                    VideoRow(
                        plugin.name,
                        plugin.pkg,
                        "Watch · $version · $detail",
                        when {
                            working -> "Working…"
                            update != null -> "Update"
                            trusted -> "Open"
                            else -> "Review"
                        },
                        browse = true,
                        openOnAction = update == null,
                        busy = working,
                        test = { testing = plugin },
                        remove = if (local) ({ removing = plugin }) else null,
                    ) {
                        if (update != null && local) {
                            change(plugin.pkg) { service.install(update, plugin) }
                        } else if (update != null) {
                            privateUpdate = plugin to update
                        }
                    },
                )
        }
        available.distinctBy { it.pkg }.filter { it.pkg !in packages && matches(it.name, it.pkg) }.forEach { apk ->
            val lang = apk.pkg.substringBeforeLast('.').substringAfterLast('.')
            val label = LocaleHelper.getSourceDisplayName(lang, context)
            val detail = if (apk.signer.isBlank()) "Unverified publisher" else apk.url.host
            val action = if (apk.pkg in busy) "Installing…" else "Install"
            result.getOrPut(ExtensionUiModel.Header.Text(label)) { mutableListOf() }
                .add(
                    VideoRow(apk.name, apk.pkg, "Watch · $detail", action, busy = apk.pkg in busy) {
                        change(apk.pkg) { service.install(apk) }
                    },
                )
        }
        result
    }
    return VideoRows(groups, loading, failures) { refreshCount++ }
}

@Composable
internal fun VideoExtensionItem(row: VideoRow) {
    val navigator = LocalNavigator.current
    val open: () -> Unit = { navigator.push(VideoSourceRoute(row.pkg)) }
    val primary = if (row.openOnAction) open else row.click
    BaseBrowseItem(
        modifier = Modifier.fillMaxWidth(),
        onClickItem = { if (!row.busy) (if (row.browse) open else row.click)() },
        icon = {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(MaterialSymbols.RoundedFilled.PlayArrow, "Watch", Modifier.size(22.dp))
                }
            }
        },
        action = {
            if (!row.browse) {
                FilledTonalButton(onClick = primary, enabled = !row.busy) { Text(row.action) }
            }
        },
    ) {
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(row.name, style = MaterialTheme.typography.titleMedium)
            Text(
                row.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (row.browse) {
                FlowRow {
                    FilledTonalButton(onClick = primary, enabled = !row.busy) { Text(row.action) }
                    row.test?.let { TextButton(onClick = it, enabled = !row.busy) { Text("Test") } }
                    row.remove?.let { remove ->
                        TextButton(onClick = remove, enabled = !row.busy) {
                            Text("Remove", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}
