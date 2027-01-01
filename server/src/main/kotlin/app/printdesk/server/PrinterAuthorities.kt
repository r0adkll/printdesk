package app.printdesk.server

import java.io.InputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.cert.CertPathBuilder
import java.security.cert.CertStore
import java.security.cert.CertificateFactory
import java.security.cert.CollectionCertStoreParameters
import java.security.cert.PKIXBuilderParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509CertSelector
import java.security.cert.X509Certificate
import java.util.HexFormat

/**
 * Who may issue a printer's certificate (D101). Only [roots] are trusted. [intermediates] are
 * needed because a printer may send its own certificate and nothing else; they are trusted only as
 * far as a chain through them ends at a root.
 */
class PrinterAuthorities(val roots: List<X509Certificate>, val intermediates: List<X509Certificate>) {
  private val anchors = roots.map { TrustAnchor(it, null) }.toSet()

  /** Whether a chain that is valid now leads from [leaf] to a root. What the printer [sent] along may help, but proves nothing. */
  fun issued(leaf: X509Certificate, sent: List<X509Certificate> = emptyList()): Boolean = try {
    val parameters = PKIXBuilderParameters(anchors, X509CertSelector().apply { certificate = leaf }).apply {
      // Looking for revocations would contact something other than the printer.
      isRevocationEnabled = false
      addCertStore(CertStore.getInstance("Collection", CollectionCertStoreParameters(listOf(leaf) + sent + intermediates)))
    }
    CertPathBuilder.getInstance("PKIX").build(parameters)
    true
  } catch (_: GeneralSecurityException) {
    false
  }

  companion object {
    private const val FOLDER = "/bambu-ca"

    /** One for each series of printer. To add one, see the README beside them. */
    private val DEVICE_FILES = listOf("p2s-n7-v2.cer", "x2c-n6-v2.cer", "h2c-o1c2-v2.cer", "h3c-n10.cer")

    /** Bambu Lab's own, as they were when this version of Printdesk was made. */
    val bundled: PrinterAuthorities by lazy {
      val (roots, crossSigned) = read("$FOLDER/printer.cer").partition { it.subjectX500Principal == it.issuerX500Principal }
      PrinterAuthorities(roots, crossSigned + DEVICE_FILES.flatMap { read("$FOLDER/device/$it") })
    }

    private fun read(path: String): List<X509Certificate> =
      checkNotNull(PrinterAuthorities::class.java.getResourceAsStream(path)) { "$path is missing" }.use(::certificates)

    fun certificates(input: InputStream): List<X509Certificate> =
      CertificateFactory.getInstance("X.509").generateCertificates(input).map { it as X509Certificate }
  }
}

/** Of the whole certificate, as lowercase hex. */
internal fun X509Certificate.sha256(): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encoded))
