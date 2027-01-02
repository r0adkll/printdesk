package app.printdesk.server

import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** What the simulated cameras show: a drawn printer whose part grows, with a number so that pictures can be told apart. */
object DrawnScene {
  fun image(number: Int, width: Int = 640, height: Int = 360): BufferedImage = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).also { image ->
    image.createGraphics().run {
      setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      scale(width / 640.0, height / 360.0)
      color = Color(0x20262B); fillRect(0, 0, 640, 360)
      color = Color(0x2D353C); fillRect(60, 30, 520, 290)
      color = Color(0x59636B); fillRect(120, 290, 400, 12)
      val grown = 20 + number % 60 * 2
      color = Color(0x2F9E8F); fillRoundRect(250, 290 - grown, 140, grown, 8, 8)
      val x = 250 + number * 37 % 120
      color = Color(0x8A959E); fillRect(80, 250 - grown, 480, 8)
      color = Color(0xD8DEE3); fillRoundRect(x - 18, 236 - grown, 56, 40, 8, 8)
      color = Color(0xE0A030); fillPolygon(intArrayOf(x + 2, x + 18, x + 10), intArrayOf(276 - grown, 276 - grown, 288 - grown), 3)
      color = Color.WHITE
      font = Font(Font.SANS_SERIF, Font.BOLD, 16); drawString("Simulated camera", 76, 56)
      font = Font(Font.MONOSPACED, Font.PLAIN, 14); drawString("picture $number", 76, 76)
      dispose()
    }
  }

  fun jpeg(number: Int): ByteArray = ByteArrayOutputStream().also { check(ImageIO.write(image(number), "jpeg", it)) }.toByteArray()
}

/**
 * Just enough of a P1's camera to test against, on this machine only: TLS, the sign-in packet of 80
 * bytes, and then pictures. Like a real one it hangs up on a wrong code without a word, and shows
 * itself to one connection at a time.
 */
class FakeFrameCamera(
  serial: String = TEST_SERIAL,
  certificate: String = "first",
  issued: Issued = Issued.BY_ROOT,
  private val every: Long = 20,
) : AutoCloseable {
  @Volatile var behaviour = Behaviour.SHOWS
  /** Ends each connection after that many pictures. */
  @Volatile var endsAfter: Int? = null
  /** Whether another connection has the camera. */
  @Volatile var isTaken = false

  enum class Behaviour { SHOWS, SAYS_NOTHING, STALLS_AFTER_ONE, BREAKS_WITHIN_ONE, SENDS_NONSENSE, CLAIMS_A_HUGE_ONE, NO_TLS, NO_HANDSHAKE }

  /** The 80 bytes of each sign-in. */
  val signIns: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())
  val connections = AtomicInteger()
  /** Connected at this moment, and the most there have been at once. */
  val open = AtomicInteger()
  val mostOpen = AtomicInteger()
  val shown = AtomicInteger()

  private val sockets: MutableList<SSLSocket> = Collections.synchronizedList(mutableListOf())
  private val tls = TestCertificates.tls(serial, certificate, issued).socketFactory
  private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
  val port: Int = server.localPort

  /** Leads cameras here, whatever address they are for. */
  fun source(patience: CameraPatience = CameraPatience()): CameraSource = HereOnly(PrinterCameras(patience, TestCertificates.authorities, framesPort = port))

  fun hangUp() = sockets.toList().forEach { it.close() }

  init {
    thread(isDaemon = true, name = "fake-camera") {
      while (!server.isClosed) {
        val plain = try {
          server.accept()
        } catch (_: IOException) {
          break
        }
        thread(isDaemon = true, name = "fake-camera-connection") {
          connections.incrementAndGet()
          mostOpen.accumulateAndGet(open.incrementAndGet(), ::maxOf)
          try {
            plain.use {
              when (behaviour) {
                Behaviour.NO_TLS -> it.outputStream.run { write("220 hello\r\n".encodeToByteArray()); flush() }
                Behaviour.NO_HANDSHAKE -> it.inputStream.readAllBytes()
                else -> (tls.createSocket(it, null, it.port, true) as SSLSocket).use(::serve)
              }
            }
          } catch (_: IOException) {
            // The client went away; the test looks at its side.
          } finally {
            open.decrementAndGet()
          }
        }
      }
    }
  }

  override fun close() {
    server.close()
    hangUp()
  }

  private fun serve(socket: SSLSocket) {
    socket.useClientMode = false
    socket.soTimeout = 20_000
    socket.startHandshake()
    val packet = ByteArray(80).also(DataInputStream(socket.inputStream)::readFully)
    signIns += packet
    val numbers = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
    val isFine = List(4) { numbers.getInt() } == listOf(0x40, 0x3000, 0, 0) && packet.text(16) == "bblp" && packet.text(48) == TEST_CODE
    if (!isFine || isTaken) return
    sockets += socket
    try {
      show(socket, socket.outputStream)
    } finally {
      sockets -= socket
    }
  }

  private fun show(socket: SSLSocket, output: OutputStream) {
    var count = 0
    while (true) {
      when (behaviour) {
        Behaviour.SAYS_NOTHING -> socket.inputStream.read()
        Behaviour.STALLS_AFTER_ONE -> if (count == 1) socket.inputStream.read()
        Behaviour.SENDS_NONSENSE -> return output.picture(ByteArray(500) { 7 })
        Behaviour.CLAIMS_A_HUGE_ONE -> return output.write(header(Int.MAX_VALUE))
        Behaviour.BREAKS_WITHIN_ONE -> return output.write(header(10_000) + DrawnScene.jpeg(0).copyOf(5_000))
        else -> Unit
      }
      output.picture(DrawnScene.jpeg(shown.incrementAndGet()))
      if (++count == endsAfter) return
      Thread.sleep(every)
    }
  }

  private fun OutputStream.picture(bytes: ByteArray) {
    write(header(bytes.size))
    write(bytes)
    flush()
  }

  private fun header(size: Int) = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(size).putInt(0).putInt(1).putInt(0).array()

  private fun ByteArray.text(at: Int) = copyOfRange(at, at + 32).decodeToString().trimEnd('\u0000')
}

/** Leads every connection to this machine. */
class HereOnly(private val real: CameraSource) : CameraSource {
  override suspend fun watch(target: PrinterTarget, kind: app.printdesk.status.CameraKind, seen: (CameraPart) -> Unit) =
    real.watch(PrinterTarget("127.0.0.1", target.serial, target.accessCode, pinnedSha256 = target.pinnedSha256), kind, seen)
}
