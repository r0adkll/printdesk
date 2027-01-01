package app.printdesk.server

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

class PrinterProbeTest {

  private val folder = createTempDirectory("probe").toFile()
  private val out = mutableListOf<String>()
  private val err = mutableListOf<String>()
  private val text get() = (out + err).joinToString("\n")

  @AfterTest
  fun cleanUp() {
    folder.deleteRecursively()
  }

  private fun probe(
    vararg args: String,
    port: Int = 1,
    env: Map<String, String> = mapOf("PRINTDESK_PRINTER_CODE" to TEST_CODE),
    askForCode: (() -> CharArray?)? = null,
    source: PrinterStatusSource = MqttPrinterStatus(stepTimeout = 3.seconds, authorities = TestCertificates.authorities),
  ): Int = runBlocking { PrinterProbe(source, env, askForCode, out::add, err::add, port).run(args.toList()) }

  private val notUsed = PrinterStatusSource { _, _, _ -> error("nothing should be contacted") }

  @Test
  fun `a printer that answers is described`() {
    FakePrinter(onRequest = listOf(FULL_REPORT, """{"print":{"mc_percent":43}}""")).use { printer ->
      val exit = probe("--host", "127.0.0.1", "--serial", TEST_SERIAL, "--seconds", "1", port = printer.port)
      println(text) // the sample to look at when changing the wording

      assertEquals(0, exit)
      for (expected in listOf(
        "TLSv1.2",
        "$TEST_SERIAL (matches the serial)",
        "  Presented:     1 certificate",
        "  Issuer:        CN=Test Root",
        "  Authority:     a known Bambu Lab authority",
        "Sign-in:         accepted",
        "asked for (pushall), and a full report arrived",
        "2 within 1s; the first looked full",
        "RUNNING",
        "43%, 75 min left",
        "0.4 mm, stainless_steel",
        "PLA (PLA Basic), #1A2B3C, filament GFA00, 80% left",
        "TPU, #FFFFFF, filament GFU01, remaining unknown",
        "Tray 2:      empty",
        "PETG, #00FF00, filament GFG99, 0% left",
      )) assertContains(text, expected)
      assertFalse(TEST_CODE in text)
    }
  }

  @Test
  fun `a certificate from an unknown issuer stops it, unless its very fingerprint is given`() {
    FakePrinter(issued = Issued.BY_STRANGER, onRequest = listOf(FULL_REPORT)).use { printer ->
      fun probe(vararg more: String): Int {
        out.clear()
        return probe("--host", "127.0.0.1", "--serial", TEST_SERIAL, "--seconds", "1", *more, port = printer.port)
      }
      assertEquals(1, probe())
      assertContains(text, "  Presented:     2 certificates")
      assertContains(text, "  Issuer:        CN=Stranger")
      assertContains(text, "  Authority:     NOT KNOWN to this version of Printdesk")
      assertContains(text, "--accept-fingerprint")
      val shown = Regex("SHA-256: +([0-9a-f]{64})").find(text)!!.groupValues[1]
      assertEquals(1, probe("--accept-fingerprint", "0".repeat(64)))
      assertEquals(emptyList(), printer.passwords)

      // As other tools write it, too.
      assertEquals(0, probe("--accept-fingerprint", shown.uppercase().chunked(2).joinToString(":")))
      assertContains(text, "NOT KNOWN to this version of Printdesk, and accepted by its fingerprint")
      assertContains(text, "status can be read")
    }
  }

  @Test
  fun `a wrong code is reported without showing it`() {
    FakePrinter().use { printer ->
      val env = mapOf("PRINTDESK_PRINTER_CODE" to "87654321")
      assertEquals(1, probe("--host", "127.0.0.1", "--serial", TEST_SERIAL, "--seconds", "1", port = printer.port, env = env))
      assertContains(text, "The printer refused the access code.")
      assertFalse("87654321" in text)
    }
  }

  @Test
  fun `the code is asked for when it is not in the environment`() {
    FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
      val exit = probe(
        "--host", "127.0.0.1", "--serial", TEST_SERIAL, "--seconds", "1",
        port = printer.port, env = emptyMap(), askForCode = { TEST_CODE.toCharArray() },
      )
      assertEquals(0, exit)
    }
  }

  @Test
  fun `without a code nothing is started`() {
    assertEquals(2, probe("--host", "192.0.2.10", "--serial", TEST_SERIAL, env = emptyMap(), source = notUsed))
    assertContains(text, "PRINTDESK_PRINTER_CODE")
    assertContains(text, "-it")
  }

  @Test
  fun `arguments that make no sense are refused, and not repeated back`() {
    val good = arrayOf("--host", "192.0.2.10", "--serial", TEST_SERIAL)
    val taken = File(folder, "taken").apply { writeText("keep") }
    for (args in listOf(
      emptyArray(),
      arrayOf("--host", "192.0.2.10"),
      arrayOf("--host", "192.0.2.10", "--serial", "a/#"),
      good + arrayOf("--seconds", "0"),
      good + "--seconds",
      good + arrayOf("--code=$TEST_CODE"),
      good + TEST_CODE,
      good + arrayOf("--accept-fingerprint", "yes"),
      good + "--accept-fingerprint",
      good + arrayOf("--save", taken.path),
      good + arrayOf("--save", File(folder, "missing/file").path),
    )) assertEquals(2, probe(*args, source = notUsed), args.joinToString(" "))
    assertFalse(TEST_CODE in text)
    assertEquals("keep", taken.readText())
  }

  @Test
  fun `saved messages are readable and have nothing identifying in them`() {
    val file = File(folder, "reports.jsonl")
    val telling = """{"print":{"dev_id":"$TEST_SERIAL","note":"code $TEST_CODE at 127.0.0.1"}}"""
    FakePrinter(onRequest = listOf(FULL_REPORT, telling, "not json")).use { printer ->
      assertEquals(
        0,
        probe("--host", "127.0.0.1", "--serial", TEST_SERIAL, "--seconds", "1", "--save", file.path, port = printer.port),
      )
    }
    val lines = file.readLines()
    assertEquals(2, lines.size)
    lines.forEach(Json::parseToJsonElement)
    val saved = file.readText()
    for (secret in listOf("AMS00000000001", "A1B2C3D4E5F60001", "0123456789ABCDEF", "198.51.100.7", "167772165", "127.0.0.1")) {
      assertFalse(secret in saved, secret)
    }
    assertContains(saved, "Pocket Case")
    assertContains(saved, "\"tag_uid\":\"0000000000000000\"")
    assertContains(text, "2 messages saved")
    assertContains(text, "1 could not be read")
    assertContains(text, "Look it over before sharing it.")
  }

  @Test
  fun `the redactor replaces the real values wherever they are`() {
    val redactor = ReportRedactor(PrinterTarget("printer.example", "09X00B123456789", "s3cr3tcd"))
    val redacted = redactor.redact(
      """{"print":{"a":"x-09x00b123456789-y","09X00B123456789":[{"module_sn":"ABC","ssid":"Home","mac":"aa:bb:cc:dd:ee:ff"}],
        "b":"s3cr3tcd@printer.example","version":"01.07.00.00","at":"12:30:45","fw":"fe80::1:2:3"}}""",
    )
    assertEquals(
      """{"print":{"a":"x-01P00A000000000-y","01P00A000000000":[{"module_sn":"01P00A000000000","ssid":"redacted","mac":"00:00:00:00:00:00"}],""" +
        """"b":"12345678@192.0.2.10","version":"01.07.00.00","at":"12:30:45","fw":"00:00:00:00:00:00"}}""",
      redacted,
    )
    assertNull(redactor.redact("{broken"))
  }

  @Test
  fun `text from the printer cannot control the terminal`() {
    val report = """{"print":{"subtask_name":"a\u001b[2Jb"}}"""
    FakePrinter(onRequest = listOf(report)).use { printer ->
      probe("--host", "127.0.0.1", "--serial", TEST_SERIAL, "--seconds", "1", port = printer.port)
    }
    assertContains(text, "a?[2Jb")
    assertTrue(out.none { '\u001b' in it })
  }
}
