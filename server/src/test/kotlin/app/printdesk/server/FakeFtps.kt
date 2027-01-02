package app.printdesk.server

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Just enough of a printer's file service to test against, on this machine only: FTP inside TLS from
 * the first byte, which turns away a file's connection that does not use the control connection's
 * TLS session again. [RealFtpsServerTest] does the same with the real server it stands in for.
 */
class FakeFtps(serial: String = TEST_SERIAL, certificate: String = "first", private val address: InetAddress = InetAddress.getLoopbackAddress()) : AutoCloseable {
  /** What is on the printer. A file is there from when its upload begins. */
  val files = ConcurrentHashMap<String, ByteArray>()
  /** Every command, with the name of a file but never a password. */
  val commands: MutableList<String> = Collections.synchronizedList(mutableListOf())
  val passwords: MutableList<String> = Collections.synchronizedList(mutableListOf())
  /** Whether the TLS session was used again, for each file's connection. */
  val reused: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())

  @Volatile var storage = Storage.FINE
  /** Breaks both connections once it has taken that much of a file. */
  @Volatile var breaksAfter: Int? = null
  /** Says at the end of a whole upload that reading it failed, as some printers do. */
  @Volatile var complainsAtEnd = false
  /** Changes what it was given, but not how much. */
  @Volatile var garbles = false
  /** While set, an upload is not taken before it opens. */
  @Volatile var hold: CountDownLatch? = null

  /** Gives a port for the file that nothing listens on, as one behind a firewall looks. */
  @Volatile var hidesDataPort = false
  /** Turns away each file's connection, as if its TLS session were another. */
  @Volatile var refusesSessions = false
  /** What it says to a file it has no place for. A P2S and an H2D without a USB drive say this, and a P1S without its card 550. */
  @Volatile var cannotWrite = "553 Could not create file."

  enum class Storage { FINE, FULL, MISSING }

  private val tls = TestCertificates.tls(serial, certificate, Issued.BY_ROOT).serverSocketFactory
  private val server = listen()
  val port = server.localPort

  private fun listen() = (tls.createServerSocket(0, 5, address) as SSLServerSocket).apply { enabledProtocols = arrayOf("TLSv1.2") }

  init {
    thread(isDaemon = true, name = "fake-ftps") {
      while (!server.isClosed) {
        val socket = try {
          server.accept() as SSLSocket
        } catch (_: IOException) {
          break
        }
        thread(isDaemon = true, name = "fake-ftps-connection") {
          try {
            socket.use { Session(it).serve() }
          } catch (_: IOException) {
            // The client went away; the test looks at its side.
          }
        }
      }
    }
  }

  fun target(code: String = TEST_CODE, pin: String? = null) = PrinterTarget(address.hostAddress, TEST_SERIAL, code, port, pin)

  override fun close() = server.close()

  private inner class Session(private val control: SSLSocket) {
    private val input: BufferedReader
    private var data: SSLServerSocket? = null
    private var isSignedIn = false

    init {
      control.soTimeout = 20_000
      control.startHandshake()
      input = control.inputStream.bufferedReader()
    }

    private fun say(text: String) = control.outputStream.run { write("$text\r\n".encodeToByteArray()); flush() }

    fun serve() {
      say("220-Welcome")
      say("220 ready")
      while (true) {
        val line = input.readLine() ?: return
        val (command, argument) = line.substringBefore(' ') to line.substringAfter(' ', "")
        if (command == "PASS") passwords += argument else commands += line
        when {
          command == "USER" -> say("331 Please specify the password.")
          command == "PASS" -> {
            isSignedIn = argument == TEST_CODE
            say(if (isSignedIn) "230 Login successful." else "530 Login incorrect.")
          }
          command == "QUIT" -> return say("221 Goodbye.")
          !isSignedIn -> say("530 Please login with USER and PASS.")
          command in setOf("PBSZ", "PROT", "TYPE") -> say("200 OK")
          // Another address than this, as a printer behind a router would give. It must not be used.
          command == "PASV" -> listen().let { data = it; if (hidesDataPort) it.close(); say("227 Entering Passive Mode (192,0,2,77,${it.localPort shr 8},${it.localPort and 0xFF}).") }
          command == "EPSV" -> listen().let { data = it; say("229 Entering Extended Passive Mode (|||${it.localPort}|)") }
          command == "STOR" -> if (!store(argument)) return
          command == "SIZE" -> say(files[argument]?.let { "213 ${it.size}" } ?: "550 Could not get file size.")
          command == "DELE" -> say(if (files.remove(argument) != null) "250 Delete operation successful." else "550 Delete operation failed.")
          else -> say("500 Unknown command.")
        }
      }
    }

    private fun store(name: String): Boolean {
      if (storage == Storage.MISSING) {
        say(cannotWrite)
        return true
      }
      files[name] = ByteArray(0)
      say("150 Ok to send data.")
      (data!!.use { it.accept() } as SSLSocket).use { socket ->
        socket.soTimeout = 20_000
        socket.startHandshake()
        val isReused = socket.session.id.isNotEmpty() && socket.session.id.contentEquals(control.session.id)
        reused += isReused
        if (!isReused || refusesSessions) {
          say("522 SSL connection failed: session reuse required")
          return true
        }
        hold?.await()
        val taken = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
          val read = socket.inputStream.read(buffer)
          if (read < 0) break
          taken.write(buffer, 0, read)
          // A file deleted meanwhile stays gone, as on a real disk.
          files.computeIfPresent(name) { _, _ -> taken.toByteArray() }
          if (breaksAfter?.let { taken.size() >= it } == true) return false
          if (storage == Storage.FULL) {
            say("452 Insufficient storage space.")
            return true
          }
        }
        if (garbles) files.computeIfPresent(name) { _, bytes -> bytes.also { it[0] = (it[0] + 1).toByte() } }
      }
      say(if (complainsAtEnd) "426 Failure reading network stream." else "226 Transfer complete.")
      return true
    }
  }
}
