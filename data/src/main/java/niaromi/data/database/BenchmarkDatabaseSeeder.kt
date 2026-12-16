package niaromi.data.database

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import niaromi.core.common.extensions.EMPTY
import niaromi.data.Database
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

@Inject
class BenchmarkDatabaseSeeder(
    private val database: Database,
) {
    suspend fun seed(count: Int, onCover: (coverUrl: String, index: Int) -> Unit): Int = withContext(Dispatchers.IO) {
        val existing = database.mangaQueries.getFavorites().awaitAsList().size
        if (existing >= count) return@withContext existing

        val now = Clock.System.now()
        val favoriteAt = now - 10.days
        val genres = listOf("Action", "Fantasy", "Comedy", "Drama", "Sci-Fi", "Adventure", "Mystery", "Romance")
        val categoryNames = listOf("Reading", "Favorites", "Completed", "Plan to Read")

        database.transaction {
            val categoryIds = categoryNames.map { name ->
                val found = database.categoryQueries.getCategories().awaitAsList().firstOrNull { it.name == name }
                if (found != null) {
                    found.id
                } else {
                    database.categoryQueries.insert(name = name, flags = 0L)
                    database.categoryQueries.getCategories().awaitAsList().first { it.name == name }.id
                }
            }

            for (i in existing until count) {
                val url = "https://benchmark.invalid/manga/$i"
                val coverUrl = "https://benchmark.invalid/cover/$i.jpg"
                val genre = genres[i % genres.size]
                val mangaId = database.mangaQueries.insertReturningId(
                    sourceId = 0L,
                    remoteUrl = url,
                    remoteTitle = "Benchmark Title ${i.toString().padStart(3, '0')} ($genre)",
                    remoteAuthor = "Author ${i % 25}",
                    remoteArtist = "Artist ${i % 25}",
                    remoteDescription = "Benchmark test description for title $i",
                    remoteGenre = listOf(genre, genres[(i + 2) % genres.size]),
                    remoteStatus = (i % 3).toLong(),
                    remoteCover = coverUrl,
                    remoteUpdateStrategy = UpdateStrategy.ALWAYS_UPDATE,
                    remoteMemo = JsonObject.EMPTY,
                    userFavoriteAt = favoriteAt,
                    userNotes = "",
                    userReaderFlags = 0L,
                    userChapterFlags = 0L,
                    stateChapterLastUpdate = now - (i % 7).days,
                    stateChapterNextUpdate = null,
                    stateChapterFetchInterval = 7L,
                    stateCoverLastModified = now,
                    stateInitialized = true,
                    userPrimaryGenre = genre,
                ).awaitAsOne()

                database.manga_categoryQueries.insert(
                    mangaId = mangaId,
                    categoryId = categoryIds[i % categoryIds.size],
                )

                val isRecentUpdate = i < 20
                val chapterCount = 8 + (i % 15)
                var firstUnreadId: Long? = null
                for (c in 1..chapterCount) {
                    val fetchAt = if (isRecentUpdate && c > chapterCount - 2) {
                        now - (i + 1).hours
                    } else {
                        favoriteAt - 1.days
                    }
                    val read = c <= 3
                    val chapterId = database.chapterQueries.insertReturningId(
                        mangaId = mangaId,
                        remoteUrl = "$url/ch/$c",
                        remoteName = "Chapter $c",
                        remoteScanlator = "BenchScans",
                        remoteChapterNumber = c.toDouble(),
                        remoteDateUpload = fetchAt,
                        remoteOrder = c.toLong(),
                        remoteMemo = JsonObject.EMPTY,
                        userRead = read,
                        userBookmark = false,
                        userLastPageRead = if (read) 20 else 0,
                        stateDateFetch = fetchAt,
                    ).awaitAsOneOrNull()
                    if (!read && firstUnreadId == null) {
                        firstUnreadId = chapterId
                    }
                }
                if (firstUnreadId != null && i % 2 == 0) {
                    database.historyQueries.upsert(
                        chapterId = firstUnreadId,
                        readAt = now - (i % 48 + 25).hours,
                        readDuration = 60_000L,
                    )
                }

                onCover(coverUrl, i)
            }
        }
        count
    }
}
