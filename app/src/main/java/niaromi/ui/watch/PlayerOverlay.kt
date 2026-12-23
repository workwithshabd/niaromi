package niaromi.ui.watch

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import niaromi.icons.materialsymbols.MaterialSymbols
import niaromi.icons.materialsymbols.rounded.Check
import niaromi.icons.materialsymbols.rounded.Close
import niaromi.icons.materialsymbols.rounded.Crop
import niaromi.icons.materialsymbols.rounded.Download
import niaromi.icons.materialsymbols.rounded.FormatListNumbered
import niaromi.icons.materialsymbols.rounded.MobileRotate
import niaromi.icons.materialsymbols.rounded.Settings
import niaromi.icons.materialsymbols.roundedfilled.Pause
import niaromi.icons.materialsymbols.roundedfilled.PlayArrow
import kotlin.math.roundToInt

internal sealed interface PlayerSheet {
    data class Choices(
        val title: String,
        val options: List<String>,
        val selectedIndex: Int = -1,
        val onSelect: (Int) -> Unit,
    ) : PlayerSheet

    data class Episodes(
        val title: String,
        val seasons: List<Pair<String, Boolean>>,
        val episodes: List<Pair<String, Boolean>>,
        val loading: Boolean = false,
        val error: String? = null,
        val onSeasonSelect: (Int) -> Unit,
        val onEpisodeSelect: (Int) -> Unit,
    ) : PlayerSheet
}

internal class PlayerHud {
    var visible by mutableStateOf(true)
    var playing by mutableStateOf(true)
    var waiting by mutableStateOf(true)
    var retry by mutableStateOf(false)
    var seconds by mutableIntStateOf(0)
    var duration by mutableIntStateOf(0)
    var buffered by mutableIntStateOf(0)
    var interaction by mutableIntStateOf(0)
    fun show() {
        visible = true
        interaction++
    }
}

internal fun playerTime(s: Int): String {
    val prefix = if (s >= 3600) "${s / 3600}:" else ""
    return prefix + (s / 60 % 60).toString().padStart(2, '0') + ":" + (s % 60).toString().padStart(2, '0')
}

private val Ice = Color(0xFFB6E8D9)
private val SurfacePill = Color(0x991C1F26)
private val PillBorder = Color(0x2EFFFFFF)

@Composable
internal fun PlayerOverlay(
    hud: PlayerHud,
    title: String,
    quality: String?,
    fitLabel: String,
    zoomLevel: Float,
    volume: Float,
    canDownload: Boolean,
    isDownloading: Boolean = false,
    hasEpisodes: Boolean = false,
    sheet: PlayerSheet? = null,
    onDismissSheet: () -> Unit = {},
    chooseQuality: () -> Unit,
    cycleFit: () -> Unit,
    onZoomChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onDownload: () -> Unit,
    onEpisodes: () -> Unit = {},
    close: () -> Unit,
    toggle: () -> Unit,
    seek: (Int) -> Unit,
    audio: () -> Unit,
    captions: () -> Unit,
    settings: () -> Unit,
    reconnect: () -> Unit,
    rotate: () -> Unit = {},
) {
    var scrub by remember { mutableStateOf<Float?>(null) }
    var bubble by remember { mutableStateOf<String?>(null) }
    var currentZoom by remember(zoomLevel) { mutableFloatStateOf(zoomLevel) }
    LaunchedEffect(hud.visible, hud.interaction, hud.playing, scrub, hud.waiting) {
        if (hud.visible && hud.playing && scrub == null && !hud.waiting) {
            delay(3500)
            hud.visible = false
        }
    }
    LaunchedEffect(bubble, hud.interaction) {
        if (bubble != null) {
            delay(750)
            bubble = null
        }
    }
    fun skip(delta: Int) {
        seek((hud.seconds + delta).coerceIn(0, hud.duration.coerceAtLeast(0)))
        hud.interaction++
        bubble = if (delta > 0) "+10 s" else "−10 s"
    }
    val seriesName = title.substringBefore(" · ")
    val episodeName = title.substringAfter(" · ", missingDelimiterValue = "")

    MaterialTheme(colorScheme = darkColorScheme(primary = Ice)) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var pinched = false
                        do {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } >= 2) {
                                val zoom = event.calculateZoom()
                                if (zoom != 1f) {
                                    pinched = true
                                    val next = (currentZoom + (zoom - 1f) * 1.4f).coerceIn(0f, 1f)
                                    currentZoom = next
                                    onZoomChange(next)
                                    bubble = when {
                                        next <= 0.03f -> "Fit"
                                        next >= 0.97f -> "Fill"
                                        else -> "Zoom ${(next * 100).roundToInt()}%"
                                    }
                                    hud.interaction++
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed } && pinched)
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { if (hud.visible) hud.visible = false else hud.show() },
                        onDoubleTap = { if (hud.duration > 0) skip(if (it.x < size.width / 2) -10 else 10) },
                    )
                },
        ) {
            AnimatedVisibility(hud.visible, enter = fadeIn(), exit = fadeOut()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xD9090B10), Color(0x33090B10), Color(0x22090B10), Color(0xE8090B10)),
                            ),
                        )
                        .windowInsetsPadding(WindowInsets.displayCutout)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                ) {
                    // Top bar matching Material 3 layout: Close + utility group on left, Volume pill on right
                    Row(
                        Modifier.fillMaxWidth().align(Alignment.TopCenter),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(SurfacePill)
                                .border(1.dp, PillBorder, CircleShape)
                                .clickable(onClick = close),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(MaterialSymbols.Rounded.Close, "Close player", Modifier.size(22.dp), Color.White)
                        }
                        Row(
                            Modifier
                                .height(42.dp)
                                .clip(CircleShape)
                                .background(SurfacePill)
                                .border(1.dp, PillBorder, CircleShape)
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = {
                                    hud.show()
                                    rotate()
                                },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    MaterialSymbols.Rounded.MobileRotate,
                                    "Rotate screen",
                                    Modifier.size(20.dp),
                                    Color.White,
                                )
                            }
                            IconButton(
                                onClick = {
                                    hud.show()
                                    cycleFit()
                                    bubble = fitLabel
                                },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    MaterialSymbols.Rounded.Crop,
                                    "Video fit: $fitLabel",
                                    Modifier.size(20.dp),
                                    Color.White,
                                )
                            }
                            if (canDownload) {
                                IconButton(
                                    onClick = {
                                        hud.show()
                                        onDownload()
                                    },
                                    modifier = Modifier.size(38.dp),
                                ) {
                                    Icon(
                                        if (isDownloading) {
                                            MaterialSymbols.Rounded.Close
                                        } else {
                                            MaterialSymbols.Rounded.Download
                                        },
                                        if (isDownloading) "Cancel download" else "Save offline",
                                        Modifier.size(20.dp),
                                        if (isDownloading) Ice else Color.White,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        Row(
                            Modifier
                                .height(42.dp)
                                .clip(CircleShape)
                                .background(SurfacePill)
                                .border(1.dp, PillBorder, CircleShape)
                                .padding(start = 12.dp, end = if (hasEpisodes) 4.dp else 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Slider(
                                value = volume.coerceIn(0f, 1f),
                                onValueChange = {
                                    onVolumeChange(it)
                                    hud.interaction++
                                },
                                modifier = Modifier.width(96.dp).height(28.dp),
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = Color.White,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                                ),
                            )
                            SpeakerIcon(volume = volume, modifier = Modifier.size(18.dp))
                            if (hasEpisodes) {
                                Box(
                                    Modifier
                                        .width(1.dp)
                                        .height(18.dp)
                                        .background(Color.White.copy(alpha = 0.22f)),
                                )
                                IconButton(
                                    onClick = {
                                        hud.show()
                                        onEpisodes()
                                    },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        MaterialSymbols.Rounded.FormatListNumbered,
                                        "Episodes and seasons",
                                        Modifier.size(20.dp),
                                        Color.White,
                                    )
                                }
                            }
                        }
                    }

                    // Center transport controls: -10, Play/Pause, +10
                    if (!hud.waiting) {
                        Row(
                            Modifier.align(Alignment.Center),
                            horizontalArrangement = Arrangement.spacedBy(26.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircleControl(label = "−10", size = 56.dp, onClick = { skip(-10) })
                            Box(
                                Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(SurfacePill)
                                    .border(1.dp, PillBorder, CircleShape)
                                    .clickable {
                                        toggle()
                                        hud.show()
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                val icon = if (hud.playing) {
                                    MaterialSymbols.RoundedFilled.Pause
                                } else {
                                    MaterialSymbols.RoundedFilled.PlayArrow
                                }
                                Icon(
                                    icon,
                                    if (hud.playing) "Pause" else "Play",
                                    Modifier.size(38.dp),
                                    Color.White,
                                )
                            }
                            CircleControl(label = "+10", size = 56.dp, onClick = { skip(10) })
                        }
                    }

                    // Bottom area: Title + right action pill above scrubber, compact pills below
                    Column(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                if (episodeName.isNotBlank()) {
                                    Text(
                                        episodeName,
                                        color = Color(0xFFD3D6E1),
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    seriesName,
                                    color = Color.White,
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(
                                Modifier
                                    .height(42.dp)
                                    .clip(CircleShape)
                                    .background(SurfacePill)
                                    .border(1.dp, PillBorder, CircleShape)
                                    .padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                PillTextAction("CC") {
                                    hud.show()
                                    captions()
                                }
                                PillTextAction("Audio") {
                                    hud.show()
                                    audio()
                                }
                                IconButton(
                                    onClick = {
                                        hud.show()
                                        settings()
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        MaterialSymbols.Rounded.Settings,
                                        "Playback settings",
                                        Modifier.size(20.dp),
                                        Color.White,
                                    )
                                }
                            }
                        }

                        Box(contentAlignment = Alignment.CenterStart) {
                            val end = hud.duration.coerceAtLeast(1).toFloat()
                            val buffered = (hud.buffered / end).coerceIn(0f, 1f)
                            Box(
                                Modifier
                                    .fillMaxWidth(buffered)
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(Color(0x55FFFFFF)),
                            )
                            Slider(
                                value = (scrub ?: hud.seconds.toFloat()).coerceIn(0f, end),
                                onValueChange = { scrub = it },
                                valueRange = 0f..end,
                                enabled = hud.duration > 0,
                                onValueChangeFinished = {
                                    scrub?.let { seek(it.toInt()) }
                                    scrub = null
                                    hud.show()
                                },
                                modifier = Modifier.fillMaxWidth().height(34.dp),
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = Color.White,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.22f),
                                ),
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BottomPill(
                                "${playerTime(scrub?.toInt() ?: hud.seconds)} / ${playerTime(hud.duration)}",
                                onClick = { hud.show() },
                            )
                            if (!quality.isNullOrBlank()) {
                                BottomPill(quality, onClick = chooseQuality, accent = true)
                            }
                            BottomPill(fitLabel, onClick = {
                                hud.show()
                                cycleFit()
                                bubble = fitLabel
                            })
                        }
                    }
                }
            }

            if (hud.waiting) {
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(Modifier.size(36.dp), color = Ice, strokeWidth = 3.dp)
                    Spacer(Modifier.height(8.dp))
                    if (hud.retry) {
                        BottomPill("Reconnect", reconnect, accent = true)
                    } else {
                        Text(
                            if (hud.duration > 0) "Buffering…" else "Connecting…",
                            color = Color.White,
                            fontSize = 13.sp,
                        )
                    }
                }
            }

            bubble?.let {
                Text(
                    it,
                    Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(24.dp))
                        .background(SurfacePill)
                        .border(1.dp, PillBorder, RoundedCornerShape(24.dp))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            BackHandler(enabled = sheet != null) { onDismissSheet() }

            AnimatedVisibility(
                visible = sheet != null,
                enter = fadeIn() + scaleIn(initialScale = 0.94f),
                exit = fadeOut() + scaleOut(targetScale = 0.94f),
                modifier = Modifier.fillMaxSize(),
            ) {
                sheet?.let { activeSheet ->
                    PlayerSheetDialog(sheet = activeSheet, onDismiss = onDismissSheet)
                }
            }
        }
    }
}

@Composable
private fun PlayerSheetDialog(
    sheet: PlayerSheet,
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .windowInsetsPadding(WindowInsets.displayCutout)
            .padding(horizontal = 24.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 300.dp, max = 460.dp)
                .fillMaxWidth(0.76f)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xF012151E))
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(24.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(vertical = 12.dp),
        ) {
            val headerTitle = when (sheet) {
                is PlayerSheet.Choices -> sheet.title
                is PlayerSheet.Episodes -> sheet.title
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = headerTitle,
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                    Icon(MaterialSymbols.Rounded.Close, "Close", Modifier.size(18.dp), Color.White.copy(alpha = 0.85f))
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.08f)),
            )
            when (sheet) {
                is PlayerSheet.Choices -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(0.72f)
                            .padding(vertical = 6.dp),
                    ) {
                        itemsIndexed(sheet.options) { index, label ->
                            val selected = index == sheet.selectedIndex
                            PlayerSheetRow(
                                label = label,
                                selected = selected,
                                onClick = { sheet.onSelect(index) },
                            )
                        }
                    }
                }
                is PlayerSheet.Episodes -> {
                    if (sheet.seasons.size > 1) {
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(sheet.seasons) { index, (label, selected) ->
                                val bg = if (selected) Ice else Color.White.copy(alpha = 0.08f)
                                val fg = if (selected) Color(0xFF0A1412) else Color.White
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(bg)
                                        .border(
                                            1.dp,
                                            if (selected) Ice else Color.White.copy(alpha = 0.14f),
                                            CircleShape,
                                        )
                                        .clickable(enabled = !sheet.loading) {
                                            if (!selected) sheet.onSeasonSelect(index)
                                        }
                                        .padding(horizontal = 14.dp, vertical = 7.dp),
                                ) {
                                    Text(
                                        text = label,
                                        color = fg,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                    when {
                        sheet.loading -> {
                            Box(
                                Modifier.fillMaxWidth().padding(vertical = 28.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(color = Ice, strokeWidth = 2.5.dp)
                            }
                        }
                        sheet.error != null -> {
                            Text(
                                text = sheet.error,
                                color = Color(0xFFFFB4AB),
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                            )
                        }
                        else -> {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .fillMaxHeight(0.68f)
                                    .padding(vertical = 4.dp),
                            ) {
                                itemsIndexed(sheet.episodes) { index, (label, current) ->
                                    PlayerSheetRow(
                                        label = label,
                                        selected = current,
                                        onClick = { sheet.onEpisodeSelect(index) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerSheetRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) Ice.copy(alpha = 0.16f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            color = if (selected) Ice else Color.White,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Check,
                contentDescription = null,
                tint = Ice,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun CircleControl(label: String, size: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(SurfacePill)
            .border(1.dp, PillBorder, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PillTextAction(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .height(32.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun BottomPill(label: String, onClick: () -> Unit, accent: Boolean = false) {
    Box(
        Modifier
            .height(34.dp)
            .clip(CircleShape)
            .background(SurfacePill)
            .border(1.dp, PillBorder, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 12.sp,
            color = if (accent) Ice else Color.White,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SpeakerIcon(volume: Float, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val speaker = Path().apply {
            moveTo(w * 0.10f, h * 0.36f)
            lineTo(w * 0.30f, h * 0.36f)
            lineTo(w * 0.54f, h * 0.16f)
            lineTo(w * 0.54f, h * 0.84f)
            lineTo(w * 0.30f, h * 0.64f)
            lineTo(w * 0.10f, h * 0.64f)
            close()
        }
        drawPath(speaker, Color.White)
        if (volume > 0.05f) {
            drawArc(
                color = Color.White,
                startAngle = -55f,
                sweepAngle = 110f,
                useCenter = false,
                topLeft = Offset(w * 0.44f, h * 0.28f),
                size = androidx.compose.ui.geometry.Size(w * 0.28f, h * 0.44f),
                style = Stroke(width = w * 0.09f, cap = StrokeCap.Round),
            )
        }
        if (volume > 0.55f) {
            drawArc(
                color = Color.White,
                startAngle = -55f,
                sweepAngle = 110f,
                useCenter = false,
                topLeft = Offset(w * 0.36f, h * 0.14f),
                size = androidx.compose.ui.geometry.Size(w * 0.56f, h * 0.72f),
                style = Stroke(width = w * 0.09f, cap = StrokeCap.Round),
            )
        }
    }
}
