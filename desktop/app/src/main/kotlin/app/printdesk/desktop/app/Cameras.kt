package app.printdesk.desktop.app

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.printdesk.live.CameraEvent
import app.printdesk.status.Camera
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** What the machines' cameras show (D121), for whatever screen asks. Nothing of it is written to this computer's disk. */
class Cameras(private val services: Services) {
  /** The newest picture of a camera, or [why] there is none. */
  class Still(val picture: ImageBitmap?, val takenAt: Long?, val why: String?)

  sealed interface Seen {
    class Said(val camera: Camera) : Seen
    class Picture(val image: ImageBitmap) : Seen
    data object Cut : Seen
  }

  private val stills = mutableStateMapOf<String, Still>()

  fun still(machineId: String): Still? = stills[machineId]

  fun forget() = stills.clear()

  /** Keeps the still of a machine recent for as long as this runs. Each new one has the server connect to the printer. */
  suspend fun keepStill(machineId: String) {
    while (true) {
      refreshStill(machineId)
      delay(STILL_EVERY)
    }
  }

  private suspend fun refreshStill(machineId: String) {
    val session = services.session ?: return
    val still = try {
      val found = runInterruptible(services.io) { session.machines.cameraStill(machineId) }
      val picture = found.bytes?.let { decode(it) }
      Still(picture, found.takenAt.takeIf { picture != null }, found.why ?: if (picture == null) "The camera's picture could not be read." else null)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      Still(null, null, "The server could not be asked for a picture.")
    }
    // An old picture that says how old it is beats none.
    if (services.session === session && (still.picture != null || stills[machineId]?.picture == null)) stills[machineId] = still
  }

  /** Looks through a camera for as long as it is collected. Who takes too long misses pictures. */
  fun watch(machineId: String): Flow<Seen> {
    val session = services.session ?: return emptyFlow()
    return channelFlow {
      services.cameraFor(session.connection, machineId).collect { event ->
        when (event) {
          is CameraEvent.Said -> send(Seen.Said(event.camera))
          is CameraEvent.Part -> decode(event.bytes)?.let { send(Seen.Picture(it)) }
          CameraEvent.Cut -> send(Seen.Cut)
        }
      }
    }.buffer(1)
  }

  private suspend fun decode(bytes: ByteArray): ImageBitmap? = withContext(services.io) {
    try {
      org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
    } catch (_: Exception) {
      null
    }
  }

  private companion object {
    val STILL_EVERY = 2.minutes
  }
}
