package niaromi.data.library

import eu.kanade.tachiyomi.network.HttpException
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import niaromi.domain.chapter.model.NoChaptersException
import niaromi.domain.source.model.SourceNotInstalledException
import org.junit.jupiter.api.Test
import java.net.SocketTimeoutException

class LibraryUpdateWorkerTest {

    @Test
    fun `retryLibraryUpdateRequest retries transient failures with backoff`() = runTest {
        val attemptTimes = mutableListOf<Long>()
        val result = retryLibraryUpdateRequest {
            attemptTimes.add(testScheduler.currentTime)
            when (attemptTimes.size) {
                1 -> throw SocketTimeoutException("timeout")
                2 -> throw HttpException(429)
                3 -> throw HttpException(502)
                else -> "updated"
            }
        }

        result shouldBe "updated"
        attemptTimes shouldBe listOf(0L, 2000L, 6000L, 14000L)
    }

    @Test
    fun `retryLibraryUpdateRequest does not retry non-transient errors`() = runTest {
        var noChapterAttempts = 0
        val noChaptersFailure = runCatching {
            retryLibraryUpdateRequest {
                noChapterAttempts++
                throw NoChaptersException()
            }
        }.exceptionOrNull()

        (noChaptersFailure is NoChaptersException) shouldBe true
        noChapterAttempts shouldBe 1

        var uninstalledAttempts = 0
        val uninstalledFailure = runCatching {
            retryLibraryUpdateRequest {
                uninstalledAttempts++
                throw SourceNotInstalledException()
            }
        }.exceptionOrNull()

        (uninstalledFailure is SourceNotInstalledException) shouldBe true
        uninstalledAttempts shouldBe 1
    }
}
