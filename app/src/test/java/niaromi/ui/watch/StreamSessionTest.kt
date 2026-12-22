package niaromi.ui.watch

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Video
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StreamSessionTest {
    private val options = listOf("Sub - 720p", "Dub - 480p", "Sub - 1080p", "Sub - 480p").mapIndexed { i, name ->
        Video(videoUrl = "https://example.org/$i", videoTitle = name)
    }

    @Test
    fun startsAtHighestSustainableResolution() {
        assertEquals(480, qualityOrder(options, 300).first().height)
        assertEquals(720, qualityOrder(options, 4000).first().height)
        assertEquals(1080, qualityOrder(options, 12000).first().height)
    }

    @Test
    fun switchesWithinTheSameLanguageAndHost() = runBlocking {
        val streams = StreamSession(mockk<AnimeSource>(), options)
        streams.start(4500)
        assertEquals("Auto · 720p", streams.label)
        assertEquals("Sub - 480p", streams.adaptiveChoice(0, true)?.videoTitle)
        assertEquals("Sub - 1080p", streams.adaptiveChoice(8000, false)?.videoTitle)
        assertNull(streams.adaptiveChoice(4000, false))
        streams.switchTo(options[1])
        assertNull(streams.adaptiveChoice(20000, false))
    }
}
