package app.printdesk.live

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withTimeoutOrNull

/** What listening to the server brings: its messages, and how the connection itself is doing. */
sealed interface LiveEvent {
  /**
   * Listening. Messages sent before this were missed, so read again whatever is on show. That is as
   * true of the first connection as of one [again] after a break.
   */
  data class Connected(val again: Boolean, val hello: LiveMessage.Hello) : LiveEvent

  data class Received(val message: LiveMessage) : LiveEvent

  /** Not listening, and trying again by itself. Said once for a break, not for every attempt. */
  data object Disconnected : LiveEvent

  /** The server does not accept the token. The last event: there is no use in trying again with it. */
  data object Refused : LiveEvent
}

/**
 * Listens to a server's live connection (D108) and keeps it up. [http] must have Ktor's `WebSockets`
 * plugin and notice by itself when the other side is gone, by pinging; on the JVM, `liveHttpClient`
 * makes one. It is left open for its owner to close.
 */
class LiveClient(
  server: String,
  private val token: String,
  private val http: HttpClient,
  private val retryFirst: Duration = 1.seconds,
  private val retryAtMost: Duration = 60.seconds,
) {
  private val api = server.trimEnd('/') + "/api/v1"
  private val live = when {
    api.startsWith("https://", ignoreCase = true) -> "wss://" + api.drop("https://".length)
    api.startsWith("http://", ignoreCase = true) -> "ws://" + api.drop("http://".length)
    else -> throw IllegalArgumentException("a server's address starts with http:// or https://")
  } + "/live"

  /** Connects when collected, and disconnects when that is cancelled. Each collector has its own connection. */
  val events: Flow<LiveEvent> = channelFlow {
    val out: SendChannel<LiveEvent> = this
    var hasConnected = false
    var failures = 0
    while (true) {
      var connectedAt: TimeSource.Monotonic.ValueTimeMark? = null
      try {
        http.webSocket(live, request = { bearerAuth(token) }) {
          for (frame in incoming) {
            val message = (frame as? Frame.Text)?.let { LiveMessage.decode(it.readText()) } ?: continue
            if (message is LiveMessage.Hello) {
              connectedAt = TimeSource.Monotonic.markNow()
              out.send(LiveEvent.Connected(again = hasConnected, message))
              hasConnected = true
            } else {
              out.send(LiveEvent.Received(message))
            }
          }
        }
      } catch (e: Exception) {
        // A connection that ends can look like a cancellation. Only this one being cancelled is one.
        currentCoroutineContext().ensureActive()
        if (e !is CancellationException && connectedAt == null && isTokenRefused()) {
          out.send(LiveEvent.Refused)
          return@channelFlow
        }
      }
      if (connectedAt != null || (failures == 0 && !hasConnected)) out.send(LiveEvent.Disconnected)
      // One that held for a while earns a quick retry; a server that hangs up at once does not.
      failures = if ((connectedAt?.elapsedNow() ?: Duration.ZERO) >= HELD) 1 else failures + 1
      delay(pause(failures))
    }
  }

  /** Asked over plain HTTP, as what is known of a refused upgrade differs between platforms. */
  private suspend fun isTokenRefused(): Boolean = try {
    withTimeoutOrNull(CHECK_WITHIN) { http.get("$api/me") { bearerAuth(token) }.status } == HttpStatusCode.Unauthorized
  } catch (_: Exception) {
    currentCoroutineContext().ensureActive()
    false
  }

  /** Doubling, with some chance in it so that clients do not all come back at the same moment. */
  private fun pause(failures: Int): Duration {
    val longest = minOf(retryFirst * (1 shl (failures - 1).coerceAtMost(MAX_DOUBLINGS)), retryAtMost)
    return longest * Random.nextDouble(0.5, 1.0)
  }

  private companion object {
    val HELD = 30.seconds
    val CHECK_WITHIN = 10.seconds
    const val MAX_DOUBLINGS = 10
  }
}
