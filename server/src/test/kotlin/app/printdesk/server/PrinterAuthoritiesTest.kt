package app.printdesk.server

import java.security.cert.X509Certificate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The bundled certificates, without a network. */
class PrinterAuthoritiesTest {
  private val bundled = PrinterAuthorities.bundled
  private val X509Certificate.name get() = Regex("CN=([^,]+)").find(subjectX500Principal.name)!!.groupValues[1]

  private fun hex(fingerprint: String) = assertNotNull(PrinterTarget.sha256(fingerprint))

  @Test
  fun `the bundled certificates are the ones in the README`() {
    val roots = mapOf(
      "BBL CA" to "03:0B:CA:81:CE:CE:18:B7:EF:F3:CF:D2:B7:5D:09:D3:EF:CA:89:3B:C0:69:60:9E:37:FA:04:25:7F:E4:D8:40",
      "BBL CA2 RSA" to "E9:8F:19:57:8B:3F:12:4A:CE:6B:8A:24:7F:FE:DA:52:DC:99:C8:9F:D4:E7:D2:0C:82:82:99:77:B7:F3:35:02",
      "BBL CA2 ECC" to "1F:99:D8:46:71:8C:8D:33:3A:C3:19:CB:8E:70:91:9A:B6:32:36:09:0F:BA:DD:E9:09:BA:4A:6F:08:67:A6:83",
    )
    val intermediates = setOf(
      "BBL CA2 RSA" to "3D:13:01:9B:45:A4:FA:8A:6C:B8:DC:0F:D7:BE:CB:B1:9B:B2:BF:0C:2F:CB:94:34:A9:34:5F:A5:86:80:DA:0B",
      "BBL CA2 ECC" to "E8:98:48:32:24:F9:09:2F:57:5D:62:74:33:BB:21:ED:9D:12:5A:77:E3:63:5B:0D:A6:FC:18:FE:85:0A:02:D7",
      "BBL Device CA N7-V2" to "6A:85:4D:54:6E:D6:E3:CE:7A:21:12:65:7E:53:F4:55:53:74:41:3E:6F:5C:B5:5F:99:5D:1D:DD:7C:06:DC:69",
      "BBL Device CA N6-V2" to "68:BF:31:82:BC:32:D5:A5:45:4F:86:49:28:AB:AA:29:19:41:F6:D5:AC:6A:86:A0:E5:AD:6E:CF:E2:D5:47:7B",
      "BBL Device CA O1C2-V2" to "CE:66:7B:6C:00:1D:26:C3:4E:D9:73:33:FB:60:99:69:94:09:FC:3D:4E:12:42:9C:37:BA:EB:B0:5C:46:C6:0A",
      "BBL Device CA N10" to "CE:23:17:48:8B:7F:48:3A:0B:C8:C3:B1:41:72:0E:92:86:E9:69:4A:05:D0:5C:22:58:5D:C1:C1:5C:D0:A6:AD",
    )
    assertEquals(roots.mapValues { hex(it.value) }, bundled.roots.associate { it.name to it.sha256() })
    assertEquals(intermediates.map { it.first to hex(it.second) }.toSet(), bundled.intermediates.map { it.name to it.sha256() }.toSet())
  }

  @Test
  fun `every bundled intermediate chains to a bundled root`() {
    for (certificate in bundled.intermediates) assertTrue(bundled.issued(certificate), certificate.name)
    // The oldest root says nothing of what its key is for. Java must still take it as an issuer.
    val oldest = bundled.roots.single { it.name == "BBL CA" }
    assertEquals(null, oldest.keyUsage)
    val crossSigned = bundled.intermediates.filter { it.issuerX500Principal == oldest.subjectX500Principal }
    assertEquals(setOf("BBL CA2 RSA", "BBL CA2 ECC"), crossSigned.map { it.name }.toSet())
    val oldestOnly = PrinterAuthorities(listOf(oldest), bundled.intermediates)
    for (certificate in crossSigned) assertTrue(oldestOnly.issued(certificate), certificate.name)
    // The device authorities need neither the oldest root nor the cross-signing.
    val newestOnly = PrinterAuthorities(bundled.roots - oldest, emptyList())
    for (certificate in bundled.intermediates - crossSigned.toSet()) assertTrue(newestOnly.issued(certificate), certificate.name)
  }
}
