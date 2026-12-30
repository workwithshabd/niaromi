package niaromi.ui.watch

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import okhttp3.HttpUrl
import java.util.zip.GZIPInputStream

@Serializable
private class Repository(
    @ProtoNumber(3) val signingKey: String = "",
    @ProtoNumber(101) val extensionList: Listing? = null,
    @ProtoNumber(102) val extensionListUrl: String? = null,
    @ProtoNumber(201) val meta: Metadata? = null,
    @ProtoNumber(202) val extensions: List<Entry>? = null,
)

@Serializable
private class Metadata(val signingKeyFingerprint: String = "")

@Serializable
private class Listing(@ProtoNumber(1) val extensions: List<Entry> = emptyList())

@Serializable
private class Entry(
    @ProtoNumber(1) val name: String,
    @ProtoNumber(2) val packageName: String = "",
    @ProtoNumber(3) val resources: Resources? = null,
    @ProtoNumber(4) val extensionLib: String = "",
    @ProtoNumber(5) val versionCode: Long = 0,
    @ProtoNumber(6) val versionName: String = "",
    @ProtoNumber(205) val code: Long = 0,
    @ProtoNumber(204) val version: String = "",
    @ProtoNumber(201) val pkg: String = "",
    @ProtoNumber(202) val apk: String = "",
    @ProtoNumber(203) val lang: String = "",
)

@Serializable
private class Resources(@ProtoNumber(1) val apkUrl: String)

private val json = Json { ignoreUnknownKeys = true }

private inline fun <reified T> decode(bytes: ByteArray): T =
    if (bytes.firstOrNull { !it.toInt().toChar().isWhitespace() } == '{'.code.toByte()) {
        json.decodeFromString(bytes.decodeToString())
    } else {
        ProtoBuf.decodeFromByteArray(kotlinx.serialization.serializer<T>(), bytes)
    }

internal fun animeIndex(url: HttpUrl, fetch: (HttpUrl) -> ByteArray): List<AnimeApk> {
    fun read(location: HttpUrl): ByteArray {
        require(location.isHttps) { "Repository links must use HTTPS" }
        val bytes = fetch(location)
        if (bytes.size < 2 || bytes[0] != 31.toByte() || bytes[1] != 139.toByte()) return bytes
        return GZIPInputStream(bytes.inputStream()).use { it.readBytes() }
    }

    val bytes = read(url)
    val legacy = bytes.firstOrNull { !it.toInt().toChar().isWhitespace() } == '['.code.toByte()
    val store = if (legacy) Repository() else decode<Repository>(bytes)
    val signer = store.meta?.signingKeyFingerprint ?: store.signingKey
    val entries = when {
        legacy -> json.decodeFromString<List<Entry>>(bytes.decodeToString())
        store.meta != null -> {
            val index = read(requireNotNull(url.resolve("index.min.json")))
            json.decodeFromString<List<Entry>>(index.decodeToString())
        }
        !store.extensionListUrl.isNullOrBlank() -> {
            decode<Listing>(read(requireNotNull(url.resolve(store.extensionListUrl)))).extensions
        }
        else -> store.extensionList?.extensions ?: store.extensions.orEmpty()
    }
    return entries.mapNotNull { entry ->
        val pkg = entry.packageName.ifBlank { entry.pkg }
        val path = entry.resources?.apkUrl ?: entry.apk.takeIf { it.isNotBlank() }?.let { "apk/$it" }
        val apk = path?.let(url::resolve) ?: return@mapNotNull null
        val lib = entry.extensionLib.ifBlank { entry.version.substringBeforeLast('.') }.toDoubleOrNull()
        if (!apk.isHttps || pkg.isBlank()) return@mapNotNull null
        if (".animeextension." !in pkg && (lib ?: 0.0) < 14.0) return@mapNotNull null
        val name = entry.name.removePrefix("Aniyomi: ")
        AnimeApk(
            if (entry.lang.isBlank()) name else "$name · ${entry.lang}",
            pkg,
            apk,
            signer,
            entry.versionCode.takeIf { it > 0 } ?: entry.code,
            entry.versionName.ifBlank { entry.version },
        )
    }
}
