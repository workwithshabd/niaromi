package niaromi.ui.watch

import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SavedEpisodeTest {
    @Test
    fun preservesOrderAndPlaybackMetadataAcrossRestarts() {
        val saved = (1180 downTo 1).map { n ->
            SavedEpisode(
                SEpisode.create().apply {
                    name = "Episode $n"
                    url = "/episode/$n"
                    episode_number = n.toFloat()
                    date_upload = n.toLong()
                    memo = JsonObject(mapOf("episode" to JsonPrimitive(n)))
                    scanlator = "Sub"
                    preview_url = "/preview"
                    summary = "Summary"
                    fillermark = n == 12
                },
            )
        }
        val disk = Json.encodeToString(saved)
        val restored = Json.decodeFromString<List<SavedEpisode>>(disk).map { it.restore() }
        assertEquals(saved, restored.map(::SavedEpisode))
    }
}
