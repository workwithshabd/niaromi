package niaromi.data.download

import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import niaromi.core.common.preference.Preference
import niaromi.data.download.model.Download
import niaromi.domain.chapter.model.Chapter
import java.io.IOException
import java.util.concurrent.TimeoutException
import kotlin.time.Duration.Companion.seconds

internal fun List<Chapter>.inDownloadOrder(): List<Chapter> = distinctBy { it.id }
    .sortedWith(
        compareBy<Chapter> { if (it.isRecognizedNumber) it.chapterNumber else Double.POSITIVE_INFINITY }
            .thenByDescending { it.sourceOrder },
    )

internal suspend fun runDownloadQueue(
    queue: StateFlow<List<Download>>,
    sourceLimit: Preference<Int>,
    onIdle: suspend () -> Unit,
    download: suspend (Download) -> Unit,
) = coroutineScope {
    val wake = Channel<Unit>(Channel.CONFLATED)
    val running = mutableMapOf<Download, Job>()
    launch { queue.collect { wake.trySend(Unit) } }
    launch { sourceLimit.changes().collect { wake.trySend(Unit) } }

    for (signal in wake) {
        running.filterKeys { it !in queue.value }.values.forEach { it.cancelAndJoin() }
        running.entries.removeAll { it.value.isCompleted }

        val limit = sourceLimit.get().coerceAtLeast(1)
        val sources = running.keys.mapTo(mutableSetOf()) { it.source.id }
        val titles = running.keys.mapTo(mutableSetOf()) { it.manga.id }
        for (item in queue.value) {
            if (running.size >= limit) break
            if (item.status != Download.State.QUEUE && item.status != Download.State.DOWNLOADING) continue
            // Keep a title in order even when its chapters come from different sources.
            if (!titles.add(item.manga.id) || !sources.add(item.source.id)) continue

            val job = launch { download(item) }
            running[item] = job
            job.invokeOnCompletion { wake.trySend(Unit) }
        }
        if (running.isEmpty()) onIdle()
    }
}

internal suspend fun <T> retryDownloadRequest(request: suspend () -> T): T {
    var retries = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            return request()
        } catch (e: Exception) {
            val retryable = when (e) {
                is IOException, is TimeoutException, is TimeoutCancellationException -> true
                is HttpException -> e.code in listOf(408, 416, 429) || e.code in 500..599
                else -> false
            }
            if (!retryable) throw e
            currentCoroutineContext().ensureActive()
            if (retries == 3) {
                // An inner request timeout must fail the chapter, not cancel its queue job.
                if (e is TimeoutCancellationException) throw IOException(e.message, e)
                throw e
            }
            delay((2L shl retries).seconds)
            retries++
        }
    }
}
