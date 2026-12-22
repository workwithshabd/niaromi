package niaromi.ui.watch

import android.content.Context
import android.content.SharedPreferences
import eu.kanade.tachiyomi.animesource.model.SAnime
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoLibraryTest {
    private val context = mockk<Context>()
    private val library = preferences("watch_library")
    private val later = preferences("watch_later")
    private val info = preferences("watch_info")
    private val episodes = preferences("watch_episodes")
    private val title = AnimeTitle("test", 1L, SAnime.create().apply { url = "/movie" })

    private fun preferences(name: String): SharedPreferences {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { context.getSharedPreferences(name, Context.MODE_PRIVATE) } returns prefs
        return prefs
    }

    @Test
    fun removingFromWatchlistPreservesLibraryMembership() {
        every { later.contains(title.key) } returns true andThen false
        every { library.contains(title.key) } returns true
        val titles = AnimeLibrary(context)
        titles.toggle(title, watchlist = true)
        verify { later.edit().remove(title.key) }
        verify(exactly = 0) { library.edit() }
        verify(exactly = 0) { episodes.edit() }
        assertTrue(titles.contains(title))
        assertFalse(titles.contains(title, watchlist = true))
    }

    @Test
    fun collectionsIgnoreBlanksAndDuplicates() {
        AnimeLibrary(context).saveCollections(title, " Movies, Movies, ,Family ")
        verify { info.edit().putStringSet("lists:${title.key}", setOf("Movies", "Family")) }
    }

    @Test
    fun markingWatchedResetsOnlyThatEpisodesPosition() {
        val prefs = preferences("watch")
        every { context.contentResolver } returns mockk()
        every { prefs.getString("episode", null) } returns "other"
        val editor = prefs.edit()
        WatchHistory(context).setWatched("episode1", true)
        verify { editor.putBoolean("watched:episode1", true) }
        verify { editor.remove("progress:episode1") }
        verify(exactly = 0) { editor.putInt("position", 0) }
    }
}
