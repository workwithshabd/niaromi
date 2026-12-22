// Adapted from https://github.com/aniyomiorg/aniyomi (9741444)
// Copyright Javier Tomás, Mihon Open Source Project and Aniyomi Open Source Project, Apache-2.0
@file:Suppress("PropertyName")

package eu.kanade.tachiyomi.animesource.model

import kotlinx.serialization.json.JsonObject
import java.io.Serializable

interface SEpisode : Serializable {

    var url: String

    var name: String

    var episode_number: Float

    var fillermark: Boolean

    var scanlator: String?

    var date_upload: Long

    var summary: String?

    var preview_url: String?

    var memo: JsonObject

    fun copyFrom(other: SEpisode) {
        name = other.name
        url = other.url
        date_upload = other.date_upload
        episode_number = other.episode_number
        fillermark = other.fillermark
        scanlator = other.scanlator
        summary = other.summary
        preview_url = other.preview_url
        memo = other.memo
    }

    companion object {
        fun create(): SEpisode {
            return SEpisodeImpl()
        }
    }
}
