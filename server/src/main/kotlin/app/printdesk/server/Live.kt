package app.printdesk.server

import app.printdesk.live.LiveMessage
import app.printdesk.live.NotificationKind
import app.printdesk.model.ApiError
import app.printdesk.model.JobPrint
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintStatus
import app.printdesk.model.SliceOn
import app.printdesk.model.StatusSource
import app.printdesk.model.plateWords
import app.printdesk.status.MachineStatus
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.isSuccess
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.hooks.ResponseSent
import io.ktor.server.application.install
import io.ktor.server.auth.AuthenticationChecked
import io.ktor.server.auth.principal
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.method
import io.ktor.server.routing.route
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Everyone listening over a live connection, and what they are told (D108). Telling never waits: each
 * listener has a queue of its own, and one that lets it fill up is dropped. It reads everything again
 * when it is back, so nothing is kept for it.
 */
class LiveHub(
  private val clock: () -> Long,
  private val queueSize: Int = 256,
  /** After this a listener has to connect again, and so show that it may still listen. */
  val listenFor: Duration = 12.hours,
) {
  /** The state of the machines, for someone who has just connected. */
  var machineStatuses: () -> List<MachineStatus> = { emptyList() }

  private val listeners = mutableSetOf<Listener>()

  inner class Listener internal constructor(val tokenId: String?) {
    /** Closed once the listener is dropped. */
    internal val queue = Channel<String>(queueSize)
    internal var onDrop: () -> Unit = {}

    internal fun offer(text: String): Boolean = queue.trySend(text).isSuccess
  }

  val listenerCount: Int get() = synchronized(listeners) { listeners.size }

  fun publish(message: LiveMessage) {
    val text = LiveMessage.encode(message)
    val dropped = synchronized(listeners) {
      listeners.filterNot { it.offer(text) }.also { listeners.removeAll(it.toSet()) }
    }
    dropped.forEach { it.drop() }
  }

  /** Ends the connections made with a token that has just been revoked. */
  fun tokenRevoked(tokenId: String) {
    val dropped = synchronized(listeners) { listeners.filter { it.tokenId == tokenId }.also { listeners.removeAll(it.toSet()) } }
    dropped.forEach { it.drop() }
  }

  private fun Listener.drop() {
    queue.close()
    onDrop()
  }

  /** The hello and the statuses are queued in one step with joining, so that no change falls in between. */
  internal fun join(tokenId: String?, onDrop: () -> Unit): Listener = Listener(tokenId).also { listener ->
    listener.onDrop = onDrop
    synchronized(listeners) {
      listener.offer(LiveMessage.encode(LiveMessage.Hello(clock())))
      machineStatuses().forEach { listener.offer(LiveMessage.encode(LiveMessage.MachineStatusChanged(it))) }
      listeners += listener
    }
  }

  internal fun leave(listener: Listener) {
    synchronized(listeners) { listeners -= listener }
  }

  /** Tells of a job that was made, changed or deleted, and of what in it a person may want to know. */
  fun jobChanged(before: PrintJob?, after: PrintJob?) {
    val job = after ?: before ?: return
    publish(LiveMessage.JobChanged(job.id, job.projectId, deleted = after == null))
    if (before == null || after == null) return
    val was = before.prints.associateBy { it.id }
    for (print in after.prints) {
      if (print.status == was[print.id]?.status || print.statusSource != StatusSource.MACHINE) continue
      when (print.status) {
        PrintStatus.DONE -> publish(notification(NotificationKind.PRINT_FINISHED, after, print, "Finished printing"))
        PrintStatus.ATTENTION -> publish(notification(NotificationKind.PRINT_NEEDS_ATTENTION, after, print, print.message ?: "Stopped on the printer"))
        else -> Unit
      }
    }
    // A desktop that fails to slice says so itself, and what a person set they know.
    val unsliced = after.prints.filter { it.status == PrintStatus.FAILED && was[it.id]?.status != PrintStatus.FAILED && it.sliceOn == SliceOn.SERVER && it.statusSource == StatusSource.DESKTOP }
    for (copies in unsliced.groupBy { it.plateId to it.printerId }.values) {
      val print = copies.first()
      publish(notification(NotificationKind.SLICE_FAILED, after, print, "Could not be sliced for ${print.printerName}" + print.message?.let { ": $it" }.orEmpty(), copies.size))
    }
    // Done for a job is every print done or cancelled, with at least one done.
    if (after.status == PrintStatus.DONE && before.status != PrintStatus.DONE) {
      publish(notification(NotificationKind.JOB_FINISHED, after, null, if (after.prints.size == 1) "The print is done" else "All prints are done"))
    }
  }

  private fun notification(kind: NotificationKind, job: PrintJob, print: JobPrint?, message: String, copies: Int = 1) = LiveMessage.Notification(
    id = UUID.randomUUID().toString(), kind = kind, jobId = job.id, jobName = job.name, projectId = job.projectId,
    printId = print?.id.takeIf { copies == 1 }, plateName = print?.plateWords, copy = print?.copy.takeIf { copies == 1 },
    machineName = print?.machineName.takeIf { kind != NotificationKind.SLICE_FAILED },
    message = message, atEpochMillis = clock(),
  )
}

/** `GET /live`, for a caller that the routes around it have let in. */
fun Route.live(hub: LiveHub, publicUrl: String) {
  route("/live") {
    install(OwnPagesOnly(publicUrl))
    method(HttpMethod.Get) { webSocket { listen(hub) } }
  }
}

private suspend fun DefaultWebSocketServerSession.listen(hub: LiveHub) {
  val session = this
  val listener = hub.join(call.principal<Caller>()?.tokenId) {
    // Not closed politely: what has yet to be sent is what the other side is not taking.
    session.cancel("dropped")
  }
  try {
    val isOver = withTimeoutOrNull(hub.listenFor) {
      coroutineScope {
        val sending = launch { for (text in listener.queue) outgoing.send(Frame.Text(text)) }
        // Clients only listen. Anything they say is passed over, and the end of it is them leaving.
        incoming.consumeEach {}
        sending.cancel()
      }
    } == null
    if (isOver) close(CloseReason(CloseReason.Codes.SERVICE_RESTART, "connect again"))
  } finally {
    hub.leave(listener)
  }
}

/**
 * A browser sends the session's cookie along when any page opens a live connection, and unlike other
 * requests does not keep the answer from that page. So a page must be this server's own. Tokens are
 * not sent by browsers on their own, so those callers can come from anywhere.
 */
internal fun OwnPagesOnly(publicUrl: String) = createRouteScopedPlugin("OwnPagesOnly") {
  val own = originOf(publicUrl)
  on(AuthenticationChecked) { call ->
    val origin = call.request.headers[HttpHeaders.Origin]
    if (origin == null || call.principal<Caller>()?.via != Caller.Via.SESSION) return@on
    val isOwn = originOf(origin)?.equals(own) == true || origin.substringAfter("://") == call.request.headers[HttpHeaders.Host]
    if (!isOwn) call.respond(HttpStatusCode.Forbidden, ApiError("only this server's own pages can listen with a browser session"))
  }
}

/** Null for what names no place, such as the "null" a sandboxed page sends, which would be read as a path here. */
private fun originOf(url: String): String? = if ("://" !in url) null else try {
  Url(url).let { "${it.protocol.name}://${it.host}:${it.port}".lowercase() }
} catch (_: Exception) {
  null
}

/**
 * What to tell everyone after a request that changed something, by its method and its path under
 * `/api/v1`. Kept as one list beside the routes, so that no route can forget; a test holds it against
 * all of them.
 */
object Notices {
  private class Rule(pattern: String, val messages: (List<String>) -> List<LiveMessage>) {
    val regex = Regex(pattern.replace("*", "([^/]+)"))
  }

  private fun settings(path: String) = Rule(path) { listOf(LiveMessage.SettingsChanged) }

  private val rules = listOf(
    Rule("POST /imports/*/confirm") { listOf(LiveMessage.ProjectsChanged) },
    Rule("PUT /projects/order") { listOf(LiveMessage.ProjectsChanged) },
    Rule("PUT /projects/*/name") { (id) -> listOf(LiveMessage.ProjectsChanged, LiveMessage.ProjectChanged(id)) },
    Rule("DELETE /projects/*") { (id) -> listOf(LiveMessage.ProjectsChanged, LiveMessage.ProjectChanged(id, deleted = true)) },
    Rule("POST /projects/*/versions") { (id) -> listOf(LiveMessage.ProjectChanged(id)) },
    Rule("PUT /projects/*/(?:options|recipes|seams)") { (id) -> listOf(LiveMessage.ProjectChanged(id)) },
    Rule("POST /projects/*/colorways") { (id) -> listOf(LiveMessage.ProjectChanged(id)) },
    Rule("(?:PUT|DELETE) /projects/*/colorways/*") { (id) -> listOf(LiveMessage.ProjectChanged(id)) },
    Rule("POST /machines") { listOf(LiveMessage.MachinesChanged) },
    Rule("(?:PUT|DELETE) /machines/*") { listOf(LiveMessage.MachinesChanged) },
    Rule("PUT /machines/*/(?:lan-send|camera)") { listOf(LiveMessage.MachinesChanged) },
    settings("POST /(?:printers|materials|colors|recipes|presets)"),
    settings("(?:PUT|DELETE) /(?:printers|materials|colors|recipes)/*"),
    settings("POST /catalog/lines/*/colors"),
    settings("PUT /slicing"),
  )

  /** Empty for a request that changes nothing anyone else is shown, and for jobs: [PrintJobs] tells of those itself. */
  fun of(method: HttpMethod, path: String): List<LiveMessage> {
    val request = "${method.value} $path"
    return rules.firstNotNullOfOrNull { rule -> rule.regex.matchEntire(request)?.let { rule.messages(it.groupValues.drop(1)) } }.orEmpty()
  }
}

/** Tells everyone listening of each change made through the routes this is installed on, once it has been answered. */
fun Route.tellOfChanges(hub: LiveHub, prefix: String) {
  install(
    createRouteScopedPlugin("TellOfChanges") {
      on(ResponseSent) { call ->
        if (call.hasSucceeded()) Notices.of(call.request.httpMethod, call.request.path().removePrefix(prefix)).forEach(hub::publish)
      }
    },
  )
}

private fun ApplicationCall.hasSucceeded() = response.status()?.isSuccess() == true
