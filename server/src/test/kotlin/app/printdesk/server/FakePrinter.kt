package app.printdesk.server

import app.printdesk.status.StatusProblem
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

const val TEST_SERIAL = "01P00A000000000"
const val TEST_CODE = "12345678"

/**
 * Just enough of a printer to test against: MQTT 3.1.1 over TLS on this machine only, with a
 * certificate named after a serial. It speaks the few packets a status reader needs.
 */
class FakePrinter(
  private val certificateSerial: String = TEST_SERIAL,
  /** Two fakes of one serial have the same certificate unless this differs. */
  certificate: String = "first",
  issued: Issued = Issued.BY_ROOT,
  /** Sent to whoever subscribes, whether or not they ask for anything. */
  private val unprompted: List<String> = emptyList(),
  /** Sent when the full state is asked for. */
  private val onRequest: List<String> = emptyList(),
  private val dropsOnRequest: Boolean = false,
  private val refusesSubscription: Boolean = false,
  private val protocols: List<String> = listOf("TLSv1.3", "TLSv1.2"),
  /** Takes what is published before anything else is done with it, and answers whether that was all there is to do. */
  private val takes: (String) -> Boolean = { false },
) : AutoCloseable {
  /** The access code it takes, which it can be given anew. */
  @Volatile var code = TEST_CODE
  /** Payloads published to the request topic, over all connections. */
  val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
  /** Topics anything else was published to. There should never be any. */
  val strayTopics: MutableList<String> = Collections.synchronizedList(mutableListOf())
  /** Every password sent, right or wrong. */
  val passwords: MutableList<String> = Collections.synchronizedList(mutableListOf())
  /** Connections that signed in, and those that said goodbye properly. */
  val signIns: MutableList<String> = Collections.synchronizedList(mutableListOf())
  val goodbyes: MutableList<String> = Collections.synchronizedList(mutableListOf())
  /** The TLS version of each handshake that finished. */
  val tlsVersions: MutableList<String> = Collections.synchronizedList(mutableListOf())

  private val server = (TestCertificates.tls(certificateSerial, certificate, issued).serverSocketFactory.createServerSocket(0, 5, InetAddress.getLoopbackAddress()) as SSLServerSocket)
    .apply { enabledProtocols = protocols.toTypedArray() }
  val port: Int = server.localPort

  /** Connections that are listening for reports. */
  private val listening: MutableList<SSLSocket> = Collections.synchronizedList(mutableListOf())
  val listenerCount get() = listening.size

  /** Sends a report to whoever is listening now. */
  fun say(json: String) = listening.toList().forEach { socket -> synchronized(socket) { socket.outputStream.report(json) } }

  /** Breaks every connection, as when the printer is switched off. New ones are still accepted. */
  fun hangUp() = listening.toList().forEach { it.close() }

  private val acceptor = thread(isDaemon = true, name = "fake-printer") {
    while (!server.isClosed) {
      val socket = try {
        server.accept() as SSLSocket
      } catch (_: IOException) {
        break
      }
      thread(isDaemon = true, name = "fake-printer-connection") {
        try {
          socket.use(::serve)
        } catch (_: IOException) {
          // The client went away, or the handshake failed; the test looks at the client's side.
        } finally {
          listening -= socket
        }
      }
    }
  }

  fun target(serial: String = TEST_SERIAL, code: String = TEST_CODE, pin: String? = null, accept: String? = null) =
    PrinterTarget("127.0.0.1", serial, code, port, pin, accept)

  override fun close() {
    server.close()
    acceptor.join(1000)
  }

  private fun serve(socket: SSLSocket) {
    socket.soTimeout = 20_000
    socket.startHandshake()
    tlsVersions += socket.session.protocol
    val input = DataInputStream(socket.inputStream)
    val output = socket.outputStream
    while (true) {
      val header = input.read()
      if (header < 0) return
      val body = Body(ByteArray(input.remainingLength()).also(input::readFully))
      when (header shr 4) {
        CONNECT -> {
          body.skip(2 + 4 + 1 + 1 + 2) // protocol name and level, flags, keep-alive
          val client = body.text()
          val user = body.text()
          val password = body.text().also { passwords += it }
          val isAllowed = user == "bblp" && password == code
          output.packet(0x20, byteArrayOf(0, if (isAllowed) 0 else 5))
          if (!isAllowed) return
          signIns += client
        }
        SUBSCRIBE -> {
          val id = body.bytes(2)
          val isKnown = !refusesSubscription && body.text() == "device/$certificateSerial/report"
          output.packet(0x90, id + (if (isKnown) 0 else 0x80).toByte())
          if (isKnown) {
            unprompted.forEach { output.report(it) }
            listening += socket
          }
        }
        PUBLISH -> {
          val topic = body.text()
          if (topic != "device/$certificateSerial/request") strayTopics += topic
          if (header and 0x06 != 0) body.skip(2) // a packet id, when a receipt is wanted
          val request = body.rest().decodeToString()
          requests += request
          if (takes(request)) continue
          if (dropsOnRequest) return
          synchronized(socket) { onRequest.forEach { output.report(it) } }
        }
        PINGREQ -> output.packet(0xD0, ByteArray(0))
        DISCONNECT -> {
          goodbyes += "bye"
          return
        }
      }
    }
  }

  private fun OutputStream.report(json: String) {
    val topic = "device/$certificateSerial/report".encodeToByteArray()
    packet(0x30, byteArrayOf((topic.size shr 8).toByte(), topic.size.toByte()) + topic + json.encodeToByteArray())
  }

  private fun OutputStream.packet(header: Int, body: ByteArray) {
    val length = mutableListOf<Byte>()
    var left = body.size
    do {
      val digit = left % 128
      left /= 128
      length += (if (left > 0) digit or 0x80 else digit).toByte()
    } while (left > 0)
    write(byteArrayOf(header.toByte()) + length.toByteArray() + body)
    flush()
  }

  private fun DataInputStream.remainingLength(): Int {
    var length = 0
    var shift = 0
    while (true) {
      val digit = read()
      if (digit < 0) throw EOFException()
      length = length or ((digit and 0x7F) shl shift)
      if (digit and 0x80 == 0) return length
      shift += 7
    }
  }

  private class Body(private val content: ByteArray) {
    private var at = 0

    fun skip(count: Int) {
      at += count
    }

    fun bytes(count: Int) = content.copyOfRange(at, at + count).also { at += count }

    fun text(): String {
      val (high, low) = bytes(2).map { it.toInt() and 0xFF }
      return bytes((high shl 8) or low).decodeToString()
    }

    fun rest() = bytes(content.size - at)
  }

  private companion object {
    const val CONNECT = 1
    const val PUBLISH = 3
    const val SUBSCRIBE = 8
    const val PINGREQ = 12
    const val DISCONNECT = 14
  }
}

/**
 * Leads made-up addresses to fake printers, so that no test touches the network outside this
 * machine. An address with no printer is a closed port. Also counts the connections.
 */
class FakeNetwork(vararg printers: Pair<String, FakePrinter>) : PrinterStatusSource {
  private val ports = ConcurrentHashMap(printers.associate { (host, printer) -> host to printer.port })
  private val closedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
  private val source = MqttPrinterStatus(stepTimeout = 3.seconds, now = { TEST_NOW }, authorities = TestCertificates.authorities)
  private val open = AtomicInteger()

  /** One-off readings, and connections made to stay. */
  val readings = AtomicInteger()
  val follows = AtomicInteger()
  val mostAtOnce = AtomicInteger()

  fun move(printer: FakePrinter, host: String) {
    ports[host] = printer.port
  }

  override suspend fun read(target: PrinterTarget, listenFor: Duration, untilFull: Boolean): StatusReading {
    readings.incrementAndGet()
    return counted { source.read(target.here(), minOf(listenFor, 2.seconds), untilFull) }
  }

  override suspend fun follow(target: PrinterTarget, fullWithin: Duration, heard: suspend (Heard) -> Unit): StatusProblem {
    follows.incrementAndGet()
    return counted { source.follow(target.here(), fullWithin, heard) }
  }

  private fun PrinterTarget.here() = PrinterTarget("127.0.0.1", serial, accessCode, ports[host] ?: closedPort, pinnedSha256, acceptedSha256)

  private suspend fun <T> counted(connect: suspend () -> T): T {
    mostAtOnce.accumulateAndGet(open.incrementAndGet(), ::maxOf)
    try {
      return connect()
    } finally {
      open.decrementAndGet()
    }
  }
}
