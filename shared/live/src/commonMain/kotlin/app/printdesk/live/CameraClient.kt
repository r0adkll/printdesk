package app.printdesk.live

import app.printdesk.status.Camera
import app.printdesk.status.CameraState
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.bearerAuth
import io.ktor.http.encodeURLPathPart
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow

/** What watching a camera brings. */
sealed interface CameraEvent {
  /** How the camera stands. */
  data class Said(val camera: Camera) : CameraEvent

  /** Video comes, and the next [Part] is what it starts with. */
  data class Video(val width: Int, val height: Int) : CameraEvent

  /** A piece of what it sends, as the server passed it on. */
  class Part(val bytes: ByteArray) : CameraEvent

  /** The server cannot be heard, and is being tried again. */
  data object Cut : CameraEvent
}

/**
 * Watches machines' cameras through the server (D121). [http] is as for [LiveClient].
 */
class CameraClient(
  server: String,
  private val token: String,
  private val http: HttpClient,
  private val retryFirst: Duration = 1.seconds,
  private val retryAtMost: Duration = 30.seconds,
) {
  private val machines = server.trimEnd('/').replaceFirst(Regex("^http", RegexOption.IGNORE_CASE), "ws") + "/api/v1/machines/"

  /** Watches for as long as it is collected. It ends by itself when there is no more to come until someone asks again. */
  fun watch(machineId: String): Flow<CameraEvent> = channelFlow {
    var failures = 0
    while (true) {
      var last: CameraState? = null
      try {
        http.webSocket(machines + machineId.encodeURLPathPart() + "/camera/live", request = { bearerAuth(token) }) {
          for (frame in incoming) {
            failures = 0
            when (frame) {
              is Frame.Binary -> send(CameraEvent.Part(frame.readBytes()))
              is Frame.Text -> when (val message = CameraMessage.decode(frame.readText())) {
                is CameraMessage.State -> {
                  last = message.camera.state
                  send(CameraEvent.Said(message.camera))
                }
                is CameraMessage.Video -> send(CameraEvent.Video(message.width, message.height))
                null -> Unit
              }
              else -> Unit
            }
          }
        }
      } catch (_: Exception) {
        // A connection that ends can look like a cancellation. Only this one being cancelled is one.
        currentCoroutineContext().ensureActive()
      }
      if (last in FINAL) return@channelFlow
      send(CameraEvent.Cut)
      delay(minOf(retryFirst * (1 shl failures.coerceAtMost(MAX_DOUBLINGS)), retryAtMost) * Random.nextDouble(0.5, 1.0))
      failures++
    }
  }

  private companion object {
    val FINAL = setOf(CameraState.OFF, CameraState.TOO_MANY, CameraState.PAUSED)
    const val MAX_DOUBLINGS = 10
  }
}
