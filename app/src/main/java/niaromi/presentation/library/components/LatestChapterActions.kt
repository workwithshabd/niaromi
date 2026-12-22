package niaromi.presentation.library.components

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import niaromi.app.di.appGraph
import niaromi.domain.manga.model.Manga
import niaromi.icons.materialsymbols.MaterialSymbols
import niaromi.icons.materialsymbols.rounded.Book
import niaromi.icons.materialsymbols.roundedfilled.PlayArrow
import niaromi.presentation.core.i18n.stringResource
import niaromi.presentation.core.util.collectAsState
import niaromi.source.local.LocalSource
import niaromi.ui.reader.ReaderActivity
import niaromi.ui.updates.HomeUpdate
import niaromi.ui.updates.UpdatesItem
import niaromi.util.chapter.chapterToContinue
import niaromi.util.system.toast
import tachiyomi.i18n.MR

private val BadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

@Stable
class ResumeReadingHandler(
    private val context: Context,
    private val scope: CoroutineScope,
    private val unavailableMessage: String,
    val resumeActionPrefix: String,
    val bookPainter: Painter,
    val buttonColor: Color,
    val iconColorFilter: ColorFilter,
) {
    fun resume(mangaId: Long, mangaTitle: String, sourceId: Long) {
        scope.launch {
            val chapter = withContext(Dispatchers.IO) {
                val graph = context.appGraph
                val offline = graph.basePreferences.downloadedOnly.get() && sourceId != LocalSource.ID
                graph.getChaptersByMangaId.await(mangaId, applyScanlatorFilter = true)
                    .filter {
                        !offline || graph.downloadManager.isChapterDownloaded(
                            it.name,
                            it.scanlator,
                            it.url,
                            mangaTitle,
                            sourceId,
                        )
                    }
                    .chapterToContinue(graph.getHistory.await(mangaId))
            }
            if (chapter == null) {
                context.toast(unavailableMessage)
            } else {
                context.startActivity(ReaderActivity.newIntent(context, mangaId, chapter.id))
            }
        }
    }
}

@Composable
fun rememberResumeReadingHandler(): ResumeReadingHandler {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val unavailableMessage = stringResource(MR.strings.no_chapters_error)
    val resumePrefix = stringResource(MR.strings.action_resume)
    val bookPainter = rememberVectorPainter(MaterialSymbols.Rounded.Book)
    val buttonColor = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val iconColorFilter = remember(onPrimary) { ColorFilter.tint(onPrimary) }
    return remember(context, scope, unavailableMessage, resumePrefix, bookPainter, buttonColor, iconColorFilter) {
        ResumeReadingHandler(
            context,
            scope,
            unavailableMessage,
            resumePrefix,
            bookPainter,
            buttonColor,
            iconColorFilter,
        )
    }
}

@Composable
internal fun BoxScope.LatestChapterActions(
    chapters: List<UpdatesItem>,
    selectionMode: Boolean = false,
    showUpdatesCount: Boolean? = null,
    handler: ResumeReadingHandler? = null,
) {
    val first = chapters.first()
    LatestChapterActions(
        HomeUpdate(first.update, chapters.size, first.totalChapters, first.totalUnread),
        selectionMode,
        showUpdatesCount,
        handler,
    )
}

@Composable
internal fun BoxScope.LatestChapterActions(
    first: HomeUpdate,
    selectionMode: Boolean = false,
    showUpdatesCount: Boolean? = null,
    handler: ResumeReadingHandler? = null,
    unreadBg: Color = MaterialTheme.colorScheme.tertiary,
    unreadFg: Color = MaterialTheme.colorScheme.onTertiary,
    fontSize: TextUnit = MaterialTheme.typography.bodySmall.fontSize,
) {
    val title = first.update
    val showUpdates = showUpdatesCount
        ?: LocalContext.current.appGraph.libraryPreferences.newShowUpdatesCount.collectAsState().value
    ChapterCounts(
        total = first.totalChapters,
        unread = first.totalUnread,
        updated = first.count.takeIf { showUpdates },
        unreadBg = unreadBg,
        unreadFg = unreadFg,
        fontSize = fontSize,
    )
    if (!selectionMode) {
        ResumeReadingButton(
            mangaId = title.mangaId,
            mangaTitle = title.mangaTitle,
            sourceId = title.sourceId,
            modifier = Modifier.align(Alignment.BottomEnd),
            handler = handler ?: rememberResumeReadingHandler(),
        )
    }
}

@Composable
internal fun BoxScope.ChapterCounts(
    total: Long?,
    unread: Long?,
    updated: Int? = null,
    unreadBg: Color = MaterialTheme.colorScheme.tertiary,
    unreadFg: Color = MaterialTheme.colorScheme.onTertiary,
    fontSize: TextUnit = MaterialTheme.typography.bodySmall.fontSize,
    episodes: Boolean = false,
) {
    val unit = if (episodes) "episodes" else "chapters"
    if (total == null && unread == null && updated == null) return
    val unreadBgArgb = unreadBg.toArgb()
    val unreadFgArgb = unreadFg.toArgb()
    Canvas(
        Modifier.matchParentSize().semantics {
            contentDescription = buildString {
                total?.let { append(it).append(" total $unit") }
                updated?.let {
                    if (isNotEmpty()) append(", ")
                    append(it).append(" updated $unit")
                }
                unread?.let {
                    if (isNotEmpty()) append(", ")
                    append(it).append(" ${if (episodes) "unwatched" else "unread"} $unit")
                }
            }
        },
    ) {
        val canvas = drawContext.canvas.nativeCanvas
        val right = size.width - 4.dp.toPx()
        val radius = 4.dp.toPx()
        val pad = 3.dp.toPx()
        var top = 4.dp.toPx()
        BadgePaint.textSize = fontSize.toPx()
        val height = BadgePaint.descent() - BadgePaint.ascent() + 2.dp.toPx()
        fun badge(value: String, backgroundArgb: Int, foregroundArgb: Int) {
            val left = right - BadgePaint.measureText(value) - 2 * pad
            BadgePaint.color = backgroundArgb
            canvas.drawRoundRect(left, top, right, top + height, radius, radius, BadgePaint)
            BadgePaint.color = foregroundArgb
            canvas.drawText(value, left + pad, top + 1.dp.toPx() - BadgePaint.ascent(), BadgePaint)
            top += height + 2.dp.toPx()
        }
        total?.let { badge(it.toString(), 0xE6222630.toInt(), android.graphics.Color.WHITE) }
        updated?.let { badge(it.toString(), 0xFFFFB74D.toInt(), 0xFF301900.toInt()) }
        unread?.let { badge(it.toString(), unreadBgArgb, unreadFgArgb) }
    }
}

@Composable
internal fun ResumeReadingButton(
    manga: Manga,
    modifier: Modifier = Modifier,
    handler: ResumeReadingHandler = rememberResumeReadingHandler(),
) {
    ResumeReadingButton(manga.id, manga.title, manga.source, modifier, handler)
}

@Composable
private fun ResumeReadingButton(
    mangaId: Long,
    mangaTitle: String,
    sourceId: Long,
    modifier: Modifier,
    handler: ResumeReadingHandler = rememberResumeReadingHandler(),
) {
    TitleActionButton(mangaTitle, modifier, handler, handler.bookPainter) {
        handler.resume(mangaId, mangaTitle, sourceId)
    }
}

@Composable
internal fun TitlePlayButton(
    title: String,
    modifier: Modifier = Modifier,
    handler: ResumeReadingHandler = rememberResumeReadingHandler(),
    onClick: () -> Unit,
) {
    val play = rememberVectorPainter(MaterialSymbols.RoundedFilled.PlayArrow)
    TitleActionButton(title, modifier, handler, play, onClick)
}

@Composable
private fun TitleActionButton(
    title: String,
    modifier: Modifier,
    handler: ResumeReadingHandler,
    icon: Painter,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .padding(4.dp)
            .size(26.dp)
            .semantics {
                contentDescription = "${handler.resumeActionPrefix} $title"
            }
            .clickable(role = Role.Button) {
                onClick()
            }
            .drawBehind {
                drawCircle(handler.buttonColor)
                val iconPx = 18.dp.toPx()
                val inset = (size.width - iconPx) * 0.5f
                translate(left = inset, top = (size.height - iconPx) * 0.5f) {
                    with(icon) {
                        draw(Size(iconPx, iconPx), colorFilter = handler.iconColorFilter)
                    }
                }
            },
    )
}
