package niaromi.presentation.library.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import niaromi.app.di.appGraph
import niaromi.domain.manga.model.Manga
import niaromi.icons.materialsymbols.MaterialSymbols
import niaromi.icons.materialsymbols.roundedfilled.PlayArrow
import niaromi.presentation.core.components.Badge
import niaromi.presentation.core.i18n.stringResource
import niaromi.source.local.LocalSource
import niaromi.ui.reader.ReaderActivity
import niaromi.ui.updates.UpdatesItem
import niaromi.util.chapter.chapterToContinue
import niaromi.util.system.toast
import tachiyomi.i18n.MR

@Composable
internal fun BoxScope.LatestChapterActions(chapters: List<UpdatesItem>, selectionMode: Boolean = false) {
    val first = chapters.first()
    val title = first.update
    Column(
        modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Badge(
            text = chapters.size.toString(),
            modifier = Modifier.semantics { contentDescription = "${chapters.size} updated chapters" },
            color = Color(0xFFFFB74D),
            textColor = Color(0xFF301900),
            shape = RoundedCornerShape(4.dp),
        )
        first.totalUnread?.let { unread ->
            Badge(
                text = unread.toString(),
                modifier = Modifier.semantics { contentDescription = "$unread unread chapters" },
                color = MaterialTheme.colorScheme.tertiary,
                textColor = MaterialTheme.colorScheme.onTertiary,
                shape = RoundedCornerShape(4.dp),
            )
        }
    }
    if (!selectionMode) {
        ResumeReadingButton(title.mangaId, title.mangaTitle, title.sourceId, Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
internal fun ResumeReadingButton(manga: Manga, modifier: Modifier = Modifier) {
    ResumeReadingButton(manga.id, manga.title, manga.source, modifier)
}

@Composable
private fun ResumeReadingButton(mangaId: Long, mangaTitle: String, sourceId: Long, modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val unavailable = stringResource(MR.strings.no_chapters_error)
    FilledIconButton(
        modifier = modifier.padding(4.dp).size(26.dp),
        onClick = {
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
                    context.toast(unavailable)
                } else {
                    context.startActivity(ReaderActivity.newIntent(context, mangaId, chapter.id))
                }
            }
        },
    ) {
        Icon(
            MaterialSymbols.RoundedFilled.PlayArrow,
            "${stringResource(MR.strings.action_resume)} $mangaTitle",
            modifier = Modifier.size(18.dp),
        )
    }
}
