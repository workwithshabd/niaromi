package niaromi.util.chapter

import io.kotest.matchers.shouldBe
import niaromi.domain.chapter.model.Chapter
import niaromi.domain.history.model.History
import org.junit.jupiter.api.Test
import kotlin.time.Instant

class ChapterToContinueTest {
    private val first = Chapter.create().copy(id = 1, chapterNumber = 1.0)
    private val second = Chapter.create().copy(id = 2, chapterNumber = 2.0)
    private val history = listOf(History.create().copy(chapterId = first.id, readAt = Instant.fromEpochMilliseconds(1)))

    @Test
    fun `resumes unfinished chapters including page zero`() {
        for (page in listOf(0, 8)) {
            val current = first.copy(lastPageRead = page)
            listOf(second, current).chapterToContinue(history) shouldBe current
        }
    }

    @Test
    fun `advances after a completed chapter`() {
        listOf(second, first.copy(read = true)).chapterToContinue(history) shouldBe second
    }

    @Test
    fun `starts at the earliest unread chapter without history`() {
        listOf(second, first).chapterToContinue(emptyList()) shouldBe first
    }
}
