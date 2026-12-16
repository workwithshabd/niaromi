package niaromi.presentation.manga.components

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import niaromi.R
import niaromi.app.di.appGraph
import niaromi.domain.manga.model.asMangaCover
import niaromi.presentation.util.rememberResourceBitmapPainter
import niaromi.domain.manga.model.MangaCover as CoverData

enum class MangaCover(val ratio: Float) {
    Square(1f / 1f),
    Book(2f / 3f),
    ;

    @Composable
    operator fun invoke(
        data: Any?,
        modifier: Modifier = Modifier,
        contentDescription: String = "",
        shape: Shape = MaterialTheme.shapes.extraSmall,
        onClick: (() -> Unit)? = null,
        onError: (() -> Unit)? = null,
        contentScale: ContentScale = ContentScale.Crop,
        animateCover: Boolean = true,
        applyAspectRatio: Boolean = true,
    ) {
        val cover = data as? CoverData
        val context = LocalContext.current
        var failed by remember(cover) { mutableStateOf(false) }
        var recovered by remember(cover) { mutableStateOf<CoverData?>(null) }

        if (failed && cover != null) {
            LaunchedEffect(cover) {
                val graph = context.appGraph
                if (graph.sourceManager.get(cover.sourceId) is HttpSource) {
                    recovered = coverRecoverySlots.withPermit {
                        val manga = graph.getManga.await(cover.mangaId) ?: return@withPermit null
                        val current = manga.asMangaCover()
                        if (current != cover && !current.url.isNullOrBlank()) {
                            current
                        } else if (shouldRecoverCover(cover.mangaId)) {
                            graph.updateMangaFromRemote(manga, fetchDetails = true, manualFetch = true)
                                .getOrNull()?.manga?.asMangaCover()
                        } else {
                            null
                        }
                    }
                }
            }
        }

        val image = recovered ?: data
        val model = if (animateCover || image == null) {
            image
        } else {
            remember(context, image) {
                ImageRequest.Builder(context)
                    .data(image)
                    .interceptorCoroutineContext(kotlinx.coroutines.Dispatchers.IO)
                    .precision(Precision.INEXACT)
                    .crossfade(false)
                    .build()
            }
        }
        val errorPainter = if (failed || data == null) {
            rememberResourceBitmapPainter(id = R.drawable.cover_error)
        } else {
            null
        }
        AsyncImage(
            model = model,
            placeholder = CoverPlaceholderPainter,
            error = errorPainter,
            contentDescription = contentDescription,
            modifier = modifier
                .then(if (applyAspectRatio) Modifier.aspectRatio(ratio) else Modifier)
                .then(if (shape == androidx.compose.ui.graphics.RectangleShape) Modifier else Modifier.clip(shape))
                .then(
                    if (onClick != null) {
                        Modifier.clickable(
                            role = Role.Button,
                            onClick = onClick,
                        )
                    } else {
                        Modifier
                    },
                ),
            fallback = errorPainter,
            onError = {
                failed = true
                onError?.invoke()
            },
            contentScale = contentScale,
        )
    }
}

private val CoverPlaceholderPainter = ColorPainter(Color(0x1F888888))

private val coverRecoverySlots = Semaphore(2)
private val recentCoverRecoveries = LinkedHashMap<Long, Long>()

private fun shouldRecoverCover(id: Long): Boolean {
    val now = SystemClock.elapsedRealtime()
    recentCoverRecoveries.entries.removeAll { now - it.value >= 300_000L }
    if (id in recentCoverRecoveries) return false
    recentCoverRecoveries[id] = now
    return true
}
