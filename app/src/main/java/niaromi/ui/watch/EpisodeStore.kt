package niaromi.ui.watch

import android.content.Context
import android.util.LruCache
import androidx.core.content.edit
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@Serializable
internal data class SavedEpisode(
    val url: String,
    val name: String,
    val number: Float,
    val date: Long,
    val filler: Boolean,
    val scanlator: String?,
    val summary: String?,
    val preview: String?,
    val memo: JsonObject,
) {
    constructor(ep: SEpisode) : this(
        ep.url, ep.name, ep.episode_number.takeIf { it.isFinite() } ?: -1f, ep.date_upload,
        ep.fillermark, ep.scanlator, ep.summary, ep.preview_url, ep.memo,
    )

    fun restore() = SEpisode.create().also {
        it.url = url
        it.name = name
        it.episode_number = number
        it.date_upload = date
        it.fillermark = filler
        it.scanlator = scanlator
        it.summary = summary
        it.preview_url = preview
        it.memo = memo
    }
}

internal data class EpisodeList(val episodes: List<SEpisode>? = null, val seasons: List<SAnime>? = null)

internal class EpisodeStore(context: Context) {
    private val prefs = context.getSharedPreferences("watch_episodes", Context.MODE_PRIVATE)

    fun peek(title: AnimeTitle): EpisodeList? = memory.get(title.key)

    fun contains(title: AnimeTitle) = prefs.contains(title.key)

    fun remove(title: AnimeTitle) {
        memory.remove(title.key)
        prefs.edit { remove(title.key) }
    }

    fun read(title: AnimeTitle): EpisodeList? {
        memory.get(title.key)?.let { return it }
        val value = prefs.getString(title.key, null) ?: return null
        return runCatching {
            if (title.anime.fetch_type == eu.kanade.tachiyomi.animesource.model.FetchType.Seasons) {
                EpisodeList(seasons = Json.decodeFromString<List<String>>(value).map { decodeTitle(it).anime })
            } else {
                EpisodeList(episodes = Json.decodeFromString<List<SavedEpisode>>(value).map { it.restore() })
            }
        }.getOrNull()?.also { memory.put(title.key, it) }
    }

    fun save(title: AnimeTitle, list: EpisodeList) {
        val value = when {
            !list.episodes.isNullOrEmpty() -> Json.encodeToString(list.episodes.map(::SavedEpisode))
            !list.seasons.isNullOrEmpty() -> Json.encodeToString(list.seasons.map { title.copy(anime = it).encode() })
            else -> return
        }
        prefs.edit { putString(title.key, value) }
        memory.put(title.key, list)
    }

    private companion object {
        val memory = LruCache<String, EpisodeList>(12)
    }
}
