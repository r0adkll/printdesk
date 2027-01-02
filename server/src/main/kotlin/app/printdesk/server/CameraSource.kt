package app.printdesk.server

import app.printdesk.server.CameraProblem.Kind
import app.printdesk.status.CameraKind
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Looks through a printer's camera (D121). It only ever receives: nothing on the printer is changed. */
interface CameraSource {
  /**
   * Connects once and passes on what the camera sends until that ends, and then answers why it did.
   * When cancelled, the connection is closed before this returns: some printers give their camera to
   * one connection only, and would keep it for a dead one.
   */
  suspend fun watch(target: PrinterTarget, kind: CameraKind, seen: (CameraPart) -> Unit): CameraProblem
}

/** A piece of what a camera sends. */
sealed interface CameraPart {
  val bytes: ByteArray

  /** A whole picture, as JPEG. */
  class Picture(override val bytes: ByteArray) : CameraPart

  /** What a player needs before any [VideoPicture]. It comes again when the video changes. */
  class VideoStart(override val bytes: ByteArray, val codec: String, val width: Int, val height: Int) : CameraPart

  /** One picture of a video, which most often builds on those before it. */
  class VideoPicture(override val bytes: ByteArray, val isKey: Boolean, private val sample: ByteArray, private val duration: Int) : CameraPart {
    /** A file that shows this picture and nothing else, which has to be a key one. */
    fun alone(start: VideoStart): ByteArray = start.bytes + Mp4.fragment(1, 0, duration, sample, true)
  }
}

/** Why a camera shows nothing. [message] is plain enough to show, and holds no address, serial or access code. */
class CameraProblem(val kind: Kind, val message: String) {
  enum class Kind {
    UNREACHABLE,
    NOT_TRUSTED,

    /** The printer said no to the access code. */
    REFUSED,

    /** The printer ended the connection after the sign-in without a word, which can be a wrong code or another viewer. */
    TURNED_AWAY,
    OFF_ON_PRINTER,
    NOT_SUPPORTED,
    DROPPED,
  }
}

class CameraPatience(
  /** Applies to each step on its own: the socket, the TLS handshake, each answer. */
  val step: Duration = 8.seconds,
  /** How long a connected camera can go without a whole picture. */
  val picture: Duration = 20.seconds,
)

/** The real thing. Each connection is one blocking thread, off the pools that the rest of the server works on. */
class PrinterCameras(
  private val patience: CameraPatience = CameraPatience(),
  private val authorities: PrinterAuthorities = PrinterAuthorities.bundled,
  private val framesPort: Int = FRAMES_PORT,
  private val videoPort: Int = VIDEO_PORT,
) : CameraSource {
  private val threads = Dispatchers.IO.limitedParallelism(MAX_CONNECTIONS, "cameras")

  override suspend fun watch(target: PrinterTarget, kind: CameraKind, seen: (CameraPart) -> Unit): CameraProblem = when (kind) {
    CameraKind.FRAMES -> CameraConnection(target.at(framesPort), authorities, patience).run(threads) { it.pictures(seen) }
    CameraKind.VIDEO -> CameraConnection(target.at(videoPort), authorities, patience).run(threads) { it.video(seen) }
  }

  private fun PrinterTarget.at(port: Int) = PrinterTarget(host, serial, accessCode, port, pinnedSha256)

  companion object {
    const val FRAMES_PORT = 6000
    const val VIDEO_PORT = 322

    /** More than there are ever cameras at once, as one that is being closed still counts. */
    private const val MAX_CONNECTIONS = 16
  }
}

/** One connection to a camera, which is TLS with the printer's own certificate on every model. */
internal class CameraConnection(val target: PrinterTarget, authorities: PrinterAuthorities, private val patience: CameraPatience) : Closeable {
  private val trust = PrinterTrustManager(target, authorities)
  private val sockets = mutableListOf<Socket>()
  private val started = TimeSource.Monotonic.markNow()
  @Volatile private var lastPicture = Duration.ZERO
  @Volatile private var hasSignedIn = false
  @Volatile private var isStalled = false
  private var isAborted = false

  /** Whether this side closed it, so that its end says nothing about the printer. */
  val isGivenUp: Boolean get() = synchronized(sockets) { isAborted }

  /** Each whole picture says so, since a camera that only keeps its connection up is as good as gone. */
  fun hasPicture() {
    lastPicture = started.elapsedNow()
  }

  /** From here on an end of the connection is not about reaching it. */
  fun signedIn() {
    hasSignedIn = true
    hasPicture()
  }

  /** Does [work] on a thread of [threads]. That cannot be interrupted, but ends when the sockets are closed. */
  suspend fun run(threads: CoroutineDispatcher, work: (CameraConnection) -> CameraProblem): CameraProblem = coroutineScope {
    val working = async(threads) { runCatching { use(work) } }
    val watching = launch {
      while (true) {
        delay(WATCH_EVERY)
        // Before the sign-in every step has its own limit, and this is for a printer that answers each just in time.
        if (started.elapsedNow() - lastPicture > patience.picture + (if (hasSignedIn) Duration.ZERO else patience.step)) {
          isStalled = true
          abort()
        }
      }
    }
    try {
      working.await().getOrElse { if (it is IOException) problem(it) else throw it }
    } catch (e: CancellationException) {
      abort()
      throw e
    } finally {
      watching.cancel()
    }
  }

  fun open(): SSLSocket {
    val plain = kept(Socket())
    plain.connect(InetSocketAddress(InetAddress.getByName(target.host), target.port), patience.step.millis)
    plain.soTimeout = patience.step.millis
    val tls = SSLContext.getInstance("TLSv1.2").apply { init(null, arrayOf(trust), null) }
    // Named after the serial, so that no server name is sent, as for the status (see MqttPrinterStatus).
    val secured = kept(tls.socketFactory.createSocket(plain, target.serial, target.port, true) as SSLSocket)
    secured.enabledProtocols = arrayOf("TLSv1.2")
    secured.startHandshake()
    return secured
  }

  private fun <T : Socket> kept(socket: T): T = socket.also {
    synchronized(sockets) {
      if (isAborted) throw IOException("aborted")
      sockets += socket
    }
  }

  private fun problem(e: IOException): CameraProblem = when {
    trust.isPinBroken || trust.presented?.isForSerial == false ->
      CameraProblem(Kind.NOT_TRUSTED, "The camera shows another certificate than the printer that was added. The access code was not sent.")
    trust.isIssuerRefused -> CameraProblem(Kind.NOT_TRUSTED, "No known authority issued the camera's certificate. The access code was not sent.")
    hasSignedIn -> CameraProblem(Kind.DROPPED, if (isStalled || e is SocketTimeoutException) "The camera stopped sending pictures." else "The camera's connection broke.")
    e is UnknownHostException -> CameraProblem(Kind.UNREACHABLE, "There is no address for the printer's name.")
    e is ConnectException && e.message.orEmpty().contains("refused", ignoreCase = true) ->
      CameraProblem(Kind.UNREACHABLE, "The printer does not offer its camera on port ${target.port}, or a firewall turned the connection away.")
    e is ConnectException || e is NoRouteToHostException || e is SocketTimeoutException || isStalled ->
      CameraProblem(Kind.UNREACHABLE, "The printer does not answer on port ${target.port}. It may be switched off, or a firewall is in the way.")
    e is SSLException || e is EOFException || trust.presented == null ->
      CameraProblem(Kind.UNREACHABLE, "The printer answers on port ${target.port}, but makes no secure connection there.")
    else -> CameraProblem(Kind.DROPPED, "The camera's connection broke.")
  }

  private fun abort() {
    synchronized(sockets) { isAborted = true }
    close()
  }

  /** Those underneath first: closing a TLS connection would wait for its last words to be taken. */
  override fun close() = synchronized(sockets) { sockets.toList() }.sortedBy { it is SSLSocket }.forEach {
    try {
      it.close()
    } catch (_: IOException) {
      // It is no longer wanted either way.
    }
  }

  private val Duration.millis get() = inWholeMilliseconds.toInt()

  private companion object {
    val WATCH_EVERY = 250.milliseconds
  }
}
