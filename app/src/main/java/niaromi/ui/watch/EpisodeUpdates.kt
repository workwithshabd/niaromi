package niaromi.ui.watch

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import niaromi.app.di.appGraph
import niaromi.data.library.LibraryUpdateWorker
import niaromi.domain.library.service.LibraryPreferences
import niaromi.util.system.isConnectedToWifi
import niaromi.util.system.workManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal data class EpisodeRelease(val series: AnimeTitle, val episode: String, val name: String, val date: Long)

internal fun newestEpisodes(episodes: List<SEpisode>): List<SEpisode> =
    episodes.distinctBy { it.url.ifBlank { it.name } }
        .sortedByDescending { it.episode_number.takeIf { number -> number.isFinite() && number >= 0 } }
        .take(6)

internal class EpisodeFeed(context: Context) {
    val prefs = context.getSharedPreferences("episode_feed", Context.MODE_PRIVATE)

    fun record(owner: AnimeTitle, series: AnimeTitle, episodes: List<SEpisode>) {
        if (episodes.isEmpty()) return
        val previous = prefs.getString(owner.key, null)?.let(::JSONObject)?.takeIf {
            it.optBoolean("ordered")
        }?.getJSONArray("items")
        val dates = previous?.let { list ->
            (0 until list.length()).associate { index ->
                val item = list.getJSONObject(index)
                item.getString("key") to item.getLong("date")
            }
        }.orEmpty()
        val now = System.currentTimeMillis()
        val items = JSONArray()
        newestEpisodes(episodes).forEachIndexed { index, ep ->
            val key = episodeKey(series.key, ep)
            val date = ep.date_upload.takeIf { it > 0 } ?: dates[key] ?: (now - index)
            items.put(JSONObject().put("key", key).put("name", ep.name).put("date", date))
        }
        val current = (0 until items.length()).map { items.getJSONObject(it).getString("key") }.toSet()
        if (previous != null) {
            val available = episodes.map { episodeKey(series.key, it) }.toSet()
            for (index in 0 until previous.length()) {
                val old = previous.getJSONObject(index)
                val key = old.getString("key")
                if (key !in current && key in available) items.put(old)
            }
        }
        val data = JSONObject().put("ordered", true).put("items", items).put("series", series.encode())
        prefs.edit {
            putString(owner.key, data.toString())
            putLong("lastUpdate", now)
        }
    }

    fun latest(titles: List<AnimeTitle>): List<EpisodeRelease> = titles.map { owner ->
        val data = prefs.getString(owner.key, null)?.let(::JSONObject) ?: return@map emptyList()
        val series = decodeTitle(data.getString("series"))
        val items = data.getJSONArray("items")
        List(items.length()) {
            val item = items.getJSONObject(it)
            EpisodeRelease(series, item.getString("key"), item.getString("name"), item.getLong("date"))
        }
    }.sortedByDescending { it.firstOrNull()?.date }.flatten().distinctBy { it.episode }
}

@Composable
internal fun rememberReleases(titles: List<AnimeTitle>): List<EpisodeRelease> {
    val context = LocalContext.current
    val feed = remember { EpisodeFeed(context) }
    val lists = remember { EpisodeStore(context) }
    var generation by remember { mutableIntStateOf(0) }
    DisposableEffect(feed) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> generation++ }
        feed.prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { feed.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(titles) {
        if (EpisodeUpdateWorker.interval(context) != 0 &&
            titles.any { !lists.contains(it) }
        ) {
            EpisodeUpdateWorker.enqueue(context, missingOnly = true)
        }
    }
    return remember(titles, generation) { feed.latest(titles) }
}

internal class EpisodeUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (tags.contains(AUTO) && android.os.Build.VERSION.SDK_INT < 28 &&
            LibraryPreferences.DEVICE_ONLY_ON_WIFI in applicationContext.appGraph.libraryPreferences
                .autoUpdateDeviceRestrictions.get() && !applicationContext.isConnectedToWifi()
        ) {
            return@withContext Result.retry()
        }
        val library = AnimeLibrary(applicationContext)
        val titles = (library.all() + library.all(true)).distinctBy { it.key }.filter {
            !inputData.getBoolean("missingOnly", false) || !library.lists.contains(it)
        }
        if (titles.isEmpty()) return@withContext Result.success()
        val feed = EpisodeFeed(applicationContext)
        val history = WatchHistory(applicationContext)
        val service = AnimeExtensions(applicationContext)
        val plugins = service.installed().filter(service::trusted).associateBy { it.pkg }
        var failures = 0
        for ((pkg, group) in titles.groupBy { it.pkg }) {
            val plugin = plugins[pkg] ?: continue
            val sources = try {
                service.sources(plugin)
            } catch (_: Exception) {
                coroutineContext.ensureActive()
                continue
            } catch (_: LinkageError) {
                continue
            }
            for (owner in group) {
                val source = sources.find { it.id == owner.sourceId } ?: continue
                try {
                    withTimeout(35000) {
                        val series = if (owner.anime.fetch_type == FetchType.Seasons) {
                            val seasons = source.getAnimeSeasonUpdate(owner.anime, emptyList(), false, true).seasons
                            library.lists.save(owner, EpisodeList(seasons = seasons))
                            val season = seasons.maxByOrNull { it.season_number } ?: return@withTimeout
                            AnimeTitle(pkg, source.id, season)
                        } else {
                            owner
                        }
                        val details = !library.lists.contains(series) && series.key == owner.key
                        val result = source.getAnimeEpisodeUpdate(series.anime, emptyList(), details, true)
                        if (details) library.metadata(owner, result.anime)
                        val items = result.episodes
                        if (items.isEmpty()) return@withTimeout
                        library.lists.save(series, EpisodeList(episodes = items))
                        feed.record(owner, series, items)
                        library.updateCounts(
                            owner,
                            items.size,
                            items.count {
                                !history.watched(episodeKey(series.key, it))
                            },
                        )
                    }
                } catch (_: Exception) {
                    coroutineContext.ensureActive()
                    failures++
                } catch (_: LinkageError) {
                    failures++
                }
            }
        }
        if (failures == titles.size && runAttemptCount < 2) Result.retry() else Result.success()
    }

    companion object {
        const val WORK = "watch-episode-refresh"
        private const val AUTO = "watch-episode-auto"

        private fun settings(context: Context) = context.getSharedPreferences("watch_settings", Context.MODE_PRIVATE)

        fun interval(context: Context) = settings(context).getInt("hours", -1)

        fun change(context: Context, hours: Int) {
            settings(context).edit { putInt("hours", hours) }
            schedule(context)
        }

        fun schedule(
            context: Context,
            libraryHours: Int = context.appGraph.libraryPreferences.autoUpdateInterval.get(),
        ) {
            val hours = when (val choice = interval(context)) {
                -1 -> libraryHours.takeIf { it > 0 } ?: 12
                else -> choice
            }
            if (hours == 0) {
                context.workManager.cancelUniqueWork(AUTO)
                return
            }
            val job = PeriodicWorkRequestBuilder<EpisodeUpdateWorker>(hours.toLong(), TimeUnit.HOURS)
                .addTag(AUTO)
                .setInitialDelay(hours.toLong(), TimeUnit.HOURS)
                .setConstraints(LibraryUpdateWorker.updateConstraints(context)).build()
            context.workManager.enqueueUniquePeriodicWork(AUTO, ExistingPeriodicWorkPolicy.UPDATE, job)
        }

        fun enqueue(context: Context, missingOnly: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<EpisodeUpdateWorker>()
                .setInputData(androidx.work.workDataOf("missingOnly" to missingOnly))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            context.workManager.enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
        }
    }
}
