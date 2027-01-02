package app.printdesk.desktop.app

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.printdesk.live.CameraEvent
import app.printdesk.live.CameraVideo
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

    /** It sends video this computer cannot show. */
    data object Unplayable : Seen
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
      Still(picture, found.takenAt.takeIf { picture != null }, found.why ?: if (picture == null) "The camera's picture could not be read on this computer." else null)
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
      var video: VideoDecoder? = null
      var isStart = false
      var isVideo = false
      try {
        services.cameraFor(session.connection, machineId).collect { event ->
          when (event) {
            is CameraEvent.Said -> send(Seen.Said(event.camera))
            is CameraEvent.Video -> {
              isVideo = true
              isStart = true
            }
            is CameraEvent.Part -> if (isStart) {
              isStart = false
              video?.close()
              video = withContext(services.io) { CameraVideo.start(event.bytes)?.let(services.videoDecoder) }
              if (video == null) send(Seen.Unplayable)
            } else {
              val picture = if (isVideo) video?.let { decoder -> withContext(services.io) { CameraVideo.sample(event.bytes)?.let(decoder::decode) } } else decode(event.bytes)
              if (picture != null) send(Seen.Picture(picture))
            }
            CameraEvent.Cut -> send(Seen.Cut)
          }
        }
      } finally {
        video?.close()
      }
    }.buffer(1)
  }

  private suspend fun decode(bytes: ByteArray): ImageBitmap? = withContext(services.io) {
    try {
      // The still of a camera that sends video is a video of one picture.
      val start = CameraVideo.start(bytes)
      if (start == null) org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
      else services.videoDecoder(start)?.use { decoder -> CameraVideo.sample(bytes)?.let(decoder::decode) }
    } catch (_: Exception) {
      null
    }
  }

  private companion object {
    val STILL_EVERY = 2.minutes
  }
}
