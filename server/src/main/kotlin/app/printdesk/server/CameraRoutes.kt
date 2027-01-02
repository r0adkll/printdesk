package app.printdesk.server

import app.printdesk.live.CameraMessage
import app.printdesk.model.ApiError
import app.printdesk.status.Camera
import app.printdesk.status.SaveCamera
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.auth.AuthenticationChecked
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.method
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** When a still was taken, in milliseconds since 1970. */
const val TAKEN_AT = "Printdesk-Taken-At"

/** A machine's camera (D121), for a caller that the routes around it have let in. */
fun Route.cameras(cameras: Cameras, publicUrl: String) {
  route("/machines/{id}/camera") {
    get { call.respondCamera(cameras.camera(call.machineId)) }
    put { call.respondCamera(cameras.switch(call.machineId, call.receive<SaveCamera>().enabled)) }
    // Connects once, and answers how that went.
    post("/test") { call.respondCamera(cameras.test(call.machineId)) }
    get("/still") {
      val camera = cameras.camera(call.machineId) ?: return@get call.respondCamera(null)
      val still = cameras.still(camera.machineId)
      call.response.header(HttpHeaders.CacheControl, CacheControl.NoStore(null).toString())
      if (still == null) return@get call.respond(HttpStatusCode.Conflict, ApiError(cameras.whyNoStill(camera.machineId) ?: "no such machine"))
      call.response.header(TAKEN_AT, still.takenAt.toString())
      call.respondBytes(still.bytes, ContentType.parse(still.contentType))
    }
    route("/live") {
      install(OwnPagesOnly(publicUrl))
      install(KnownMachinesOnly(cameras))
      method(HttpMethod.Get) { webSocket { show(cameras) } }
    }
  }
}

private val ApplicationCall.machineId get() = parameters["id"].orEmpty()

private suspend fun ApplicationCall.respondCamera(camera: Camera?) {
  if (camera == null) respond(HttpStatusCode.NotFound, ApiError("no such machine")) else respond(camera)
}

/** Once a WebSocket is open it is too late for a 404. */
private fun KnownMachinesOnly(cameras: Cameras) = createRouteScopedPlugin("KnownMachinesOnly") {
  on(AuthenticationChecked) { call ->
    if (call.response.status() == null && call.principal<Caller>() != null && cameras.camera(call.machineId) == null) call.respondCamera(null)
  }
}

private suspend fun DefaultWebSocketServerSession.show(cameras: Cameras) {
  val machineId = call.machineId
  val viewer = cameras.join(machineId, call.principal<Caller>()?.tokenId) ?: return
  suspend fun say(camera: Camera) = outgoing.send(Frame.Text(CameraMessage.encode(CameraMessage.State(camera))))
  try {
    val isOver = withTimeoutOrNull(cameras.watchFor) {
      coroutineScope {
        val leaving = launch {
          // Who watches only watches. Anything they say is passed over, and the end of it is them leaving.
          incoming.consumeEach {}
          viewer.end(null)
        }
        while (true) {
          when (val next = viewer.next() ?: break) {
            is Cameras.Viewer.Next.State -> say(next.camera)
            is Cameras.Viewer.Next.Part -> {
              val part = next.part
              if (part is CameraPart.VideoStart) outgoing.send(Frame.Text(CameraMessage.encode(CameraMessage.Video(part.codec, part.width, part.height))))
              outgoing.send(Frame.Binary(true, part.bytes))
            }
          }
        }
        leaving.cancel()
      }
    } == null
    if (isOver) cameras.paused(machineId)?.let { say(it) }
    close(CloseReason(CloseReason.Codes.NORMAL, "that was all"))
  } finally {
    cameras.leave(viewer)
  }
}
