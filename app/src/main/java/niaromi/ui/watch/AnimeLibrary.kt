package niaromi.ui.watch

import android.content.Context
import androidx.core.content.edit
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.json.JSONObject

internal data class AnimeTitle(val pkg: String, val sourceId: Long, val anime: SAnime) {
    val key get() = "$pkg:$sourceId:${anime.url}"
}

internal class AnimeLibrary(context: Context) {
    val lists = EpisodeStore(context)
    private val prefs = context.getSharedPreferences("watch_library", Context.MODE_PRIVATE)

    private val later = context.getSharedPreferences("watch_later", Context.MODE_PRIVATE)
    private val info = context.getSharedPreferences("watch_info", Context.MODE_PRIVATE)

    fun all(watchlist: Boolean = false) = store(watchlist).all.values
        .map { decodeTitle(it as String) }.sortedBy { it.anime.title }

    private fun store(watchlist: Boolean) = if (watchlist) later else prefs

    fun contains(title: AnimeTitle, watchlist: Boolean = false) = store(watchlist).contains(title.key)

    fun saved(title: AnimeTitle) = contains(title) || contains(title, true)

    fun metadata(title: AnimeTitle, details: SAnime) {
        val updated = title.copy(anime = details.copy().apply { url = title.anime.url })
        for (target in listOf(prefs, later)) {
            if (target.contains(title.key)) target.edit { putString(title.key, updated.encode()) }
        }
    }

    fun toggle(title: AnimeTitle, watchlist: Boolean = false) {
        val target = store(watchlist)
        target.edit {
            if (target.contains(title.key)) remove(title.key) else putString(title.key, title.encode())
        }
        if (!saved(title)) lists.remove(title)
    }

    fun collections(title: AnimeTitle) = info.getStringSet("lists:${title.key}", emptySet()).orEmpty().sorted()

    fun saveCollections(title: AnimeTitle, names: String) = info.edit {
        putStringSet("lists:${title.key}", names.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet())
    }

    fun playlists(allTitles: List<AnimeTitle>): List<String> {
        val explicit = info.getStringSet("custom_playlists", emptySet()).orEmpty()
        val fromTitles = allTitles.flatMap { collections(it) }
        return (explicit + fromTitles).distinct().sorted()
    }

    fun savePlaylist(name: String, selectedKeys: Set<String>, allTitles: List<AnimeTitle>) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        info.edit {
            val names = info.getStringSet("custom_playlists", emptySet()).orEmpty().toMutableSet()
            names.add(clean)
            putStringSet("custom_playlists", names)
            allTitles.forEach { title ->
                val current = info.getStringSet("lists:${title.key}", emptySet()).orEmpty().toMutableSet()
                val changed = if (title.key in selectedKeys) current.add(clean) else current.remove(clean)
                if (changed) putStringSet("lists:${title.key}", current)
            }
        }
    }

    fun deletePlaylist(name: String, allTitles: List<AnimeTitle>) {
        info.edit {
            val names = info.getStringSet("custom_playlists", emptySet()).orEmpty().toMutableSet()
            names.remove(name)
            putStringSet("custom_playlists", names)
            allTitles.forEach { title ->
                val current = info.getStringSet("lists:${title.key}", emptySet()).orEmpty().toMutableSet()
                if (current.remove(name)) putStringSet("lists:${title.key}", current)
            }
        }
    }

    fun notes(title: AnimeTitle) = info.getString("notes:${title.key}", "").orEmpty()

    fun saveNotes(title: AnimeTitle, text: String) = info.edit { putString("notes:${title.key}", text) }

    fun counts(title: AnimeTitle) = info.getInt("total:${title.key}", -1).takeIf { it >= 0 }?.let {
        it.toLong() to info.getInt("left:${title.key}", it).toLong()
    }

    fun updateCounts(title: AnimeTitle, total: Int, remaining: Int) {
        if (contains(title) || contains(title, true)) {
            info.edit {
                putInt("total:${title.key}", total)
                putInt("left:${title.key}", remaining)
            }
        }
    }
}

internal fun decodeTitle(value: String): AnimeTitle {
    val obj = JSONObject(value)
    val anime = SAnime.create().apply {
        title = obj.getString("title")
        url = obj.getString("url")
        thumbnail_url = obj.optString("cover").ifBlank { null }
        author = obj.optString("author").ifBlank { null }
        artist = obj.optString("artist").ifBlank { null }
        genre = obj.optString("genre").ifBlank { null }
        description = obj.optString("description").ifBlank { null }
        season_number = obj.optDouble("season", -1.0)
        status = obj.optInt("status")
        initialized = obj.optBoolean("initialized")
        fetch_type = FetchType.valueOf(obj.getString("type"))
        memo = Json.parseToJsonElement(obj.getString("memo")).jsonObject
    }
    return AnimeTitle(obj.getString("package"), obj.getLong("source"), anime)
}

internal fun AnimeTitle.encode(): String = JSONObject().put("package", pkg).put("source", sourceId)
    .put("title", anime.title).put("url", anime.url)
    .put("cover", anime.thumbnail_url).put("type", anime.fetch_type.name)
    .put("author", anime.author).put("artist", anime.artist).put("genre", anime.genre)
    .put("description", anime.description).put("season", anime.season_number.takeIf { it.isFinite() })
    .put("status", anime.status).put("initialized", anime.initialized)
    .put("memo", anime.memo.toString()).toString()

internal fun episodeKey(titleKey: String, episode: SEpisode): String =
    "${titleKey.length}:$titleKey:${episode.url.ifBlank { episode.name }}"

internal val AnimePlugin.legacy: Boolean
    get() = info.versionName.orEmpty().let { it.startsWith("14.") || it.startsWith("1.4.") }

// Hoster detection adapted from https://github.com/aniyomiorg/aniyomi (Apache-2.0).
private fun checkHasHosters(source: AnimeHttpSource): Boolean {
    var current: Class<*>? = source.javaClass
    while (current != null) {
        if (current == AnimeHttpSource::class.java || current == AnimeSource::class.java) {
            return false
        }
        if (current.declaredMethods.any {
                it.name in listOf("getHosterList", "hosterListRequest", "hosterListParse")
            }
        ) {
            return true
        }
        current = current.superclass
    }
    return false
}

@Suppress("DEPRECATION")
internal suspend fun AnimeSource.streams(episode: SEpisode, legacy: Boolean): List<Hoster> {
    if (!legacy && (this !is AnimeHttpSource || checkHasHosters(this))) {
        try {
            val hosts = getHosterList(episode)
            return if (this is AnimeHttpSource) hosts.sortHosters() else hosts
        } catch (_: UnsupportedOperationException) {
            // Older sources provide videos directly.
        }
    }
    return listOf(Hoster(hosterName = "Streams", videoList = getVideoList(episode)))
}

@Suppress("DEPRECATION")
internal suspend fun AnimeSource.resolve(video: Video): Video {
    if (this !is AnimeHttpSource) return video
    if (video.videoUrl == "null") video.videoUrl = getVideoUrl(video)
    val resolved = if (video.initialized) video else requireNotNull(resolveVideo(video)) { "Stream unavailable" }
    if (resolved.videoUrl.isBlank() || resolved.videoUrl == "null") resolved.videoUrl = getVideoUrl(resolved)
    return resolved.copy(headers = resolved.headers ?: headers, initialized = true)
}

internal suspend fun AnimeSource.videos(
    hosts: List<Hoster>,
    quickPlay: Boolean = false,
    onAvailable: suspend (List<Video>) -> Unit = {},
): List<Video> = coroutineScope {
    val source = this@videos
    val completed = Channel<Pair<Int, Result<List<Video>>>>(hosts.size)
    hosts.forEachIndexed { index, host ->
        launch {
            val result = try {
                val rawList = host.videoList ?: source.getVideoList(host)
                val list = if (source is AnimeHttpSource) {
                    rawList.map { video ->
                        if (video.videoUrl == "null") {
                            video.copy(videoUrl = source.getVideoUrl(video))
                        } else {
                            video
                        }
                    }
                } else {
                    rawList
                }
                val sorted = if (source is AnimeHttpSource) with(source) { list.sortVideos() } else list
                if (quickPlay && sorted.any { it.preferred }) {
                    try {
                        Result.success(
                            listOf(
                                source.firstPlayable(
                                    sorted.filter {
                                        it.preferred
                                    },
                                ).copy(preferred = true),
                            ),
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val fallback = sorted.filterNot { it.preferred }
                        if (fallback.isEmpty()) throw e
                        Result.success(fallback)
                    }
                } else {
                    Result.success(sorted)
                }
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                Result.failure(e)
            }
            completed.send(index to result)
        }
    }
    val ordered = MutableList<List<Video>>(hosts.size) { emptyList() }
    var failure: Throwable? = null
    repeat(hosts.size) {
        val (index, result) = completed.receive()
        val list = result.getOrElse {
            failure = it
            emptyList()
        }
        if (quickPlay && list.isNotEmpty()) {
            val resolved = if (list.any { it.preferred }) {
                list
            } else {
                try {
                    listOf(source.firstPlayable(list))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e
                    emptyList()
                }
            }
            if (resolved.isNotEmpty()) {
                coroutineContext.cancelChildren()
                return@coroutineScope resolved
            }
        }
        if (!quickPlay && list.isNotEmpty()) onAvailable(list.sortedByDescending { it.preferred })
        ordered[index] = list
    }
    val playable = ordered.flatten()
    if (playable.isEmpty()) failure?.let { throw it }
    if (quickPlay) listOf(source.firstPlayable(playable)) else playable.sortedByDescending { it.preferred }
}

internal suspend fun AnimeSource.firstPlayable(options: List<Video>): Video {
    var failure: Exception? = null
    for (video in options) {
        try {
            val stream = resolve(video)
            if (stream.videoUrl.startsWith("https://") || stream.videoUrl.startsWith("http://")) return stream
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
        }
    }
    throw failure ?: IllegalStateException("No playable video returned by this source")
}
