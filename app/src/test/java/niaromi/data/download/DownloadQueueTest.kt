package niaromi.data.download

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.online.HttpSource
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import niaromi.core.common.preference.InMemoryPreferenceStore
import niaromi.data.download.model.Download
import niaromi.domain.chapter.model.Chapter
import niaromi.domain.download.service.DownloadPreferences
import niaromi.domain.manga.model.Manga
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException

class DownloadQueueTest {
    private val preferences = DownloadPreferences(InMemoryPreferenceStore())

    @Test
    fun `sorts numbers and fractions before extras and keeps distinct translations`() {
        val chapters = listOf(
            chapter(1, 10.0),
            chapter(2, -1.0),
            chapter(3, 2.5),
            chapter(4, 2.0),
            chapter(5, 2.0),
            chapter(6, -1.0),
            chapter(1, 10.0),
        )

        chapters.inDownloadOrder().map { it.id } shouldBe listOf(5L, 4L, 3L, 1L, 6L, 2L)
    }

    @Test
    fun `a large batch waits for each chapter to finish and skips exhausted failures`() = runTest {
        val source = source(1)
        val items = (1L..200L).map { item(it, source) }
        val queue = MutableStateFlow(items)
        val idle = CompletableDeferred<Unit>()
        val started = mutableListOf<Long>()
        var active = 0
        var peak = 0
        var attempts = 0

        val worker = launch {
            runDownloadQueue(queue, preferences.parallelSourceLimit, { idle.complete(Unit) }) { item ->
                active++
                peak = maxOf(peak, active)
                started.add(item.chapter.id)
                item.status = Download.State.DOWNLOADING
                if (item.chapter.id == 2L) {
                    try {
                        retryDownloadRequest {
                            attempts++
                            throw SocketTimeoutException()
                        }
                    } catch (_: SocketTimeoutException) {
                        item.status = Download.State.ERROR
                    }
                } else {
                    delay(10)
                    item.status = Download.State.DOWNLOADED
                    queue.value = queue.value - item
                }
                active--
            }
        }
        idle.await()
        worker.cancelAndJoin()

        peak shouldBe 1
        started shouldBe (1L..200L).toList()
        attempts shouldBe 4
        queue.value shouldBe listOf(items[1])
        items[1].status shouldBe Download.State.ERROR
    }

    @Test
    fun `a second source cannot jump ahead within a title even with parallel sources enabled`() = runTest {
        preferences.parallelSourceLimit.set(2)
        val a = source(1)
        val b = source(2)
        val queue = MutableStateFlow(listOf(item(1, a), item(2, b), item(3, b, mangaId = 2)))
        val idle = CompletableDeferred<Unit>()
        val events = mutableListOf<Long>()

        val worker = launch {
            runDownloadQueue(queue, preferences.parallelSourceLimit, { idle.complete(Unit) }) { item ->
                events.add(item.chapter.id)
                delay(if (item.chapter.id == 1L) 100 else 10)
                events.add(-item.chapter.id)
                item.status = Download.State.DOWNLOADED
                queue.value = queue.value - item
            }
        }
        idle.await()
        worker.cancelAndJoin()

        events shouldBe listOf(1L, 3L, -3L, -1L, 2L, -2L)
    }

    @Test
    fun `transient failures back off until the request succeeds`() = runTest {
        val times = mutableListOf<Long>()
        val result = retryDownloadRequest {
            times.add(testScheduler.currentTime)
            when (times.size) {
                1 -> throw SocketTimeoutException()
                2 -> throw HttpException(429)
                3 -> throw HttpException(503)
                else -> "ready"
            }
        }

        result shouldBe "ready"
        times shouldBe listOf(0L, 2000L, 6000L, 14000L)
    }

    @Test
    fun `an exhausted inner timeout becomes a chapter error`() = runTest {
        val failure = runCatching {
            retryDownloadRequest { withTimeout(100) { awaitCancellation() } }
        }.exceptionOrNull()

        (failure is IOException) shouldBe true
        testScheduler.currentTime shouldBe 14400L
    }

    @Test
    fun `removing a chapter during backoff cancels retries`() = runTest {
        val queue = MutableStateFlow(listOf(item(1, source(1))))
        val idle = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        var attempts = 0
        val worker = launch {
            runDownloadQueue(queue, preferences.parallelSourceLimit, { idle.complete(Unit) }) {
                retryDownloadRequest {
                    attempts++
                    started.complete(Unit)
                    throw SocketTimeoutException()
                }
            }
        }
        started.await()
        queue.value = emptyList()
        idle.await()
        worker.cancelAndJoin()

        attempts shouldBe 1
    }

    private fun chapter(id: Long, number: Double) =
        Chapter.create().copy(id = id, chapterNumber = number, sourceOrder = id)

    private fun source(sourceId: Long) = mockk<HttpSource> { every { id } returns sourceId }

    private fun item(id: Long, source: HttpSource, mangaId: Long = 1L) =
        Download(source, Manga.create().copy(id = mangaId), chapter(id, id.toDouble())).apply {
            status = Download.State.QUEUE
        }
}
