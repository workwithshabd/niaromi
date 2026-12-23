package niaromi.ui.watch

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import niaromi.icons.materialsymbols.MaterialSymbols
import niaromi.icons.materialsymbols.rounded.KeyboardArrowDown
import niaromi.icons.materialsymbols.rounded.MobileRotate
import niaromi.icons.materialsymbols.rounded.Settings
import niaromi.icons.materialsymbols.roundedfilled.Pause
import niaromi.icons.materialsymbols.roundedfilled.PlayArrow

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
private val Glass = Color(0x8020232D)

@Composable
internal fun PlayerOverlay(
    hud: PlayerHud,
    title: String,
    quality: String?,
    chooseQuality: () -> Unit,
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
    var jump by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(hud.visible, hud.interaction, hud.playing, scrub, hud.waiting) {
        if (hud.visible && hud.playing && scrub == null && !hud.waiting) {
            delay(3500)
            hud.visible = false
        }
    }
    LaunchedEffect(jump, hud.interaction) {
        delay(650)
        jump = null
    }
    fun skip(delta: Int) {
        seek((hud.seconds + delta).coerceIn(0, hud.duration.coerceAtLeast(0)))
        hud.interaction++
        jump = if (delta > 0) "+10 s" else "−10 s"
    }
    MaterialTheme(colorScheme = darkColorScheme(primary = Ice)) {
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures(
                    onTap = { if (hud.visible) hud.visible = false else hud.show() },
                    onDoubleTap = { if (hud.duration > 0) skip(if (it.x < size.width / 2) -10 else 10) },
                )
            },
        ) {
            AnimatedVisibility(hud.visible, enter = fadeIn(), exit = fadeOut()) {
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            listOf(Color(0xE0080910), Color(0x44080910), Color(0x33080910), Color(0xED080910)),
                        ),
                    ).windowInsetsPadding(WindowInsets.displayCutout).padding(horizontal = 22.dp, vertical = 8.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = close) {
                            Icon(
                                MaterialSymbols.Rounded.KeyboardArrowDown,
                                "Close player",
                                Modifier.size(30.dp),
                                Color.White,
                            )
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(
                                title.substringBefore(" · "),
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (" · " in title) {
                                Text(
                                    title.substringAfter(" · "),
                                    color = Color(0xFFD3D6E1),
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (!quality.isNullOrBlank()) {
                            Text(
                                quality,
                                Modifier.clickable(onClick = chooseQuality).padding(10.dp),
                                color = Ice,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.End,
                            )
                        }
                        IconButton(onClick = {
                            hud.show()
                            settings()
                        }) {
                            Icon(MaterialSymbols.Rounded.Settings, "Playback settings", tint = Color.White)
                        }
                    }
                    if (!hud.waiting) {
                        Row(
                            Modifier.align(Alignment.Center),
                            horizontalArrangement = Arrangement.spacedBy(28.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PlayerPill("−10 s") { skip(-10) }
                            IconButton(
                                onClick = {
                                    toggle()
                                    hud.show()
                                },
                                modifier = Modifier.size(68.dp).background(Ice, CircleShape),
                            ) {
                                val icon = if (hud.playing) {
                                    MaterialSymbols.RoundedFilled.Pause
                                } else {
                                    MaterialSymbols.RoundedFilled.PlayArrow
                                }
                                Icon(
                                    icon,
                                    if (hud.playing) "Pause" else "Play",
                                    Modifier.size(34.dp),
                                    Color(0xFF10221E),
                                )
                            }
                            PlayerPill("+10 s") { skip(10) }
                        }
                    }
                    Column(Modifier.align(Alignment.BottomCenter)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                playerTime(scrub?.toInt() ?: hud.seconds),
                                color = Ice,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text("/  " + playerTime(hud.duration), color = Color.LightGray, fontSize = 13.sp)
                            Spacer(Modifier.weight(1f))
                            PlayerPill("Audio") {
                                hud.show()
                                audio()
                            }
                            PlayerPill("Subtitles") {
                                hud.show()
                                captions()
                            }
                            IconButton(onClick = {
                                hud.show()
                                rotate()
                            }) {
                                Icon(MaterialSymbols.Rounded.MobileRotate, "Rotate screen", tint = Color.White)
                            }
                        }
                        Box(contentAlignment = Alignment.CenterStart) {
                            val end = hud.duration.coerceAtLeast(1).toFloat()
                            val buffered = (hud.buffered / end).coerceIn(0f, 1f)
                            Box(Modifier.fillMaxWidth(buffered).height(4.dp).background(Color(0x60FFFFFF)))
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
                                modifier = Modifier.fillMaxWidth().height(40.dp),
                                colors = SliderDefaults.colors(
                                    thumbColor = Ice,
                                    activeTrackColor = Ice,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                                ),
                            )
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
                        PlayerPill("Reconnect", reconnect)
                    } else {
                        Text(
                            if (hud.duration >
                                0
                            ) {
                                "Buffering…"
                            } else {
                                "Connecting…"
                            },
                            color = Color.White,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
            jump?.let {
                val bubble = Modifier.align(Alignment.Center).background(Glass, CircleShape)
                Text(it, bubble.padding(12.dp), color = Color.White)
            }
        }
    }
}

@Composable
private fun PlayerPill(label: String, action: () -> Unit) {
    Box(
        Modifier.height(44.dp).background(Glass, CircleShape).clickable(onClick = action).padding(horizontal = 17.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
    }
}
