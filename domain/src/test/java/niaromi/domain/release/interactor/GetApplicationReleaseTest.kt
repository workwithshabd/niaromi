package niaromi.domain.release.interactor

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import niaromi.domain.release.model.Release
import niaromi.domain.release.service.ReleaseService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class GetApplicationReleaseTest {

    private lateinit var getApplicationRelease: GetApplicationRelease
    private lateinit var releaseService: ReleaseService

    @BeforeEach
    fun beforeEach() {
        releaseService = mockk()

        getApplicationRelease = GetApplicationRelease(releaseService)
    }

    @Test
    fun `When has update but is nightly expect new update`() = runTest {
        val release = Release(
            "r2000",
            "info",
            "http://example.com/release_link",
            "http://example.com/release_link.apk",
        )

        coEvery { releaseService.latest(any()) } returns release

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isNightly = true,
                commitCount = 1000,
                versionName = "",
                repository = "test",
            ),
        )

        (result as GetApplicationRelease.Result.NewUpdate).release shouldBe GetApplicationRelease.Result.NewUpdate(
            release,
        ).release
    }

    @Test
    fun `When has update expect new update`() = runTest {
        val release = Release(
            "v2.0.0",
            "info",
            "http://example.com/release_link",
            "http://example.com/release_link.apk",
        )

        coEvery { releaseService.latest(any()) } returns release

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isNightly = false,
                commitCount = 0,
                versionName = "v1.0.0",
                repository = "test",
            ),
        )

        (result as GetApplicationRelease.Result.NewUpdate).release shouldBe GetApplicationRelease.Result.NewUpdate(
            release,
        ).release
    }

    @Test
    fun `When has no update expect no new update`() = runTest {
        val release = Release(
            "v1.0.0",
            "info",
            "http://example.com/release_link",
            "http://example.com/release_link.apk",
        )

        coEvery { releaseService.latest(any()) } returns release

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isNightly = false,
                commitCount = 0,
                versionName = "v2.0.0",
                repository = "test",
            ),
        )

        result shouldBe GetApplicationRelease.Result.NoNewUpdate
    }

    @Test
    fun `Stable ignores beta prereleases`() = runTest {
        val release = Release(
            "v0.21.33-beta.1",
            "beta info",
            "http://example.com/release_link",
            "http://example.com/beta.apk",
        )
        coEvery { releaseService.latest(any()) } returns release

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isNightly = false,
                commitCount = 0,
                versionName = "0.21.32",
                repository = "test",
                isBeta = false,
            ),
        )

        result shouldBe GetApplicationRelease.Result.NoNewUpdate
    }

    @Test
    fun `Beta updates to newer beta and to matching stable release`() = runTest {
        val newerBeta = Release(
            "v0.21.32-beta.2",
            "beta 2",
            "http://example.com/release_link",
            "http://example.com/beta2.apk",
        )
        coEvery { releaseService.latest(any()) } returns newerBeta

        val betaResult = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isNightly = false,
                commitCount = 0,
                versionName = "0.21.32-beta.1",
                repository = "test",
                isBeta = true,
            ),
        )
        (betaResult as GetApplicationRelease.Result.NewUpdate).release shouldBe newerBeta

        val stableRelease = Release(
            "v0.21.32",
            "stable",
            "http://example.com/release_link",
            "http://example.com/stable.apk",
        )
        coEvery { releaseService.latest(any()) } returns stableRelease

        val stableResult = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isNightly = false,
                commitCount = 0,
                versionName = "0.21.32-beta.2",
                repository = "test",
                isBeta = true,
            ),
        )
        (stableResult as GetApplicationRelease.Result.NewUpdate).release shouldBe stableRelease
    }
}
