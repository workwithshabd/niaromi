package niaromi.presentation.browse

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.animesource.AnimeSource
import kotlinx.coroutines.launch
import niaromi.BuildConfig
import niaromi.app.di.appGraph
import niaromi.ui.watch.AnimeExtensions
import niaromi.ui.watch.AnimePlugin
import niaromi.ui.watch.CheckOutcome
import niaromi.ui.watch.CheckStage
import niaromi.ui.watch.VideoCheck
import niaromi.ui.watch.legacy
import niaromi.ui.watch.testVideoSource
import niaromi.ui.watch.videoCheck
import niaromi.ui.watch.videoReport
import niaromi.util.system.copyToClipboard

@Composable
internal fun VideoHealthDialog(plugin: AnimePlugin, service: AnimeExtensions, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val results = remember { mutableStateListOf<VideoCheck>() }
    var sources by remember { mutableStateOf(emptyList<AnimeSource>()) }
    var selected by remember { mutableStateOf<AnimeSource?>(null) }
    var expanded by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(plugin) {
        val trusted = service.trusted(plugin)
        results.add(VideoCheck(CheckStage.Trust, if (trusted) CheckOutcome.Ok else CheckOutcome.Trust))
        if (trusted) {
            sources = videoCheck(CheckStage.Load, { results.add(it) }) { service.sources(plugin) }.orEmpty()
            selected = sources.firstOrNull()
        }
        running = false
    }

    fun report() = videoReport(
        BuildConfig.VERSION_NAME,
        Build.VERSION.SDK_INT,
        Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
        plugin.code,
        results,
    )

    fun resetTests() {
        results.removeAll { it.stage != CheckStage.Trust && it.stage != CheckStage.Load }
    }

    AlertDialog(
        onDismissRequest = close,
        title = { Text("Test extension") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(plugin.name, style = MaterialTheme.typography.titleMedium)
                selected?.let { source ->
                    if (sources.size > 1) {
                        TextButton(onClick = { expanded = true }, enabled = !running) {
                            Text("${source.name} · ${source.lang} ▾")
                        }
                        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                            sources.forEach { option ->
                                DropdownMenuItem(text = { Text("${option.name} · ${option.lang}") }, onClick = {
                                    selected = option
                                    expanded = false
                                    resetTests()
                                })
                            }
                        }
                    }
                    val prefs = context.appGraph.sourcePreferences
                    if (source.id.toString() in prefs.disabledSources.get() ||
                        (source.lang != "all" && source.lang !in prefs.enabledLanguages.get())
                    ) {
                        Text(
                            "Hidden in Explore by your source or language filters.",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = {
                            query = it
                            resetTests()
                        },
                        enabled = !running,
                        singleLine = true,
                        label = { Text("Search title (optional)") },
                    )
                    Text("Checks the first result and up to five stream links without starting playback.")
                    FilledTonalButton(
                        enabled = !running,
                        onClick = {
                            resetTests()
                            running = true
                            scope.launch {
                                try {
                                    testVideoSource(
                                        source,
                                        plugin.legacy,
                                        query,
                                        context.appGraph.networkHelper.client,
                                    ) {
                                        results.add(it)
                                    }
                                } finally {
                                    running = false
                                }
                            }
                        },
                    ) { Text(if (running) "Testing…" else "Run checks") }
                }
                if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                results.forEach { check ->
                    Column {
                        Text(check.title, style = MaterialTheme.typography.labelLarge)
                        Text(
                            check.summary,
                            color = if (check.outcome == CheckOutcome.Ok) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                        )
                    }
                }
                if (!running) {
                    Text("Reports omit titles, links, account details and request headers.")
                    FlowRow {
                        TextButton(onClick = { context.copyToClipboard("Extension diagnostics", report()) }) {
                            Text("Copy report")
                        }
                        TextButton(onClick = {
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, report())
                            context.startActivity(Intent.createChooser(send, "Share diagnostics"))
                        }) { Text("Share") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(if (running) "Cancel" else "Done") } },
    )
}
