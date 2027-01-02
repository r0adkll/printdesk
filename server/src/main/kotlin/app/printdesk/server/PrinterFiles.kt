package app.printdesk.server

import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/** Puts sliced files on a printer, and takes back those it put there (D116). Nothing else on the printer is read, listed or changed. */
interface PrinterFiles {
  /**
   * Puts [file] in the printer's top folder as [name] and answers the MD5 of what was sent. Throws
   * [PrinterFilesException]. What a failed or cancelled upload left is deleted again, when that can be done.
   */
  suspend fun upload(target: PrinterTarget, name: String, file: File, sent: (Long) -> Unit = {}): String

  /** Deletes a file put there by [upload]. False when it could not be. */
  suspend fun delete(target: PrinterTarget, name: String): Boolean
}

/** A file did not get to the printer. [message] is plain enough to show, and never holds the access code. */
class PrinterFilesException(
  val kind: Kind,
  override val message: String,
  /** What failed after the printer had begun to write the file, and could not be deleted, is left there in part. */
  val leftBehind: Boolean = false,
  val step: Step? = null,
  /** The printer's answer that ended it, where there was one: its FTP code, and its words without what should not be passed on. */
  val code: Int? = null,
  val reply: String? = null,
) : Exception(message) {
  enum class Kind { UNREACHABLE, NOT_TRUSTED, NOT_AUTHORIZED, STORAGE, REFUSED, DROPPED }

  /** How far it got. [logged] is for the server's log. */
  enum class Step(val logged: String) {
    CONNECT("connecting"), GREETING("the greeting"), SIGN_IN("signing in"), SETTINGS("PBSZ, PROT and TYPE"), PASSIVE("asking for a port (PASV)"),
    DATA_CONNECT("opening the connection for the file"), STORE("STOR"), DATA_TLS("securing the connection for the file"), DATA("sending the file"),
    CONFIRM("the answer after the file"), SIZE("SIZE"),
  }

  /** The printer has no place for the file, or none it may write to. */
  val cannotWrite get() = kind == Kind.STORAGE && (code == 550 || code == 553)

  /** One line with the step and the answer. [hasStorage] is what the machine says of a card or drive in it. */
  fun log(print: String, machine: String, hasStorage: Boolean?) = LOG.warn(
    "uploading print {} to machine '{}' failed at {}: {}{}; the machine says it has a card or drive: {}",
    print, machine, step?.logged ?: "an unknown step", answered(code, reply) ?: cause?.javaClass?.simpleName ?: kind.name,
    if (leftBehind) ", with part of the file left there" else "", hasStorage ?: "nothing",
  )

  companion object {
    private val LOG = LoggerFactory.getLogger(PrinterFiles::class.java)

    fun answered(code: Int?, reply: String?) = code?.let { if (reply.isNullOrBlank()) "$it" else "$it \"$reply\"" }
  }
}

/**
 * Talks to the printer's own file service: FTP inside TLS from the first byte ("implicit FTPS"),
 * signed in with the access code.
 *
 * The service wants the TLS session of the control connection used again for each file's connection
 * (`require_ssl_reuse` in vsftpd, which the printers are reported to run), and turns it away otherwise.
 * Java does use sessions again, but finds them by host and port, and the two connections have
 * different ports. So [DataSocket] gives the control connection's port as its own. And of a server that
 * hands out session tickets Java uses no TLS 1.2 session again at all, so it is told not to ask for them,
 * with the setting the JDK documents for that. It holds for this whole program, where it costs nothing:
 * sessions are then found by their ids.
 */
class FtpsPrinterFiles(
  /** Applies to each step on its own. */
  private val stepTimeout: Duration = 15.seconds,
  /** How long an upload can go without the printer taking anything, and how long it may take to write the end of it. */
  private val stallTimeout: Duration = 60.seconds,
  private val authorities: PrinterAuthorities = PrinterAuthorities.bundled,
  private val username: String = "bblp",
) : PrinterFiles {

  override suspend fun upload(target: PrinterTarget, name: String, file: File, sent: (Long) -> Unit): String {
    require(isPlain(name)) { "not a name for a file on a printer" }
    val session = Session(target)
    var hasBegun = false
    try {
      return closingWhenCancelled(session) { it.signIn(); it.store(name, file, { hasBegun = true }, sent) }
    } catch (e: CancellationException) {
      if (hasBegun) withContext(NonCancellable) { delete(target, name) }
      throw e
    } catch (e: PrinterFilesException) {
      // On a connection of its own, as the first may be gone or still have answers on the way.
      throw if (hasBegun && !delete(target, name)) PrinterFilesException(e.kind, e.message, leftBehind = true, e.step, e.code, e.reply).apply { initCause(e.cause) } else e
    }
  }

  override suspend fun delete(target: PrinterTarget, name: String): Boolean {
    require(isPlain(name)) { "not a name for a file on a printer" }
    return try {
      closingWhenCancelled(Session(target)) { it.signIn(); it.delete(name) }
    } catch (_: PrinterFilesException) {
      false
    }
  }

  /** Blocking work on sockets cannot be interrupted, but ends when they are closed. */
  private suspend fun <T> closingWhenCancelled(session: Session, work: (Session) -> T): T = coroutineScope {
    // Inside, so that what it throws is told apart from being cancelled.
    val working = async(Dispatchers.IO) { runCatching { session.use { session.explained(work) } } }
    val watching = launch {
      while (true) {
        delay(WATCH_EVERY)
        if (session.isStalled) session.abort()
      }
    }
    try {
      working.await().getOrThrow()
    } catch (e: CancellationException) {
      session.abort()
      throw e
    } finally {
      watching.cancel()
    }
  }

  private inner class Session(private val target: PrinterTarget) : Closeable {
    private val trust = PrinterTrustManager(target, authorities)
    // One for each session, so that there is never another printer's TLS session to find.
    private val tls = SSLContext.getInstance("TLSv1.2").apply { init(null, arrayOf(trust), null) }
    private val sockets = mutableListOf<Socket>()
    private lateinit var address: InetAddress
    private lateinit var control: SSLSocket
    private lateinit var answers: BufferedReader
    private val started = TimeSource.Monotonic.markNow()
    /** When the printer last took something, in milliseconds since [started]; negative while nothing is being sent. */
    private val lastMoved = AtomicLong(-1)
    @Volatile private var isAborted = false
    @Volatile private var hasSignedIn = false
    @Volatile private var step = Step.CONNECT

    val isStalled get() = lastMoved.get().let { it >= 0 && started.elapsedNow().inWholeMilliseconds - it > stallTimeout.inWholeMilliseconds }

    fun signIn() {
      address = InetAddress.getByName(target.host)
      control = secured(opened(Socket(), target.port))
      answers = control.inputStream.bufferedReader()
      step = Step.GREETING
      expect(answer(), 220)
      step = Step.SIGN_IN
      send("USER $username")
      val asked = answer()
      if (asked.code != 230) {
        expect(asked, 331)
        send("PASS ${target.accessCode}")
        val signedIn = answer()
        if (signedIn.code == 530) throw failed(Kind.NOT_AUTHORIZED, "The printer's file service refused the access code (${signedIn.shown}).", signedIn)
        expect(signedIn, 230)
      }
      hasSignedIn = true
      step = Step.SETTINGS
      command("PBSZ 0", 200)
      command("PROT P", 200)
      command("TYPE I", 200)
    }

    fun store(name: String, file: File, begun: () -> Unit, sent: (Long) -> Unit): String {
      val size = file.length()
      step = Step.PASSIVE
      val port = dataPort()
      step = Step.DATA_CONNECT
      val plain = opened(DataSocket(target.port), port)
      step = Step.STORE
      send("STOR $name")
      // Told before the answer is in, as the file is there from then on.
      begun()
      val go = answer()
      if (go.code != 150 && go.code != 125) throw refused(go)
      val md5 = MessageDigest.getInstance("MD5")
      var total = 0L
      var broke: IOException? = null
      try {
        lastMoved.set(started.elapsedNow().inWholeMilliseconds)
        step = Step.DATA_TLS
        secured(plain).use { data ->
          step = Step.DATA
          val out = data.outputStream
          file.inputStream().use { input ->
            val buffer = ByteArray(CHUNK)
            while (true) {
              val read = input.read(buffer)
              if (read < 0) break
              out.write(buffer, 0, read)
              md5.update(buffer, 0, read)
              total += read
              lastMoved.set(started.elapsedNow().inWholeMilliseconds)
              sent(total)
            }
          }
          out.flush()
          // Says that the end is the end, and not a connection that broke.
          data.shutdownOutput()
        }
      } catch (e: IOException) {
        if (isAborted) throw e
        broke = e
      } finally {
        lastMoved.set(-1)
      }
      control.soTimeout = stallTimeout.inWholeMilliseconds.toInt()
      val done = try {
        answer()
      } catch (e: IOException) {
        throw broke ?: e.also { step = Step.CONFIRM }
      }
      control.soTimeout = stepTimeout.inWholeMilliseconds.toInt()
      if (broke == null) step = Step.CONFIRM
      // No room, no place, or no connection for the file: there is nothing to ask the size of.
      if (done.code in setOf(552, 452, 553, 522, 425)) throw refused(done)
      // Some printers say that reading broke off although they have all of it, so the size decides then.
      if (broke != null || done.code !in DONE) {
        if (sizeOf(name) != size) throw if (done.code in DONE) failed(Kind.DROPPED, "The connection for the file broke, and the printer does not have all of it.") else refused(done)
      } else {
        sizeOf(name)?.let { if (it != size) throw failed(Kind.DROPPED, "Only $it of the file's $size bytes got to the printer.") }
      }
      if (total != size) throw failed(Kind.DROPPED, "The sliced file changed while it was being sent.")
      goodbye()
      return HexFormat.of().formatHex(md5.digest())
    }

    fun delete(name: String): Boolean {
      send("DELE $name")
      // 550 is that there is no such file, which is as good.
      return (answer().code in setOf(250, 200, 550)).also { goodbye() }
    }

    /** Null when the printer does not say. */
    private fun sizeOf(name: String): Long? {
      val before = step
      step = Step.SIZE
      send("SIZE $name")
      // What is wrong with the size is wrong with the step before it.
      return answer().also { step = before }.takeIf { it.code == 213 }?.text?.trim()?.substringAfterLast(' ')?.toLongOrNull()
    }

    /** The port for the file. The address that comes with it is passed over: it is the printer's, and nothing else is ever connected to. */
    private fun dataPort(): Int {
      val answer = if (address is Inet6Address) {
        send("EPSV")
        answer().also { expect(it, 229) }.let { EXTENDED.find(it.text)?.groupValues?.get(1)?.toInt() }
      } else {
        send("PASV")
        answer().also { expect(it, 227) }.let { PASSIVE.find(it.text)?.let { found -> found.groupValues[1].toInt() * 256 + found.groupValues[2].toInt() } }
      }
      return answer?.takeIf { it in 1..65535 } ?: throw failed(Kind.REFUSED, "The printer's file service gave no port for the file.")
    }

    private fun opened(socket: Socket, port: Int): Socket {
      synchronized(sockets) {
        if (isAborted) throw IOException("aborted")
        sockets += socket
      }
      socket.connect(InetSocketAddress(address, port), stepTimeout.inWholeMilliseconds.toInt())
      socket.soTimeout = stepTimeout.inWholeMilliseconds.toInt()
      return socket
    }

    private fun secured(socket: Socket): SSLSocket {
      // Named after the serial, so that no server name is sent, as for the status (see MqttPrinterStatus).
      val secured = tls.socketFactory.createSocket(socket, target.serial, socket.port, true) as SSLSocket
      synchronized(sockets) { sockets += secured }
      secured.enabledProtocols = arrayOf("TLSv1.2")
      // Whose certificate it is, is checked by the trust manager. Saying here that it is checked has Java use
      // a session again also with printers that lack a newer part of TLS 1.2 (the extended master secret).
      secured.sslParameters = secured.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
      secured.startHandshake()
      return secured
    }

    private fun command(text: String, expected: Int) {
      send(text)
      expect(answer(), expected)
    }

    private fun send(text: String) {
      control.outputStream.write("$text\r\n".encodeToByteArray())
      control.outputStream.flush()
    }

    private inner class Answer(val code: Int, val text: String) {
      val reply get() = withoutSecrets(text)
      val shown get() = PrinterFilesException.answered(code, reply)
    }

    /** What a printer says can hold where and which it is. */
    private fun withoutSecrets(text: String) = listOf(target.accessCode, target.serial, target.host).filter { it.isNotEmpty() }
      .fold(text) { left, secret -> left.replace(secret, "…", ignoreCase = true) }.replace(ADDRESS, "…")

    private fun failed(kind: Kind, message: String, answer: Answer? = null) = PrinterFilesException(kind, message, step = step, code = answer?.code, reply = answer?.reply)

    /** One answer, which can go on over several lines: the last has its code followed by a space. */
    private fun answer(): Answer {
      val first = line()
      val code = first.take(3).toIntOrNull() ?: throw failed(Kind.REFUSED, "The printer's file service answered in a way that is not FTP.")
      if (first.getOrNull(3) == '-') {
        var lines = 0
        while (!line().startsWith("$code ")) if (++lines > MAX_LINES) throw IOException("an endless answer")
      }
      return Answer(code, first.drop(4).filterNot(Char::isISOControl).take(MAX_SHOWN))
    }

    private fun line(): String {
      val line = StringBuilder()
      while (true) {
        val next = answers.read()
        if (next < 0) throw IOException("the control connection ended")
        if (next == '\n'.code) return line.toString().trimEnd('\r')
        if (line.length < MAX_LINE) line.append(next.toChar())
      }
    }

    private fun expect(answer: Answer, code: Int) {
      if (answer.code != code) throw refused(answer)
    }

    /** Each cause in its own words, with the printer's answer, so that one is not taken for another. */
    private fun refused(answer: Answer): PrinterFilesException {
      val shown = answer.shown
      return when (answer.code) {
        421 -> failed(Kind.REFUSED, "The printer's file service takes no more connections right now ($shown). Try again in a few minutes. If it stays like this, restart the printer.", answer)
        452, 552 -> failed(Kind.STORAGE, "The printer's storage is full ($shown).", answer)
        // Measured by others: a P1S without its card says 550, and an H2D without a drive 553.
        550, 553 -> failed(Kind.STORAGE, "The printer could not write the file ($shown). Check that an SD card or USB drive is in it, and that it is not write-protected.", answer)
        425 -> failed(Kind.REFUSED, "The printer saw no connection for the file ($shown). A firewall between the server and the printer may be in the way.", answer)
        426, 451 -> failed(Kind.DROPPED, "The printer broke off the upload ($shown).", answer)
        522 -> failed(Kind.REFUSED, "The printer's file service did not take the connection for the file, as it did not see the same TLS session ($shown).", answer)
        else -> failed(Kind.REFUSED, "The printer's file service refused at ${step.logged}: $shown.", answer)
      }
    }

    private fun goodbye() = try {
      send("QUIT")
      answer()
      Unit
    } catch (_: IOException) {
      // What was asked for is done.
    }

    /** Has [work] throw only what can be shown. */
    fun <T> explained(work: (Session) -> T): T = try {
      work(this)
    } catch (e: UnknownHostException) {
      throw PrinterFilesException(Kind.UNREACHABLE, "There is no address for the name '${target.host}'.")
    } catch (e: IOException) {
      throw problem(e).apply { initCause(e) }
    }

    private fun problem(e: IOException): PrinterFilesException = when {
      trust.isPinBroken || trust.presented?.isForSerial == false ->
        failed(Kind.NOT_TRUSTED, if (hasSignedIn) "The connection for the file shows another certificate than the printer that was added. The file was not sent." else "The file service shows another certificate than the printer that was added. The access code was not sent.")
      trust.isIssuerRefused -> failed(Kind.NOT_TRUSTED, "No known authority issued the file service's certificate. The access code was not sent.")
      hasSignedIn -> failed(Kind.DROPPED, broken(e))
      e is ConnectException || e is NoRouteToHostException ->
        failed(Kind.UNREACHABLE, "The printer's file service (port ${target.port}) cannot be reached. It is closed unless the printer is in LAN-only mode with Developer Mode, or a firewall is in the way.")
      e is SSLException -> failed(Kind.UNREACHABLE, "The printer's file service did not make a secure connection.")
      else -> failed(Kind.UNREACHABLE, "The printer's file service (port ${target.port}) does not answer.")
    }

    /** What went wrong once the access code was taken, when the printer said nothing about it. */
    private fun broken(e: IOException): String {
      val isLate = isAborted || e is SocketTimeoutException
      return when (step) {
        Step.DATA_CONNECT ->
          "The printer took the access code, but the second connection, for the file itself, could not be opened. A firewall is probably in the way: the server must reach the printer on the high TCP ports (1024 to 65535) too, not only on ${target.port}."
        Step.DATA_TLS -> "The printer did not make a secure connection for the file."
        Step.DATA -> if (isLate) "The printer stopped taking the file." else "The connection to the printer broke while the file was being sent."
        Step.CONFIRM -> if (isLate) "The printer was sent all of the file, but did not say that it has it." else "The connection to the printer broke while the file was being sent."
        else -> if (isLate) "The printer's file service stopped answering at ${step.logged}." else "The connection to the printer's file service broke at ${step.logged}."
      }
    }

    fun abort() {
      isAborted = true
      // Those underneath first: closing a TLS connection would wait for its last words to be taken.
      synchronized(sockets) { sockets.toList() }.sortedBy { it is SSLSocket }.forEach(::closeQuietly)
    }

    override fun close() = synchronized(sockets) { sockets.toList() }.asReversed().forEach(::closeQuietly)

    private fun closeQuietly(socket: Socket) = try {
      socket.close()
    } catch (_: IOException) {
      // It is no longer wanted either way.
    }
  }

  /** The connection for a file, which passes for one to [controlPort] so that Java finds the TLS session to use again. */
  private class DataSocket(private val controlPort: Int) : Socket() {
    override fun getPort() = if (isConnected) controlPort else super.getPort()
  }

  companion object {
    const val PORT = 990
    private const val TICKETS = "jdk.tls.client.enableSessionTicketExtension"

    init {
      // Read each time a TLS context is made.
      System.setProperty(TICKETS, "false")
    }

    private const val CHUNK = 1 shl 16
    private const val MAX_LINES = 100
    private const val MAX_LINE = 1000
    private const val MAX_SHOWN = 200
    private val WATCH_EVERY = 1.seconds
    private val DONE = setOf(226, 250)
    private val PASSIVE = Regex("\\d{1,3},\\d{1,3},\\d{1,3},\\d{1,3},(\\d{1,3}),(\\d{1,3})")
    /** An IP address, also as FTP writes one: with commas, and the port behind it. */
    private val ADDRESS = Regex("\\b\\d{1,3}(?:[.,]\\d{1,3}){3,5}\\b|(?<![\\w:])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?![\\w:])")
    private val EXTENDED = Regex("\\|\\|\\|(\\d{1,5})\\|")

    /** Without a folder, and with nothing that could end the command it is put in. */
    private fun isPlain(name: String) = name.isNotBlank() && '/' !in name && name.none(Char::isISOControl)
  }
}

private typealias Kind = PrinterFilesException.Kind

private typealias Step = PrinterFilesException.Step
