package app.printdesk.server

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

/**
 * Uploads to a real vsftpd, which the printers are reported to run, set to want the TLS session used
 * again. Opt-in, as it has to be installed: `PRINTDESK_VSFTPD=/usr/sbin/vsftpd`. It listens on this
 * computer only.
 */
@EnabledIfEnvironmentVariable(named = "PRINTDESK_VSFTPD", matches = ".+")
class RealFtpsServerTest {
  private class Vsftpd(vararg settings: String) : AutoCloseable {
    val root: File = Files.createTempDirectory("vsftpd").toFile()
    /** Signed in without a name of its own, one starts in this folder and may write to it. */
    val folder = File(root, "files").apply { mkdirs() }
    val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
    val log = File(root, "log")
    private val process: Process

    init {
      val pem = File(root, "printer.pem").apply { writeText(TestCertificates.pem(TEST_SERIAL)) }
      val config = File(root, "vsftpd.conf").apply {
        writeText(
          (
            listOf(
              "listen=YES", "listen_ipv6=NO", "background=NO", "listen_address=127.0.0.1", "listen_port=$port", "run_as_launching_user=YES",
              "anonymous_enable=YES", "local_enable=NO", "no_anon_password=NO", "write_enable=YES", "anon_upload_enable=YES", "anon_other_write_enable=YES",
              "anon_umask=022", "anon_root=${folder.path}", "allow_writeable_chroot=YES", "ftp_username=${System.getProperty("user.name")}",
              "ssl_enable=YES", "implicit_ssl=YES", "allow_anon_ssl=YES", "force_anon_data_ssl=YES", "force_anon_logins_ssl=YES", "require_ssl_reuse=YES", "strict_ssl_read_eof=YES", "strict_ssl_write_shutdown=NO", "ssl_ciphers=HIGH", "rsa_cert_file=${pem.path}",
              "debug_ssl=YES", "log_ftp_protocol=YES", "xferlog_enable=YES", "vsftpd_log_file=${log.path}",
              "seccomp_sandbox=NO", "isolate=NO", "isolate_network=NO",
            ) + settings
            ).joinToString("\n", postfix = "\n"),
        )
      }
      process = ProcessBuilder(System.getenv("PRINTDESK_VSFTPD"), config.path).redirectInput(ProcessBuilder.Redirect.from(File(root, "in").apply { createNewFile() })).redirectErrorStream(true).redirectOutput(File(root, "out")).start()
      val isUp = (1..100).any {
        Thread.sleep(50)
        runCatching { Socket(InetAddress.getLoopbackAddress(), port).close() }.isSuccess
      }
      check(isUp) { "vsftpd did not start: ${File(root, "out").readText()}" }
    }

    fun target() = PrinterTarget("127.0.0.1", TEST_SERIAL, TEST_CODE, port)

    override fun close() {
      process.destroy()
      process.waitFor(5, TimeUnit.SECONDS)
      root.deleteRecursively()
    }
  }

  private val files = FtpsPrinterFiles(authorities = TestCertificates.authorities, username = "anonymous")

  @Test
  fun `a file gets to vsftpd over a TLS session used again, whole, and can be deleted`() = Vsftpd().use { server ->
    val source = File(server.root, "source").apply { writeBytes(Random(1).nextBytes(5_000_000)) }
    val md5 = try {
      runBlocking { files.upload(server.target(), NAME, source) }
    } catch (e: PrinterFilesException) {
      throw AssertionError(server.log.readText(), e)
    }

    val log = server.log.readText()
    assertContentEquals(source.readBytes(), File(server.folder, NAME).readBytes())
    assertEquals(32, md5.length)
    assertEquals(listOf("not reused", "reused"), Regex("SSL version: TLSv1.2, SSL cipher: [^,]+, ((?:not )?reused)").findAll(log).map { it.groupValues[1] }.toList(), log)

    assertEquals(true, runBlocking { files.delete(server.target(), NAME) })
    assertFalse(File(server.folder, NAME).exists())
  }

  @Test
  fun `vsftpd that cannot write says so`() = Vsftpd("write_enable=NO").use { server ->
    val source = File(server.root, "source").apply { writeText("a") }
    assertEquals(PrinterFilesException.Kind.STORAGE, assertFailsWith<PrinterFilesException> { runBlocking { files.upload(server.target(), NAME, source) } }.kind)
  }

  private companion object {
    const val NAME = "Pocket Case - Case PD-7KX2MQ-1.gcode.3mf"
  }
}
