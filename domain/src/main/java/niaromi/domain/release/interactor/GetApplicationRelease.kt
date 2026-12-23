package niaromi.domain.release.interactor

import dev.zacsweers.metro.Inject
import niaromi.domain.release.model.Release
import niaromi.domain.release.service.ReleaseService

@Inject
class GetApplicationRelease(
    private val service: ReleaseService,
) {
    suspend fun await(arguments: Arguments): Result {
        val release = service.latest(arguments) ?: return Result.NoNewUpdate

        // Check if latest version is different from current version
        val isNewVersion = isNewVersion(
            arguments.isNightly,
            arguments.commitCount,
            arguments.versionName,
            release.version,
            arguments.isBeta,
        )
        return when {
            isNewVersion -> Result.NewUpdate(release)
            else -> Result.NoNewUpdate
        }
    }

    private fun isNewVersion(
        isNightly: Boolean,
        commitCount: Int,
        versionName: String,
        versionTag: String,
        isBeta: Boolean,
    ): Boolean {
        return if (isNightly) {
            val newVersion = versionTag.replace("[^\\d.]".toRegex(), "")
            newVersion.toInt() > commitCount
        } else {
            val remote = parseVersion(versionTag) ?: return false
            val local = parseVersion(versionName) ?: return false
            if (!isBeta && remote.beta != null) return false
            val maxParts = maxOf(remote.core.size, local.core.size)
            for (index in 0 until maxParts) {
                val r = remote.core.getOrElse(index) { 0 }
                val l = local.core.getOrElse(index) { 0 }
                if (r != l) return r > l
            }
            when {
                local.beta != null && remote.beta == null -> true
                local.beta != null && remote.beta != null -> remote.beta > local.beta
                else -> false
            }
        }
    }

    private data class ParsedVersion(val core: List<Int>, val beta: Int?)

    private fun parseVersion(raw: String): ParsedVersion? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val match = Regex("""^(\d+(?:\.\d+)*)(?:-beta\.(\d+))?$""", RegexOption.IGNORE_CASE).find(cleaned)
            ?: Regex("""^(\d+(?:\.\d+)*)""").find(cleaned)
            ?: return null
        val core = match.groupValues[1].split('.').mapNotNull { it.toIntOrNull() }
        if (core.isEmpty()) return null
        val beta = match.groupValues.getOrNull(2)?.takeIf { it.isNotEmpty() }?.toIntOrNull()
        return ParsedVersion(core, beta)
    }

    data class Arguments(
        val isFoss: Boolean,
        val isNightly: Boolean,
        val commitCount: Int,
        val versionName: String,
        val repository: String,
        val forceCheck: Boolean = false,
        val isBeta: Boolean = false,
    )

    sealed interface Result {
        data class NewUpdate(val release: Release) : Result
        data object NoNewUpdate : Result
        data object OsTooOld : Result
    }
}
