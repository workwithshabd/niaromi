package niaromi.ui.watch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class AnimeIndexTest {
    @Test
    fun githubFileAndDirectory() {
        val expected = "https://raw.githubusercontent.com/example/anime/main/repo/index.min.json"
        assertEquals(
            expected,
            repositoryUrl("https://github.com/example/anime/blob/main/repo/index.min.json").toString(),
        )
        assertEquals(expected, repositoryUrl("https://github.com/example/anime/tree/main/repo").toString())
    }

    @Test
    fun legacyIndex() {
        val entries = animeIndex(repositoryUrl("https://example.org/repo/")) {
            """[{"name":"Film","pkg":"x.animeextension.y","apk":"film.apk","lang":"en"}]""".encodeToByteArray()
        }
        assertEquals("Film · en", entries.single().name)
        assertEquals("https://example.org/repo/apk/film.apk", entries.single().url.toString())
    }

    @Test
    fun linkedIndexKeepsSigner() {
        val entries = animeIndex(repositoryUrl("https://example.org/repo.json")) {
            val json = if (it.encodedPath == "/repo.json") {
                """{"signingKey":"key","extensionListUrl":"list.json"}"""
            } else {
                """{"extensions":[{"name":"Film","packageName":"x.animeextension.y","resources":{"apkUrl":"film.apk"}}]}"""
            }
            json.encodeToByteArray()
        }
        assertEquals("key", entries.single().signer)
        assertEquals("x.animeextension.y", entries.single().pkg)
    }

    @Test
    fun mangaExtensionsStayOutOfWatch() {
        val entries = animeIndex(repositoryUrl("https://example.org/repo/")) {
            """[{"name":"Manga","pkg":"org.extension.manga","apk":"book.apk","version":"1.4.1"}]""".encodeToByteArray()
        }
        assertEquals(0, entries.size)
    }

    @Test
    fun rejectsCleartext() {
        assertThrows(IllegalArgumentException::class.java) { repositoryUrl("http://example.org") }
        assertThrows(IllegalArgumentException::class.java) {
            animeIndex(repositoryUrl("https://example.org/repo.json")) {
                """{"extensionListUrl":"http://example.org/list.json"}""".encodeToByteArray()
            }
        }
    }
}
