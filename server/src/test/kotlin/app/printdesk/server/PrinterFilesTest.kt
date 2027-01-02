package app.printdesk.server

import app.printdesk.server.PrinterFilesException.Kind
import app.printdesk.server.PrinterFilesException.Step
import java.io.File
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue

class PrinterFilesTest {
  private val files = FtpsPrinterFiles(stepTimeout = 3.seconds, stallTimeout = 3.seconds, authorities = TestCertificates.authorities)
  private val bytes = Random(7).nextBytes(3_000_000)
  private val source = Files.createTempFile("printer-files", ".3mf").toFile().apply { deleteOnExit(); writeBytes(bytes) }

  private fun failure(target: PrinterTarget) = assertFailsWith<PrinterFilesException> { runBlocking { files.upload(target, NAME, source) } }

  @Test
  fun `a file is uploaded whole over the same TLS session, and only it is touched`() = FakeFtps().use { printer ->
    val sent = mutableListOf<Long>()
    val md5 = runBlocking { files.upload(printer.target(), NAME, source) { sent += it } }

    assertContentEquals(bytes, printer.files[NAME])
    assertEquals(listOf(true), printer.reused)
    assertEquals(MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }, md5)
    assertEquals(bytes.size.toLong(), sent.last())
    assertEquals(listOf("USER bblp", "PBSZ 0", "PROT P", "TYPE I", "PASV", "STOR $NAME", "SIZE $NAME", "QUIT"), printer.commands)
  }

  @Test
  fun `it works the same over IPv6`() {
    val loopback = InetAddress.getByName("::1")
    assumeTrue(loopback is Inet6Address && runCatching { ServerSocket(0, 1, loopback).close() }.isSuccess)
    FakeFtps(address = loopback).use { printer ->
      runBlocking { files.upload(printer.target(), NAME, source) }
      assertContentEquals(bytes, printer.files[NAME])
      assertTrue("EPSV" in printer.commands)
    }
  }

  @Test
  fun `a complaint after all of the file has arrived is no failure, and one after less is`() = FakeFtps().use { printer ->
    printer.complainsAtEnd = true
    runBlocking { files.upload(printer.target(), NAME, source) }
    assertContentEquals(bytes, printer.files[NAME])
    printer.breaksAfter = 100_000
    val failure = failure(printer.target())
    assertEquals(Kind.DROPPED to false, failure.kind to failure.leftBehind)
    assertEquals(emptySet(), printer.files.keys.toSet())
  }

  @Test
  fun `full or missing storage is named, and leaves nothing`() = FakeFtps().use { printer ->
    for (storage in listOf(FakeFtps.Storage.FULL, FakeFtps.Storage.MISSING)) {
      printer.storage = storage
      assertEquals(Kind.STORAGE, failure(printer.target()).kind)
      assertEquals(emptySet(), printer.files.keys.toSet())
    }
  }

  @Test
  fun `each cause has its own words, with the printer's answer and the step it came at`() = FakeFtps().use { printer ->
    fun fails(step: Step, code: Int?, vararg words: String) = failure(printer.target()).let { failure ->
      assertEquals(step to code, failure.step to failure.code)
      for (word in words) assertTrue(word in failure.message, failure.message)
      assertFalse(failure.leftBehind)
    }
    printer.storage = FakeFtps.Storage.MISSING
    fails(Step.STORE, 553, "could not write the file (553 \"Could not create file.\")")
    printer.cannotWrite = "550 Permission denied."
    fails(Step.STORE, 550, "could not write the file (550 \"Permission denied.\")")
    printer.cannotWrite = "421 There are too many connections from your internet address."
    fails(Step.STORE, 421, "no more connections")
    printer.cannotWrite = "425 Failed to establish connection."
    fails(Step.STORE, 425, "saw no connection for the file", "firewall")
    printer.cannotWrite = "504 No."
    fails(Step.STORE, 504, "refused at STOR: 504 \"No.\"")
    printer.storage = FakeFtps.Storage.FULL
    assertEquals(Kind.STORAGE to 452, failure(printer.target()).let { it.kind to it.code })
    printer.storage = FakeFtps.Storage.FINE
    printer.hidesDataPort = true
    fails(Step.DATA_CONNECT, null, "second connection", "firewall")
    printer.hidesDataPort = false
    printer.refusesSessions = true
    assertTrue("same TLS session (522" in failure(printer.target()).message)
  }

  @Test
  fun `what the printer says is passed on without where and which it is`() = FakeFtps().use { printer ->
    printer.storage = FakeFtps.Storage.MISSING
    printer.cannotWrite = "553 $TEST_SERIAL at 192.0.2.7 (192,0,2,7,4,1) or fe80::1 with $TEST_CODE: no, at 12:30."
    assertEquals("… at … (…) or … with …: no, at 12:30.", failure(printer.target()).reply)
  }

  @Test
  fun `a wrong access code is told from a printer that cannot be reached, and neither is named in full`() = FakeFtps().use { printer ->
    val refused = failure(printer.target(code = "87654321"))
    assertEquals(Kind.NOT_AUTHORIZED, refused.kind)
    assertFalse("87654321" in refused.message)
    val closed = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
    assertEquals(Kind.UNREACHABLE, failure(PrinterTarget("127.0.0.1", TEST_SERIAL, TEST_CODE, closed)).kind)
  }

  @Test
  fun `the access code is not sent to anything with another certificate`() {
    FakeFtps(serial = "01P00A000000001").use { printer ->
      assertEquals(Kind.NOT_TRUSTED, failure(printer.target()).kind)
      assertEquals(emptyList(), printer.passwords)
    }
    FakeFtps().use { printer ->
      assertEquals(Kind.NOT_TRUSTED, failure(printer.target(pin = "0".repeat(64))).kind)
      assertEquals(emptyList(), printer.passwords)
    }
  }

  @Test
  fun `a printer that stops taking the file is given up`() = FakeFtps().use { printer ->
    printer.hold = CountDownLatch(1)
    val hurried = FtpsPrinterFiles(stepTimeout = 2.seconds, stallTimeout = 500.milliseconds, authorities = TestCertificates.authorities)
    val large = Files.createTempFile("large", ".3mf").toFile().apply { deleteOnExit(); writeBytes(ByteArray(40_000_000)) }
    val failure = assertFailsWith<PrinterFilesException> { runBlocking { hurried.upload(printer.target(), NAME, large) } }
    printer.hold!!.countDown()
    assertEquals(Kind.DROPPED, failure.kind)
  }

  @Test
  fun `a cancelled upload ends at once and is deleted`() = FakeFtps().use { printer ->
    printer.hold = CountDownLatch(1)
    runBlocking {
      val upload = launch(Dispatchers.IO) { files.upload(printer.target(), NAME, source) }
      eventually { printer.files[NAME] }
      upload.cancelAndJoin()
      assertEquals(emptySet(), printer.files.keys.toSet())
    }
    printer.hold!!.countDown()
  }

  @Test
  fun `a name cannot carry a command or a folder`() = FakeFtps().use { printer ->
    for (name in listOf("a\r\nDELE b", "../a", "")) {
      assertFailsWith<IllegalArgumentException> { runBlocking { files.upload(printer.target(), name, File("none")) } }
    }
    assertEquals(emptyList(), printer.commands)
  }

  private companion object {
    const val NAME = "Pocket_Case_-_Case_PD-7KX2MQ-1.gcode.3mf"
  }
}
