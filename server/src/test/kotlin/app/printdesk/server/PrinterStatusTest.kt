package app.printdesk.server

import app.printdesk.status.PrinterActivity
import app.printdesk.status.ReportKind
import app.printdesk.status.StatusProblem.Kind
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking

class PrinterStatusTest {

  private val source = MqttPrinterStatus(stepTimeout = 3.seconds, now = { TEST_NOW })

  private fun read(target: PrinterTarget, listenFor: Duration = 700.milliseconds, untilFull: Boolean = false) =
    runBlocking { source.read(target, listenFor, untilFull) }

  @Test
  fun `a full report and what follows it make one state`() {
    FakePrinter(onRequest = listOf(FULL_REPORT, """{"print":{"mc_percent":43}}""", """{"print":{"mc_percent":44}}""")).use { printer ->
      val reading = read(printer.target())

      assertNull(reading.problem?.message)
      assertTrue(reading.isSignedIn)
      assertEquals(FullStateRequest.SENT, reading.fullStateRequest)
      assertEquals(listOf(ReportKind.FULL, ReportKind.PARTIAL, ReportKind.PARTIAL), reading.reports.map { it.kind })
      val state = assertNotNull(reading.state)
      assertEquals(PrinterActivity.PRINTING, state.activity)
      assertEquals(44, state.progressPercent)
      assertEquals(TEST_NOW, state.updatedAtEpochMillis)

      assertEquals(listOf("""{"pushing":{"sequence_id":"0","command":"pushall"}}"""), printer.requests)
      assertEquals(emptyList(), printer.strayTopics)
      assertEquals(1, printer.signIns.size)
      printer.awaitGoodbyes(1)
    }
  }

  @Test
  fun `the certificate is reported so that it can be pinned later`() {
    FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
      val certificate = assertNotNull(read(printer.target()).certificate)

      assertEquals(TEST_SERIAL, certificate.commonName)
      assertEquals("CN=$TEST_SERIAL", certificate.issuer)
      assertTrue(certificate.isForSerial)
      assertTrue(Regex("[0-9a-f]{64}").matches(certificate.sha256))
      assertTrue(certificate.validFrom < Instant.now() && Instant.now() < certificate.validUntil)
    }
  }

  @Test
  fun `a wrong access code is said to be that`() {
    FakePrinter().use { printer ->
      val reading = read(printer.target(code = "87654321"))

      assertEquals(Kind.NOT_AUTHORIZED, reading.problem?.kind)
      assertFalse(reading.isSignedIn)
      assertEquals("TLSv1.2", reading.tlsVersion)
      assertEquals(emptyList(), printer.requests)
    }
  }

  @Test
  fun `a certificate for another serial stops everything before the access code is sent`() {
    FakePrinter(certificateSerial = "01P00A000000001").use { printer ->
      val reading = read(printer.target())

      assertEquals(Kind.WRONG_PRINTER, reading.problem?.kind)
      assertEquals("01P00A000000001", reading.certificate?.commonName)
      assertEquals(false, reading.certificate?.isForSerial)
      assertEquals(emptyList(), printer.passwords)
    }
  }

  @Test
  fun `a pinned certificate is accepted, and any other stops everything before the access code is sent`() {
    FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
      val pin = assertNotNull(read(printer.target()).certificate).sha256
      assertNull(read(printer.target(pin = pin)).problem?.message)

      FakePrinter(certificate = "another", onRequest = listOf(FULL_REPORT)).use { other ->
        val reading = read(other.target(pin = pin))

        assertEquals(Kind.CERTIFICATE_CHANGED, reading.problem?.kind)
        assertEquals(true, reading.certificate?.isForSerial, "only the pin tells them apart")
        assertFalse(reading.isSignedIn)
        assertEquals(emptyList(), other.passwords)
      }
    }
  }

  @Test
  fun `reading until the full report does not wait out the time`() {
    FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
      val started = System.nanoTime()
      val reading = read(printer.target(), listenFor = 60.seconds, untilFull = true)

      assertTrue(reading.hasFullReport)
      assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(20))
      printer.awaitGoodbyes(1)
    }
  }

  @Test
  fun `a silent printer is given up on after the time given`() {
    FakePrinter().use { printer ->
      val reading = read(printer.target(), listenFor = 300.milliseconds)

      assertEquals(Kind.NO_REPORT, reading.problem?.kind)
      assertTrue(reading.isSignedIn)
      assertNull(reading.state)
      printer.awaitGoodbyes(1)
    }
  }

  @Test
  fun `messages that are not status do not count as a state`() {
    FakePrinter(onRequest = listOf("""{"info":{}}""")).use { printer ->
      assertEquals(Kind.NO_REPORT, read(printer.target(), 300.milliseconds).problem?.kind)
    }
  }

  @Test
  fun `a printer that hangs up when asked is listened to instead`() {
    FakePrinter(dropsOnRequest = true, unprompted = listOf("""{"info":{}}""")).use { printer ->
      assertEquals(Kind.REQUEST_REFUSED, read(printer.target(), 300.milliseconds).problem?.kind)
    }
    FakePrinter(dropsOnRequest = true, unprompted = listOf("""{"print":{"gcode_state":"IDLE"}}""")).use { printer ->
      val reading = read(printer.target())

      assertNull(reading.problem?.message)
      assertEquals(FullStateRequest.CONNECTION_CLOSED, reading.fullStateRequest)
      assertEquals(PrinterActivity.IDLE, reading.state?.activity)
      assertEquals(2, printer.signIns.size)
      assertEquals(1, printer.requests.size, "the second connection must only listen")
    }
  }

  @Test
  fun `a refused subscription is said to be that`() {
    FakePrinter(refusesSubscription = true).use { printer ->
      assertEquals(Kind.NOT_ALLOWED_TO_LISTEN, read(printer.target()).problem?.kind)
      assertEquals(emptyList(), printer.requests)
    }
  }

  @Test
  fun `only TLS 1_2 is spoken, even to a printer that could do better`() {
    FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
      assertEquals("TLSv1.2", read(printer.target()).tlsVersion)
      assertEquals(listOf("TLSv1.2"), printer.tlsVersions)
    }
    FakePrinter(protocols = listOf("TLSv1.3")).use { printer ->
      assertEquals(Kind.TLS_FAILED, read(printer.target()).problem?.kind)
    }
  }

  @Test
  fun `the first TLS message offers only 1_2 and names no server`() {
    ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
      val hello = CompletableFuture<ClientHello>()
      thread(isDaemon = true) {
        try {
          server.accept().use { hello.complete(ClientHello.read(DataInputStream(it.inputStream))) }
        } catch (e: Exception) {
          hello.completeExceptionally(e)
        }
      }

      // By name, to show that the name is not passed on.
      val reading = read(PrinterTarget("localhost", TEST_SERIAL, TEST_CODE, server.localPort))

      assertEquals(Kind.TLS_FAILED, reading.problem?.kind)
      val offered = hello.get(5, TimeUnit.SECONDS)
      assertEquals(listOf(TLS_1_2), offered.versions)
      assertFalse(offered.namesServer)
    }
  }

  @Test
  fun `a closed port and an unknown name are told apart`() {
    val unused = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
    assertEquals(Kind.PORT_CLOSED, read(PrinterTarget("127.0.0.1", TEST_SERIAL, TEST_CODE, unused)).problem?.kind)
    // Not a legal name, so nothing is asked of the network.
    assertEquals(Kind.UNKNOWN_HOST, read(PrinterTarget("no such name", TEST_SERIAL, TEST_CODE, unused)).problem?.kind)
  }

  @Test
  fun `a target does not show its access code`() {
    assertFalse(TEST_CODE in PrinterTarget("192.0.2.10", TEST_SERIAL, TEST_CODE).toString())
  }

  /** The goodbye is sent as the client leaves, so the fake may see it a moment later. */
  private fun FakePrinter.awaitGoodbyes(count: Int) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
    while (goodbyes.size < count && System.nanoTime() < deadline) Thread.sleep(10)
    assertEquals(count, goodbyes.size)
  }
}

private const val TLS_1_2 = 0x0303

/** The parts of a TLS ClientHello the test asks about. */
private class ClientHello(val versions: List<Int>, val namesServer: Boolean) {
  companion object {
    private const val SERVER_NAME = 0
    private const val SUPPORTED_VERSIONS = 43

    fun read(input: DataInputStream): ClientHello {
      input.skipNBytes(3) // record type and version
      val record = ByteBuffer.wrap(ByteArray(input.readUnsignedShort()).also(input::readFully))
      record.skip(4) // message type and length
      val version = record.short.toInt()
      record.skip(32) // random
      record.skip(record.get().toInt() and 0xFF) // session id
      record.skip(record.short.toInt() and 0xFFFF) // cipher suites
      record.skip(record.get().toInt() and 0xFF) // compression methods
      record.skip(2) // length of all extensions
      val extensions = mutableMapOf<Int, ByteArray>()
      while (record.hasRemaining()) {
        val type = record.short.toInt() and 0xFFFF
        extensions[type] = ByteArray(record.short.toInt() and 0xFFFF).also(record::get)
      }
      // Without the extension, the version in the message itself is the highest one offered.
      val versions = extensions[SUPPORTED_VERSIONS]?.let { list ->
        val shorts = ByteBuffer.wrap(list, 1, list.size - 1)
        List((list.size - 1) / 2) { shorts.short.toInt() }
      } ?: listOf(version)
      return ClientHello(versions, SERVER_NAME in extensions)
    }

    private fun ByteBuffer.skip(count: Int) {
      position(position() + count)
    }
  }
}

/** Made up in the shape a P1-series printer sends first. */
const val FULL_REPORT =
  """{"print":{"command":"push_status","gcode_state":"RUNNING","mc_percent":42,"mc_remaining_time":75,"layer_num":100,""" +
    """"total_layer_num":240,"subtask_name":"Pocket Case","nozzle_diameter":"0.4","nozzle_type":"stainless_steel",""" +
    """"ams":{"tray_exist_bits":"3","ams":[{"id":"0","sn":"AMS00000000001","humidity":"4","temp":"25.5","tray":[""" +
    """{"id":"0","tray_type":"PLA","tray_color":"1A2B3CFF","tray_info_idx":"GFA00","tray_sub_brands":"PLA Basic","remain":80,""" +
    """"tag_uid":"A1B2C3D4E5F60001","tray_uuid":"0123456789ABCDEF0123456789ABCDEF"},""" +
    """{"id":"1","tray_type":"TPU","tray_color":"FFFFFFFF","tray_info_idx":"GFU01","remain":-1,"tag_uid":"0000000000000000"},""" +
    """{"id":"2"},{"id":"3"}]}]},"vt_tray":{"id":"254","tray_type":"PETG","tray_color":"00FF00FF","tray_info_idx":"GFG99","remain":0},""" +
    """"net":{"info":[{"ip":167772165,"mask":16777215}]},"ipcam":{"rtsp_url":"rtsps://198.51.100.7:322/live"}}}"""
