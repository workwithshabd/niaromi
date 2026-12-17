package niaromi.presentation.more.settings.widget

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import niaromi.app.di.appGraph
import niaromi.data.library.LibraryUpdateWorker
import niaromi.icons.materialsymbols.MaterialSymbols
import niaromi.icons.materialsymbols.rounded.Sync
import niaromi.presentation.core.util.collectAsState
import niaromi.presentation.util.relativeTimeSpanString
import niaromi.util.system.workManager

@Composable
internal fun LibraryUpdateProgressWidget(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val libraryPreferences = remember { context.appGraph.libraryPreferences }
    val progressState by LibraryUpdateWorker.progressState.collectAsState()
    val lastUpdated by libraryPreferences.lastUpdatedTimestamp.collectAsState()
    val colors = MaterialTheme.colorScheme

    val subtitle = when {
        progressState.isRunning && progressState.isPreparing -> "Scanning latest update feeds…"
        progressState.isRunning && !progressState.currentTitle.isNullOrBlank() ->
            "Checking ${progressState.currentTitle}"
        progressState.isRunning -> "Checking for updates…"
        lastUpdated > 0L -> "Last checked ${relativeTimeSpanString(lastUpdated)}"
        else -> "Not checked yet"
    }

    val total = progressState.total
    val completed = progressState.completed.coerceIn(0, total.coerceAtLeast(0))
    val percent = when {
        progressState.isPreparing -> null
        total > 0 -> (completed * 100 / total).coerceIn(0, 100)
        !progressState.isRunning && lastUpdated > 0L -> 100
        else -> 0
    }

    val countText = when {
        progressState.isPreparing -> "Preparing…"
        total > 0 -> "$completed / $total titles"
        !progressState.isRunning && lastUpdated > 0L -> "Up to date"
        else -> "Idle"
    }

    val percentText = buildString {
        if (percent != null) {
            append("$percent%")
        }
        if (progressState.newChaptersCount > 0) {
            if (isNotEmpty()) append(" · ")
            append("${progressState.newChaptersCount} new")
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(colors.secondaryContainer, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Sync,
                    contentDescription = null,
                    tint = colors.onSecondaryContainer,
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Library update",
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = {
                    scope.launch {
                        if (progressState.isRunning) {
                            LibraryUpdateWorker.stop(context)
                        } else {
                            LibraryUpdateWorker.startNow(context.workManager)
                        }
                    }
                },
            ) {
                Text(if (progressState.isRunning) "Stop" else "Update")
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        val barModifier = Modifier
            .fillMaxWidth()
            .padding(start = 56.dp)
            .height(5.dp)
            .clip(CircleShape)
        if (progressState.isRunning && (progressState.isPreparing || total == 0)) {
            LinearProgressIndicator(modifier = barModifier)
        } else {
            val fraction = when {
                total > 0 -> (completed.toFloat() / total).coerceIn(0f, 1f)
                !progressState.isRunning && lastUpdated > 0L -> 1f
                else -> 0f
            }
            LinearProgressIndicator(
                progress = { fraction },
                modifier = barModifier,
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 56.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = countText,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
            if (percentText.isNotEmpty()) {
                Text(
                    text = percentText,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}
