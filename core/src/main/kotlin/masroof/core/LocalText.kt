package masroof.core

import kotlinx.serialization.Serializable

/** A name in both languages of the app. */
@Serializable
data class LocalText(
    val en: String,
    val ar: String,
)
