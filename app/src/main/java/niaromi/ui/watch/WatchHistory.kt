package niaromi.ui.watch

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri

internal data class WatchedVideo(
    val uri: Uri,
    val title: String,
    val position: Int,
    val episode: String? = null,
    val series: String? = null,
    val quality: String? = null,
)

internal fun extensionLabel(pkg: String): String =
    AnimeExtensions.snapshot?.find { it.pkg == pkg }?.name
        ?: pkg.substringAfterLast('.').replaceFirstChar { it.titlecase() }

internal class WatchHistory(context: Context) {
    private val preferences = context.getSharedPreferences("watch", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver

    fun position(key: String) = preferences.getInt("progress:$key", 0)

    fun watched(key: String) = preferences.getBoolean("watched:$key", false)

    fun setWatched(key: String, value: Boolean) {
        preferences.edit {
            putBoolean("watched:$key", value)
            remove("progress:$key")
            if (preferences.getString("episode", null) == key) putInt("position", 0)
        }
    }

    fun bookmarked(key: String) = preferences.getBoolean("bookmark:$key", false)

    fun bookmark(key: String, value: Boolean) = preferences.edit { putBoolean("bookmark:$key", value) }

    fun lastVideo(): WatchedVideo? {
        val uri = preferences.getString("uri", null)?.toUri() ?: return null
        return WatchedVideo(
            uri,
            preferences.getString("title", null).orEmpty(),
            preferences.getInt("position", 0),
            preferences.getString("episode", null),
            preferences.getString("series", null),
            preferences.getString("quality", null),
        )
    }

    fun save(video: WatchedVideo) {
        if (lastVideo()?.uri != video.uri) {
            releaseLocal()
            if (video.uri.scheme == "content") {
                try {
                    resolver.takePersistableUriPermission(video.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) {
                    // Some providers only grant access for this session.
                }
            }
        }
        preferences.edit {
            putString("episode", video.episode)
            putString("series", video.series)
            putString("quality", video.quality)
            video.episode?.let { putInt("progress:$it", video.position) }
            putString("uri", if (video.episode == null) video.uri.toString() else "watch:episode")
            putString("title", video.title)
            putInt("position", video.position)
        }
    }

    private fun releaseLocal() {
        val uri = lastVideo()?.uri
        if (uri != null && uri.scheme == "content") {
            try {
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // The provider may have revoked access.
            }
        }
    }

    fun clear() {
        releaseLocal()
        preferences.edit {
            preferences.getString("episode", null)?.let { remove("progress:$it") }
            listOf("episode", "series", "quality", "uri", "title", "position").forEach { remove(it) }
        }
    }
}
