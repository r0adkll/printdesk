package app.printdesk.live

import app.printdesk.status.Camera
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * What the server says in the text frames of a camera's connection (D121), one JSON object each,
 * told apart by its `type`. The pictures are in the binary frames between them. `docs/CAMERAS.md`
 * describes both for clients that are not written in Kotlin.
 */
@Serializable
sealed interface CameraMessage {

  /** Always the first, and again whenever the camera's state changes. */
  @Serializable
  @SerialName("state")
  data class State(val camera: Camera) : CameraMessage

  companion object {
    private val json = Json {
      ignoreUnknownKeys = true
      encodeDefaults = true
    }

    fun encode(message: CameraMessage): String = json.encodeToString(serializer(), message)

    /** Null for a message of a type or shape this version does not know, which is to be passed over. */
    fun decode(text: String): CameraMessage? = try {
      json.decodeFromString(serializer(), text)
    } catch (_: SerializationException) {
      null
    }
  }
}
