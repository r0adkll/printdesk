package app.printdesk.server

import app.printdesk.status.PrinterState
import app.printdesk.status.ReportKind
import java.time.Instant
import kotlin.time.Duration

/** Reads what a printer says about itself (D23, D95). Never changes anything on the printer. */
fun interface PrinterStatusSource {
  /** Listens for [listenFor] and gives back everything learned, including how far it got if it failed. */
  suspend fun read(target: PrinterTarget, listenFor: Duration): StatusReading
}

/** Not a data class, so that the access code cannot end up in a log through `toString`. */
class PrinterTarget(val host: String, val serial: String, val accessCode: String, val port: Int = 8883) {
  init {
    // The serial becomes part of a topic name, where some characters have a meaning.
    require(isSerial(serial)) { "a serial number has only letters and digits" }
  }

  override fun toString() = "PrinterTarget($host:$port)"

  companion object {
    private val SERIAL = Regex("[A-Za-z0-9]{1,64}")

    fun isSerial(text: String) = SERIAL.matches(text)
  }
}

class StatusReading(
  /** Null when the connection never got as far as a certificate. */
  val certificate: PresentedCertificate?,
  /** Null when the handshake did not finish. */
  val tlsVersion: String?,
  val isSignedIn: Boolean,
  val fullStateRequest: FullStateRequest,
  val reports: List<ReceivedReport>,
  /** Null when no status report arrived. */
  val state: PrinterState?,
  /** What stopped the reading, or null when there is a state to show. */
  val problem: StatusProblem?,
)

class PresentedCertificate(
  val commonName: String?,
  val issuer: String,
  val validFrom: Instant,
  val validUntil: Instant,
  /** Of the whole certificate, as lowercase hex. */
  val sha256: String,
  val isForSerial: Boolean,
)

enum class FullStateRequest {
  NOT_SENT,

  /** Sent, and the connection stayed up. It is sent without asking for a receipt, so there is none. */
  SENT,

  /** The printer closed the connection after it, so a second connection only listened. */
  CONNECTION_CLOSED,
}

class ReceivedReport(val text: String, val kind: ReportKind)

/** [message] is plain enough to show as it is, and never holds the access code. */
class StatusProblem(val kind: Kind, val message: String) {
  enum class Kind {
    UNKNOWN_HOST,
    UNREACHABLE,
    PORT_CLOSED,
    TLS_FAILED,
    WRONG_PRINTER,
    NOT_AUTHORIZED,
    SIGN_IN_FAILED,
    NOT_ALLOWED_TO_LISTEN,
    NO_REPORT,
    CONNECTION_CLOSED,
    REQUEST_REFUSED,
  }
}
