package app.printdesk.server

import app.printdesk.status.CommandAnswer
import app.printdesk.status.PrinterControl
import app.printdesk.status.PrinterState
import app.printdesk.status.ReportKind
import app.printdesk.status.StatusProblem
import app.printdesk.status.StatusProblem.Kind
import java.time.Instant
import kotlin.time.Duration

/**
 * Reads what a printer says about itself (D23, D95). Never changes anything on the printer by itself;
 * [follow] hands out the one way there is to have it start a print (D116).
 */
interface PrinterStatusSource {
  /**
   * Listens for [listenFor] and gives back everything learned, including how far it got if it
   * failed. With [untilFull], stops as soon as a full report has arrived.
   */
  suspend fun read(target: PrinterTarget, listenFor: Duration, untilFull: Boolean): StatusReading

  /**
   * Stays connected and passes on what the printer says until the connection ends, and then answers
   * why it did (D108). The first state is held back until it is complete, or for [fullWithin]. A
   * printer that says nothing for that long is reported as a [Heard.Silence], and still listened to.
   */
  suspend fun follow(target: PrinterTarget, fullWithin: Duration, heard: suspend (Heard) -> Unit): StatusProblem
}

/** What following a printer brings. */
sealed interface Heard {
  /** [isFirst] on each new connection, when what led up to this state may have been missed. */
  class State(val state: PrinterState, val isFirst: Boolean, val control: PrinterControl = PrinterControl()) : Heard
  class Silence(val problem: StatusProblem) : Heard

  /** Comes first on each new connection. [starter] works for as long as that lasts. */
  class Connected(val starter: PrintStarter) : Heard

  /** The answer to a command, whoever gave it. */
  class Answered(val answer: CommandAnswer) : Heard
}

/** Has a printer start a print whose file is on it (D116). It takes that one command and no other, so nothing else can be sent. */
fun interface PrintStarter {
  /** Whether it was sent, once. Not whether the printer took it. */
  suspend fun start(command: StartCommand): Boolean
}

/** Not a data class, so that the access code cannot end up in a log through `toString`. */
class PrinterTarget(
  val host: String,
  val serial: String,
  val accessCode: String,
  val port: Int = 8883,
  /**
   * The SHA-256 the certificate must have, as lowercase hex. Null on first contact, when the
   * certificate must name the serial and come from a known authority (D101).
   */
  val pinnedSha256: String? = null,
  /**
   * On first contact, the SHA-256 of the one certificate a person has agreed to without a known
   * authority behind it. It lets no other one through.
   */
  val acceptedSha256: String? = null,
) {
  init {
    // The serial becomes part of a topic name, where some characters have a meaning.
    require(isSerial(serial)) { "a serial number has only letters and digits" }
  }

  override fun toString() = "PrinterTarget($host:$port)"

  companion object {
    private val SERIAL = Regex("[A-Za-z0-9]{1,64}")
    private val SHA256 = Regex("[0-9a-f]{64}")

    fun isSerial(text: String) = SERIAL.matches(text)

    /** As it is compared, from any usual way of writing one; null when [text] is not one. */
    fun sha256(text: String): String? = text.trim().replace(":", "").lowercase().takeIf(SHA256::matches)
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
  /** How many certificates the printer sent, this one included. */
  val sentCount: Int,
  /** Whether a known authority issued it. Null when that was not looked at: another serial's, or a pinned one. */
  val isIssuerKnown: Boolean?,
)

enum class FullStateRequest {
  NOT_SENT,

  /** Sent, and the connection stayed up. It is sent without asking for a receipt, so there is none. */
  SENT,

  /** The printer closed the connection after it, so a second connection only listened. */
  CONNECTION_CLOSED,
}

class ReceivedReport(val text: String, val kind: ReportKind)
