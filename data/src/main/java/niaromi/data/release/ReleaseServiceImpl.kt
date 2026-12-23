package niaromi.data.release

import android.os.Build
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.parseAs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import niaromi.domain.release.interactor.GetApplicationRelease
import niaromi.domain.release.model.Release
import niaromi.domain.release.service.ReleaseService

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ReleaseServiceImpl(
    private val networkService: NetworkHelper,
    private val json: Json,
) : ReleaseService {

    override suspend fun latest(arguments: GetApplicationRelease.Arguments): Release? {
        val release = withContext(Dispatchers.IO) {
            try {
                if (arguments.isBeta) {
                    val response = networkService.client
                        .newCall(GET("https://api.github.com/repos/${arguments.repository}/releases?per_page=15"))
                        .await()
                    if (!response.isSuccessful) {
                        response.close()
                        return@withContext null
                    }
                    val releases = with(json) { response.parseAs<List<GithubRelease>>() }
                    releases.firstOrNull { !it.draft && getDownloadLink(it, arguments.isFoss, true) != null }
                } else {
                    val response = networkService.client
                        .newCall(GET("https://api.github.com/repos/${arguments.repository}/releases/latest"))
                        .await()
                    if (!response.isSuccessful) {
                        response.close()
                        return@withContext null
                    }
                    val latest = with(json) { response.parseAs<GithubRelease>() }
                    latest.takeIf { !it.prerelease && !it.draft && !it.version.contains("beta", ignoreCase = true) }
                }
            } catch (_: Exception) {
                null
            }
        } ?: return null

        val downloadLink = getDownloadLink(
            release = release,
            isFoss = arguments.isFoss,
            isBeta = arguments.isBeta,
        ) ?: return null

        return Release(
            version = release.version,
            info = release.info.substringBeforeLast("<!-->").replace(gitHubUsernameMentionRegex) { mention ->
                "[${mention.value}](https://github.com/${mention.value.substring(1)})"
            },
            releaseLink = release.releaseLink,
            downloadLink = downloadLink,
        )
    }

    private fun getDownloadLink(release: GithubRelease, isFoss: Boolean, isBeta: Boolean): String? {
        val candidates = if (isBeta) {
            val betaAssets = release.assets.filter { "-beta" in it.name.lowercase() }
            betaAssets.ifEmpty { release.assets }
        } else {
            release.assets.filterNot { "-beta" in it.name.lowercase() }
        }
        val map = candidates.associate { asset ->
            BUILD_TYPES.find { "-$it" in asset.name } to asset.downloadLink
        }

        return if (!isFoss) {
            map[Build.SUPPORTED_ABIS[0]] ?: map[null]
        } else {
            map[FOSS]
        }
    }

    companion object {
        private const val FOSS = "foss"
        private val BUILD_TYPES = listOf(FOSS, "arm64-v8a", "armeabi-v7a", "x86_64", "x86")

        /**
         * Regular expression that matches a mention to a valid GitHub username, like it's
         * done in GitHub Flavored Markdown. It follows these constraints:
         *
         * - Alphanumeric with single hyphens (no consecutive hyphens)
         * - Cannot begin or end with a hyphen
         * - Max length of 39 characters
         *
         * Reference: https://stackoverflow.com/a/30281147
         */
        private val gitHubUsernameMentionRegex = """\B@([a-z0-9](?:-(?=[a-z0-9])|[a-z0-9]){0,38}(?<=[a-z0-9]))"""
            .toRegex(RegexOption.IGNORE_CASE)
    }
}
