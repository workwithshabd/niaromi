// Adapted from https://github.com/aniyomiorg/aniyomi (9741444)
// Copyright Javier Tomás, Mihon Open Source Project and Aniyomi Open Source Project, Apache-2.0
package eu.kanade.tachiyomi.animesource.online

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode

interface ResolvableAnimeSource : AnimeSource {

    fun getUriType(uri: String): UriType

    suspend fun getAnime(uri: String): SAnime?

    suspend fun getEpisode(uri: String): SEpisode?
}

sealed interface UriType {
    data object Anime : UriType
    data object Episode : UriType
    data object Unknown : UriType
}
