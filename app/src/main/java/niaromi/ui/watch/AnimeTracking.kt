package niaromi.ui.watch

import android.content.Context
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import niaromi.app.di.appGraph
import niaromi.data.track.Tracker
import niaromi.data.track.anilist.Anilist
import niaromi.data.track.myanimelist.MyAnimeList
import niaromi.util.system.workManager
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID

internal data class AnimeMatch(val id: Int, val name: String, val total: Int, val progress: Int, val status: String)

internal fun nextProgress(current: Int, episode: Int, total: Int): Int? =
    episode.takeIf { it > current && it > 0 && (total <= 0 || it <= total) }

internal fun trackedNumber(number: Float): Int =
    if (number.isFinite() && number > 0 && number % 1f == 0f) number.toInt() else 0

private const val MAL = "https://api.myanimelist.net/v2/anime"
private const val FIELDS = "id title { userPreferred } episodes mediaListEntry { id progress status }"

internal class AnimeTracking(private val context: Context, val tracker: Tracker) {
    private val prefs = context.getSharedPreferences("anime_tracking", Context.MODE_PRIVATE)
    private val account = tracker.getUsername()
    private val client = when (tracker) {
        is Anilist -> tracker.animeClient
        is MyAnimeList -> tracker.animeClient
        else -> error("Unsupported anime tracker")
    }

    fun key(series: String) = UUID.nameUUIDFromBytes("${tracker.id}:$account:$series".toByteArray()).toString()
    fun linked(key: String) = prefs.getInt(key, 0)
    fun label(key: String) = prefs.getString("label:$key", null)
    fun unlink(key: String) = prefs.edit {
        remove(key)
        remove("label:$key")
    }

    private suspend fun request(builder: Request.Builder): JSONObject {
        check(tracker.isLoggedIn && tracker.getUsername() == account)
        return client.newCall(builder.build()).awaitSuccess().use { JSONObject(it.body.string()) }
    }

    private suspend fun graph(query: String, variables: JSONObject): JSONObject {
        val body = JSONObject().put("query", query.replace('@', '$')).put("variables", variables)
        val result = request(
            Request.Builder().url("https://graphql.anilist.co")
                .post(body.toString().toRequestBody("application/json".toMediaType())),
        )
        check(!result.has("errors"))
        return result.getJSONObject("data")
    }

    private fun parse(obj: JSONObject): AnimeMatch {
        val ani = tracker is Anilist
        val entry = obj.optJSONObject(if (ani) "mediaListEntry" else "my_list_status")
        return AnimeMatch(
            obj.getInt("id"),
            if (ani) obj.getJSONObject("title").getString("userPreferred") else obj.getString("title"),
            obj.optInt(if (ani) "episodes" else "num_episodes"),
            entry?.optInt(if (ani) "progress" else "num_episodes_watched") ?: 0,
            entry?.optString("status").orEmpty(),
        )
    }

    suspend fun search(query: String): List<AnimeMatch> {
        val items = if (tracker is Anilist) {
            graph(
                "query(@q:String!){Page(perPage:12){media(type:ANIME,search:@q){$FIELDS}}}",
                JSONObject().put("q", query),
            ).getJSONObject("Page").getJSONArray("media")
        } else {
            request(
                Request.Builder().url(
                    MAL.toHttpUrl().newBuilder().addQueryParameter("q", query)
                        .addQueryParameter("fields", "num_episodes,my_list_status").build(),
                ),
            ).getJSONArray("data")
        }
        return List(items.length()) { i ->
            val item = items.getJSONObject(i)
            parse(item.optJSONObject("node") ?: item)
        }
    }

    suspend fun sync(key: String, id: Int, episode: Int, bind: Boolean = false): AnimeMatch {
        val ani = tracker is Anilist
        val remote = if (ani) {
            graph(
                "query(@id:Int!){Media(id:@id,type:ANIME){$FIELDS}}",
                JSONObject().put("id", id),
            ).getJSONObject("Media")
        } else {
            request(Request.Builder().url("$MAL/$id?fields=num_episodes,my_list_status"))
        }
        val item = parse(remote)
        check(item.id == id && (bind || linked(key) == id))
        val next = nextProgress(item.progress, episode, item.total)
        val progress = next ?: item.progress
        val complete = item.total > 0 && progress == item.total
        val status = when {
            next == null && item.status.isNotEmpty() -> item.status
            complete -> if (ani) "COMPLETED" else "completed"
            progress > 0 -> if (ani) "CURRENT" else "watching"
            else -> if (ani) "PLANNING" else "plan_to_watch"
        }
        if (next != null || (bind && item.status.isEmpty())) {
            if (ani) {
                val existing = remote.optJSONObject("mediaListEntry")?.optInt("id")
                val field = if (existing == null) "mediaId" else "id"
                graph(
                    "mutation(@id:Int!,@n:Int!,@s:MediaListStatus){SaveMediaListEntry($field:@id,progress:@n,status:@s){id}}",
                    JSONObject().put("id", existing ?: id).put("n", progress).put("s", status),
                ).getJSONObject("SaveMediaListEntry")
            } else {
                request(
                    Request.Builder().url("$MAL/$id/my_list_status").patch(
                        FormBody.Builder()
                            .add("status", status).add("num_watched_episodes", progress.toString()).build(),
                    ),
                )
            }
        }
        if (bind || linked(key) == id) {
            prefs.edit {
                putInt(key, id)
                putString("label:$key", "${item.name} · $progress/${item.total.takeIf { it > 0 } ?: "?"} · $status")
            }
        }
        return item.copy(progress = progress, status = status)
    }
}

internal fun Context.animeTrackers(): List<Tracker> = with(appGraph.trackerManager) {
    listOf(aniList, myAnimeList).filter { it.isLoggedIn }
}

internal class AnimeProgressWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val key = inputData.getString("key") ?: return@withContext Result.failure()
        val tracker = applicationContext.animeTrackers().find {
            it.id == inputData.getLong("tracker", -1) && it.getUsername() == inputData.getString("account")
        } ?: return@withContext Result.success()
        val service = AnimeTracking(applicationContext, tracker)
        val id = inputData.getInt("id", 0)
        if (service.linked(key) != id) return@withContext Result.success()
        try {
            service.sync(key, id, inputData.getInt("progress", 0))
            Result.success()
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            if (runAttemptCount < 4) Result.retry() else Result.failure()
        }
    }

    companion object {
        fun enqueue(context: Context, series: String, number: Int) {
            if (number <= 0 || context.appGraph.basePreferences.incognitoMode.get()) return
            for (tracker in context.animeTrackers()) {
                val service = AnimeTracking(context, tracker)
                val key = service.key(series)
                val id = service.linked(key)
                if (id == 0) continue
                val request = OneTimeWorkRequestBuilder<AnimeProgressWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setInputData(
                        workDataOf(
                            "tracker" to tracker.id,
                            "account" to tracker.getUsername(),
                            "key" to key,
                            "id" to id,
                            "progress" to number,
                        ),
                    ).build()
                context.workManager.enqueueUniqueWork("episode-$key", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
            }
        }
    }
}
