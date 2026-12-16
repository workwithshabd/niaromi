package niaromi.ui.library

import androidx.compose.runtime.Immutable
import niaromi.domain.library.model.LibraryManga

@Immutable
data class LibraryItem(
    val libraryManga: LibraryManga,
    val downloadCount: Int,
    val unreadCount: Long,
    val isLocal: Boolean,
    val sourceName: String,
    val sourceLanguage: String,
    val badges: Badges,
) {
    val id: Long = libraryManga.id
    val hasLatestChapters: Boolean get() = libraryManga.hasLatestChapters

    @Immutable
    data class Badges(
        val downloadCount: Int,
        val unreadCount: Long,
        val isLocal: Boolean,
        val sourceLanguage: String,
    )
}
