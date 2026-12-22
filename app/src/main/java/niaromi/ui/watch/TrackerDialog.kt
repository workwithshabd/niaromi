package niaromi.ui.watch

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun TrackerDialog(title: AnimeTitle, progress: Int, close: () -> Unit) {
    val context = LocalContext.current
    val services = remember { context.animeTrackers().map { AnimeTracking(context, it) } }
    var selected by remember { mutableStateOf<AnimeTracking?>(null) }
    var query by remember { mutableStateOf(title.anime.title) }
    var results by remember { mutableStateOf(emptyList<AnimeMatch>()) }
    var candidate by remember { mutableStateOf<AnimeMatch?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                action()
            } catch (_: Exception) {
                coroutineContext.ensureActive()
                message = "Could not sync. Check your connection and tracker sign-in."
            } finally {
                busy = false
            }
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text("Tracking") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (services.isEmpty()) Text("Sign in to AniList or MyAnimeList under Settings → Tracking.")
            for (service in services) {
                val key = service.key(title.key)
                val id = service.linked(key)
                Text(service.tracker.name)
                if (id > 0) {
                    Text(service.label(key).orEmpty())
                    TextButton(enabled = !busy, onClick = {
                        run {
                            service.sync(key, id, progress)
                            message = "Synced with ${service.tracker.name}"
                        }
                    }) { Text("Sync progress") }
                    TextButton(enabled = !busy, onClick = {
                        service.unlink(key)
                        message = "Disconnected locally"
                    }) {
                        Text("Unlink")
                    }
                } else {
                    TextButton(enabled = !busy, onClick = {
                        selected = service
                        candidate = null
                        results = emptyList()
                    }) { Text("Link title") }
                }
            }
            selected?.let { service ->
                Text("Search ${service.tracker.name}")
                OutlinedTextField(query, {
                    query = it
                    candidate = null
                    results = emptyList()
                }, singleLine = true)
                TextButton(enabled = !busy && query.isNotBlank(), onClick = {
                    run {
                        candidate = null
                        results = service.search(query.trim())
                        if (results.isEmpty()) message = "No matching titles"
                    }
                }) { Text("Search") }
                val match = candidate
                if (match == null) {
                    results.forEach { item ->
                        TextButton(onClick = { candidate = item }) {
                            Text("${item.name} · ${item.total.takeIf { it > 0 } ?: "?"} episodes")
                        }
                    }
                } else {
                    Text(
                        "Link ${match.name} and sync watched episodes to ${service.tracker.name}? Local progress is $progress. Remote progress is ${match.progress}.",
                    )
                    TextButton(enabled = !busy, onClick = {
                        run {
                            service.sync(service.key(title.key), match.id, progress, true)
                            selected = null
                            message = "Linked to ${service.tracker.name}"
                        }
                    }) { Text("Link and sync") }
                    TextButton(enabled = !busy, onClick = { candidate = null }) { Text("Choose another") }
                }
            }
            if (busy) {
                Text("Connecting…")
            } else if (message.isNotEmpty()) {
                Text(message)
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Close") } })
}
