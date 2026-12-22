// Adapted from https://github.com/aniyomiorg/aniyomi (9741444)
// Copyright Javier Tomás, Mihon Open Source Project and Aniyomi Open Source Project, Apache-2.0
@file:Suppress("PropertyName")

package eu.kanade.tachiyomi.animesource.model

import kotlinx.serialization.json.JsonObject

class SEpisodeImpl : SEpisode {

    override lateinit var url: String

    override lateinit var name: String

    override var episode_number: Float = -1f

    override var fillermark: Boolean = false

    override var scanlator: String? = null

    override var date_upload: Long = 0

    override var summary: String? = null

    override var preview_url: String? = null

    override var memo: JsonObject = JsonObject(emptyMap())
}
