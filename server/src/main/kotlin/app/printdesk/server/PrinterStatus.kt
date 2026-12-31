package app.printdesk.server

import app.printdesk.status.PrinterState
import app.printdesk.status.ReportKind
import app.printdesk.status.StatusProblem
import app.printdesk.status.StatusProblem.Kind
import java.time.Instant
import kotlin.time.Duration

/** Reads what a printer says about itself (D23, D95). Never changes anything on the printer. */
fun interface PrinterStatusSource {
  /**
   * Listens for [listenFor] and gives back everything learned, including how far it got if it
   * failed. With [untilFull], stops as soon as a full report has arrived.
   */
  suspend fun read(target: PrinterTarget, listenFor: Duration, untilFull: Boolean): StatusReading
}

/** Not a data class, so that the access code cannot end up in a log through `toString`. */
class PrinterTarget(
  val host: String,
  val serial: String,
  val accessCode: String,
  val port: Int = 8883,
  /** The SHA-256 the certificate must have, as lowercase hex; null accepts any that names the serial. */
  val pinnedSha256: String? = null,
) {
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
) {
  /** Whether something accepted a connection at the address and port. */
  val isPortOpen get() = problem?.kind !in setOf(Kind.UNKNOWN_HOST, Kind.UNREACHABLE, Kind.PORT_CLOSED)

  val hasFullReport get() = reports.any { it.kind == ReportKind.FULL }
}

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
