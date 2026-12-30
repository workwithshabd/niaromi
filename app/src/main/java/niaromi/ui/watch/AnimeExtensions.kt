package niaromi.ui.watch

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import niaromi.app.di.appGraph
import niaromi.data.dalvik.DelegateLastClassLoaderCompat
import niaromi.domain.extension.model.ExtensionStore
import niaromi.extension.util.ExtensionLoader
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.File

internal data class AnimeApk(
    val name: String,
    val pkg: String,
    val url: HttpUrl,
    val signer: String,
    val code: Long,
    val version: String,
) {
    fun isUpdateFor(installedCode: Long, installedSigner: String) =
        code > installedCode && (signer.isBlank() || signer.equals(installedSigner, true))

    fun verifyReplacement(installedCode: Long, installedSigner: String, candidateCode: Long, candidateSigner: String) {
        require(installedSigner.equals(candidateSigner, true)) { "The extension publisher has changed" }
        require(isUpdateFor(installedCode, installedSigner) && candidateCode == code) {
            "Version mismatch. Refresh the extension list."
        }
    }
}

internal data class AnimePlugin(val info: PackageInfo, val name: String, val signer: String) {
    val pkg get() = info.packageName
    val code get() = PackageInfoCompat.getLongVersionCode(info)
}

internal fun repositoryUrl(input: String): HttpUrl {
    val url = input.trim().toHttpUrl()
    require(url.isHttps) { "Enter an HTTPS repository URL" }
    val parts = url.pathSegments.filter(String::isNotBlank)
    if (url.host == "github.com" && parts.size >= 2) {
        val path = when (parts.getOrNull(2)) {
            "blob", "raw", "tree" -> parts.drop(3).joinToString("/")
            else -> "HEAD"
        }
        return repositoryUrl("https://raw.githubusercontent.com/${parts[0]}/${parts[1]}/$path")
    }
    return if (parts.lastOrNull()?.contains('.') == true) {
        url
    } else {
        url.newBuilder().addPathSegment("index.min.json").build()
    }
}

@Suppress("DEPRECATION")
internal class AnimeExtensions(private val context: Context) {
    companion object {
        @Volatile
        var generation = 0
            private set

        @Volatile
        var snapshot: List<AnimePlugin>? = null
            private set
    }

    private val prefs = context.getSharedPreferences("anime_sources", Context.MODE_PRIVATE)
    private val pm = context.packageManager

    // Android 10 collects archive certificates only when GET_SIGNATURES is requested.
    private val flags = PackageManager.GET_META_DATA or PackageManager.GET_CONFIGURATIONS or
        PackageManager.GET_SIGNATURES or
        (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    private fun request(url: HttpUrl) = context.appGraph.networkHelper.client.newCall(
        Request.Builder().url(url).build(),
    ).execute().also {
        if (!it.isSuccessful || !it.request.url.isHttps) {
            it.close()
            error("Download failed (HTTP ${it.code})")
        }
    }

    fun catalog(store: ExtensionStore): List<AnimeApk> {
        val url = repositoryUrl(store.indexUrl)
        return animeIndex(url) { request(it).use { response -> response.body.bytes() } }
            .map {
                if (store.isLegacy && store.signingKey == "NO_SIGNING_KEY") it else it.copy(signer = store.signingKey)
            }
    }

    private fun plugin(info: PackageInfo): AnimePlugin? {
        if (info.reqFeatures.orEmpty().none { it.name == "tachiyomi.animeextension" }) return null
        val app = info.applicationInfo ?: return null
        val signer = ExtensionLoader.getSignatures(info)?.singleOrNull() ?: return null
        return AnimePlugin(info, app.metaData?.getString("aniyomix.name") ?: app.loadLabel(pm).toString(), signer)
    }

    private val directory = File(context.filesDir, "anime-extensions")

    private fun archive(file: File): AnimePlugin? {
        val info = pm.getPackageArchiveInfo(file.path, flags) ?: return null
        info.applicationInfo?.apply {
            sourceDir = file.path
            publicSourceDir = file.path
        }
        return plugin(info)
    }

    fun installed(): List<AnimePlugin> {
        val local = directory.listFiles().orEmpty().filter { it.extension == "apk" }.mapNotNull(::archive)
        return (local + pm.getInstalledPackages(flags).mapNotNull(::plugin)).distinctBy {
            it.pkg
        }.sortedBy { it.name }.also {
            snapshot = it
        }
    }

    fun isPrivate(plugin: AnimePlugin) =
        plugin.info.applicationInfo?.sourceDir == File(directory, "${plugin.pkg}.apk").path

    fun remove(plugin: AnimePlugin) = synchronized(AnimeExtensions::class.java) {
        check(isPrivate(plugin))
        check(File(directory, "${plugin.pkg}.apk").delete())
        snapshot = null
        prefs.edit { remove(plugin.pkg) }
        generation++
    }

    fun install(apk: AnimeApk, previous: AnimePlugin? = null) {
        directory.mkdirs()
        val file = File.createTempFile("anime-", ".apk", context.cacheDir)
        try {
            request(apk.url).use { response ->
                file.outputStream().use { output ->
                    check(file.setReadOnly())
                    response.body.byteStream().copyTo(output)
                }
            }
            val candidate = archive(file)
            require(candidate != null && candidate.pkg == apk.pkg) { "Invalid anime extension package" }
            require(apk.signer.isBlank() || apk.signer.equals(candidate.signer, true)) { "Unexpected extension signer" }
            val target = File(directory, "${candidate.pkg}.apk")
            synchronized(AnimeExtensions::class.java) {
                if (previous == null) {
                    check(!target.exists()) { "Already installed" }
                } else {
                    check(previous.pkg == candidate.pkg)
                    val installed = if (isPrivate(previous)) {
                        requireNotNull(archive(target)) { "Extension was removed" }
                    } else {
                        check(!target.exists())
                        requireNotNull(plugin(pm.getPackageInfo(previous.pkg, flags)))
                    }
                    check(installed.signer == previous.signer && installed.code == previous.code)
                    apk.verifyReplacement(installed.code, installed.signer, candidate.code, candidate.signer)
                }
                // Replace only after the complete APK passes validation, keeping the previous file on failure.
                check(file.renameTo(target)) { "Could not install ${apk.name}" }
                snapshot = null
                generation++
            }
        } finally {
            file.delete()
        }
    }

    fun trusted(plugin: AnimePlugin) = prefs.getString(plugin.pkg, null) == plugin.signer

    fun trust(plugin: AnimePlugin) {
        prefs.edit { putString(plugin.pkg, plugin.signer) }
        generation++
    }

    fun sources(plugin: AnimePlugin): List<AnimeSource> {
        val targetFile = if (isPrivate(plugin)) {
            File(directory, "${plugin.pkg}.apk").also { runCatching { it.setReadOnly() } }
        } else {
            null
        }
        val current = if (targetFile != null) {
            requireNotNull(archive(targetFile))
        } else {
            requireNotNull(this.plugin(pm.getPackageInfo(plugin.pkg, flags)))
        }
        check(trusted(current)) { "Review the extension signature first" }
        val app = requireNotNull(current.info.applicationInfo)
        val loader = DelegateLastClassLoaderCompat(app.sourceDir, app.nativeLibraryDir, context.classLoader)
        val classes = requireNotNull(app.metaData.getString("tachiyomi.animeextension.class"))
        return classes.split(';').flatMap { entry ->
            val name = entry.trim().let { if (it.startsWith('.')) current.pkg + it else it }
            when (val source = loader.loadClass(name).getDeclaredConstructor().newInstance()) {
                is AnimeSource -> listOf(source)
                is AnimeSourceFactory -> source.createSources()
                else -> error("Unsupported anime extension")
            }
        }
    }
}
