package app.printdesk.server

import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** How a fake printer came by its certificate. */
enum class Issued {
  /** By the test root itself, as the P1-series is reported to be by Bambu Lab's. */
  BY_ROOT,

  /** By a device authority under the root, which the printer sends along. */
  BY_DEVICE_CA_SENT,

  /** The same, but the printer sends only its own certificate. */
  BY_DEVICE_CA_NOT_SENT,

  /** By the root, for a time that is over. */
  BY_ROOT_LONG_AGO,

  /** By the printer itself. */
  BY_ITSELF,

  /** By an authority nobody knows, which the printer sends along. */
  BY_STRANGER,

  /** By a stranger that calls itself what the root is called, sent along too. */
  BY_NAMESAKE,

  /** By another printer, whose certificate the root did issue but which may issue none. */
  BY_ANOTHER_PRINTER,
}

/** Made-up authorities and the certificates they issue, made with the JDK's `keytool` as the tests need them. */
object TestCertificates {
  private const val PASSWORD = "for-the-test"
  private const val ROOT_NAME = "CN=Test Root"
  private const val AUTHORITY = "bc:c"

  private val folder = Files.createTempDirectory("test-certificates").toFile().also { folder ->
    Runtime.getRuntime().addShutdownHook(Thread { folder.deleteRecursively() })
  }
  private val contexts = ConcurrentHashMap<String, SSLContext>()
  private val fingerprints = ConcurrentHashMap<String, String>()
  private val pemIdentities = ConcurrentHashMap<String, Identity>()

  /** A key, and its certificate followed by those of its issuers. */
  private class Identity(val store: File, val key: PrivateKey, val chain: List<X509Certificate>)

  private val root by lazy { identity("root", ROOT_NAME, AUTHORITY) }
  private val deviceCa by lazy { identity("device-ca", "CN=Test Device CA", AUTHORITY, issuer = root) }
  private val stranger by lazy { identity("stranger", "CN=Stranger", AUTHORITY) }
  private val namesake by lazy { identity("namesake", ROOT_NAME, AUTHORITY) }
  private val anotherPrinter by lazy { identity("another-printer", "CN=01P00A000000009", issuer = root) }

  /** Knows the root only. */
  val rootOnly by lazy { PrinterAuthorities(listOf(root.chain.first()), emptyList()) }

  /** Knows the root, and has the device authority at hand for printers that do not send it. */
  val authorities by lazy { PrinterAuthorities(listOf(root.chain.first()), listOf(deviceCa.chain.first())) }

  /** What a printer named [serial] shows. The same arguments give the same certificate. */
  fun tls(serial: String, certificate: String, issued: Issued): SSLContext = contexts.computeIfAbsent("$serial-$certificate-$issued") { name ->
    val subject = "CN=$serial"
    val issuer = when (issued) {
      Issued.BY_ROOT, Issued.BY_ROOT_LONG_AGO -> root
      Issued.BY_DEVICE_CA_SENT, Issued.BY_DEVICE_CA_NOT_SENT -> deviceCa
      Issued.BY_ITSELF -> null
      Issued.BY_STRANGER -> stranger
      Issued.BY_NAMESAKE -> namesake
      Issued.BY_ANOTHER_PRINTER -> anotherPrinter
    }
    val printer = identity(name, subject, issuer = issuer, start = if (issued == Issued.BY_ROOT_LONG_AGO) "-60d" else "-1d")
    fingerprints[name] = printer.chain.first().sha256()
    val sent = when (issued) {
      Issued.BY_ROOT, Issued.BY_ROOT_LONG_AGO, Issued.BY_DEVICE_CA_NOT_SENT, Issued.BY_ITSELF -> 1
      else -> 2
    }
    val password = PASSWORD.toCharArray()
    val keys = KeyStore.getInstance("PKCS12").apply {
      load(null, null)
      setKeyEntry("printer", printer.key, password, printer.chain.take(sent).toTypedArray())
    }
    val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, password) }
    SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
  }

  /** The SHA-256 of what [tls] shows, as a machine has it saved. */
  fun fingerprint(serial: String, certificate: String = "first", issued: Issued = Issued.BY_ROOT): String {
    tls(serial, certificate, issued)
    return fingerprints.getValue("$serial-$certificate-$issued")
  }

  /** The key and certificate of a printer named [serial], for a server that reads them from a file. */
  fun pem(serial: String): String {
    val printer = pemIdentities.computeIfAbsent(serial) { identity("$serial-pem", "CN=$serial", issuer = root) }
    fun block(name: String, bytes: ByteArray) = "-----BEGIN $name-----\n${Base64.getMimeEncoder(64, "\n".encodeToByteArray()).encodeToString(bytes)}\n-----END $name-----\n"
    return block("PRIVATE KEY", printer.key.encoded) + block("CERTIFICATE", printer.chain.first().encoded)
  }

  /** Valid for 30 days from [start]; issued by itself when there is no [issuer]. */
  private fun identity(name: String, subject: String, extension: String? = null, issuer: Identity? = null, start: String = "-1d"): Identity {
    val store = File(folder, "$name.p12")
    val extensions = extension?.let { listOf("-ext", it) }.orEmpty()
    keytool(store, listOf("-genkeypair", "-keyalg", "RSA", "-keysize", "2048", "-dname", subject, "-startdate", start, "-validity", "30") + extensions)
    val keys = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, PASSWORD.toCharArray()) } }
    val key = keys.getKey("key", PASSWORD.toCharArray()) as PrivateKey
    if (issuer == null) return Identity(store, key, listOf(keys.getCertificate("key") as X509Certificate))

    val request = File(folder, "$name.csr")
    val answer = File(folder, "$name.cer")
    keytool(store, listOf("-certreq", "-file", request.path))
    keytool(issuer.store, listOf("-gencert", "-infile", request.path, "-outfile", answer.path, "-startdate", start, "-validity", "30") + extensions)
    return Identity(store, key, answer.inputStream().use(PrinterAuthorities::certificates) + issuer.chain)
  }

  /** The JDK has no public way to make a certificate, but it ships `keytool`, which does. */
  private fun keytool(store: File, arguments: List<String>) {
    val keytool = ProcessBuilder(
      listOf(File(System.getProperty("java.home"), "bin/keytool").path) + arguments +
        listOf("-alias", "key", "-storetype", "PKCS12", "-keystore", store.path, "-storepass", PASSWORD),
    ).redirectErrorStream(true).start()
    val output = keytool.inputStream.bufferedReader().readText()
    check(keytool.waitFor(30, TimeUnit.SECONDS) && keytool.exitValue() == 0) { "keytool failed: $output" }
  }
}
