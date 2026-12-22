package niaromi.data.extension.service

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.okio.decodeFromBufferedSource
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import logcat.LogPriority
import niaromi.core.common.util.system.logcat
import niaromi.data.extension.model.NetworkExtensionStore
import niaromi.data.extension.model.NetworkLegacyExtension
import niaromi.data.extension.model.NetworkLegacyExtensionRepo
import niaromi.data.extension.model.toAvailableExtensions
import niaromi.domain.extension.model.ExtensionStore
import niaromi.extension.model.Extension
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.BufferedSource
import okio.buffer
import okio.gzip
import kotlin.coroutines.cancellation.CancellationException

@Inject
@SingleIn(AppScope::class)
class ExtensionStoreService(
    private val network: NetworkHelper,
    private val json: Json,
    private val protoBuf: ProtoBuf,
) {
    suspend fun fetch(indexUrl: String): Result<ExtensionStore> = withContext(Dispatchers.IO) { fetchStore(indexUrl) }

    private suspend fun fetchStore(indexUrl: String): Result<ExtensionStore> {
        var updatedIndexUrl: String = indexUrl
        return try {
            val response = network.client.newCall(GET(updatedIndexUrl)).awaitSuccess()
            val store = response.body.source().decompressIfGzipped().use { source ->
                val networkStore = when (source.peek().readByte()) {
                    // "[..."
                    0x5B.toByte() -> run {
                        if (!indexUrl.endsWith("/index.min.json") && !indexUrl.endsWith("/index.json")) {
                            throw IllegalArgumentException("Provided legacy store url is not valid")
                        }
                        updatedIndexUrl = indexUrl.substringBeforeLast('/') + "/repo.json"
                        try {
                            network.client.newCall(GET(updatedIndexUrl)).awaitSuccess().body.source().use {
                                val metadata = json.decodeFromBufferedSource<NetworkLegacyExtensionRepo>(it)
                                val entries = json.decodeFromBufferedSource<List<NetworkLegacyExtension>>(source)
                                if (entries.isNotEmpty() && entries.all { item -> ".animeextension." in item.pkg }) {
                                    return Result.success(metadata.toExtensionStore(indexUrl))
                                }
                                metadata
                            }
                        } catch (e: HttpException) {
                            if (e.code != 404) throw e
                            val entries = json.decodeFromBufferedSource<List<NetworkLegacyExtension>>(source)
                            return Result.success(legacyAnimeStore(indexUrl, entries.map { it.pkg }))
                        }
                    }
                    // "{..."
                    0x7B.toByte() -> try {
                        json.decodeFromBufferedSource<NetworkLegacyExtensionRepo>(source.peek())
                    } catch (_: IllegalArgumentException) {
                        json.decodeFromBufferedSource<NetworkExtensionStore>(source)
                    }
                    else -> protoBuf.decodeFromByteArray<StoreHeader>(source.readByteArray()).asStore()
                }

                if (networkStore is NetworkLegacyExtensionRepo && networkStore.indexV2 != null) {
                    return fetchStore(networkStore.indexV2)
                }

                networkStore.toExtensionStore(updatedIndexUrl)
            }
            Result.success(store)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) {
                "Failed to add extension store '$updatedIndexUrl'"
            }
            Result.failure(e)
        }
    }

    suspend fun getExtensions(store: ExtensionStore): Result<List<Extension.Available>> = withContext(Dispatchers.IO) {
        try {
            if (store.isLegacy && !store.indexUrl.endsWith("/repo.json")) {
                return@withContext Result.success(emptyList())
            }
            val extensions = if (store.extensionListUrl != null) {
                val response = network.client.newCall(GET(store.extensionListUrl!!)).awaitSuccess()
                response.body.source().decompressIfGzipped().use { source ->
                    when (source.peek().readByte()) {
                        // "{..."
                        0x7B.toByte() -> json.decodeFromBufferedSource<NetworkExtensionStore.ExtensionList>(source)
                        else -> {
                            val bytes = source.readByteArray()
                            if (protoBuf.decodeFromByteArray<PackageList>(bytes).onlyAnime()) {
                                return@withContext Result.success(emptyList())
                            }
                            protoBuf.decodeFromByteArray<NetworkExtensionStore.ExtensionList>(bytes)
                        }
                    }
                        .toAvailableExtensions(store)
                }
            } else if (!store.isLegacy) {
                val response = network.client.newCall(GET(store.indexUrl)).awaitSuccess()
                response.body.source().decompressIfGzipped().use { source ->
                    when (source.peek().readByte()) {
                        // "{..."
                        0x7B.toByte() -> json.decodeFromBufferedSource<NetworkExtensionStore>(source)
                        else -> {
                            val bytes = source.readByteArray()
                            if (protoBuf.decodeFromByteArray<StoreHeader>(bytes).packages?.onlyAnime() == true) {
                                return@withContext Result.success(emptyList())
                            }
                            protoBuf.decodeFromByteArray<NetworkExtensionStore>(bytes)
                        }
                    }
                        .extensionList!!
                        .toAvailableExtensions(store)
                }
            } else {
                val storeBaseUrl = store.indexUrl.removeSuffix("/repo.json")
                val response = network.client.newCall(GET("$storeBaseUrl/index.min.json")).awaitSuccess()
                response.body.source().use { source ->
                    json.decodeFromBufferedSource<List<NetworkLegacyExtension>>(source)
                        .map { it.toAvailableExtension(store, storeBaseUrl) }
                }
            }
            Result.success(extensions.filterNot { ".animeextension." in it.pkgName })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun BufferedSource.decompressIfGzipped(): BufferedSource {
        val isGzip = peek().use { peeked ->
            try {
                peeked.readShort().toInt() == 0x1f8b
            } catch (_: Exception) {
                false
            }
        }

        return if (isGzip) gzip().buffer() else this
    }
}

// Manga and anime use incompatible protobuf types for field 8 of an extension.
@Serializable
private class StoreHeader(
    @ProtoNumber(1) val name: String,
    @ProtoNumber(2) val badgeLabel: String,
    @ProtoNumber(3) val signingKey: String,
    @ProtoNumber(4) val contact: NetworkExtensionStore.Contact,
    @ProtoNumber(101) val packages: PackageList? = null,
    @ProtoNumber(102) val extensionListUrl: String? = null,
) {
    fun asStore() = NetworkExtensionStore(name, badgeLabel, signingKey, contact, null, extensionListUrl)
}

@Serializable
private class PackageList(@ProtoNumber(1) val entries: List<PackageType> = emptyList()) {
    fun onlyAnime() = entries.isNotEmpty() && entries.all {
        ".animeextension." in it.name || (it.lib.toDoubleOrNull() ?: 0.0) >= 14.0
    }
}

@Serializable
private class PackageType(@ProtoNumber(2) val name: String, @ProtoNumber(4) val lib: String = "")

internal fun legacyAnimeStore(indexUrl: String, packages: List<String>): ExtensionStore {
    val url = indexUrl.toHttpUrl()
    require(url.isHttps && packages.isNotEmpty() && packages.all { ".animeextension." in it }) {
        "Missing store metadata"
    }
    val name = if (url.host == "raw.githubusercontent.com") url.pathSegments.first() else url.host
    return ExtensionStore(
        indexUrl = indexUrl,
        name = "$name (legacy anime)",
        badgeLabel = name,
        signingKey = "NO_SIGNING_KEY",
        contact = ExtensionStore.Contact(indexUrl, null),
        isLegacy = true,
        extensionListUrl = null,
    )
}
