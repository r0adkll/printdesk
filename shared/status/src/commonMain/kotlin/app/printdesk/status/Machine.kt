package app.printdesk.status

import kotlinx.serialization.Serializable

/**
 * One physical printer on the network (D96). Not a `Printer`, which is what a job is sliced for:
 * two machines of the same kind share one.
 */
@Serializable
data class Machine(
  val id: String,
  val name: String,
  /** The printer this is one of. */
  val printerId: String,
  /** An address or a name on the network. */
  val host: String,
  val serial: String,
  /** SHA-256 of the certificate the machine had when it was added, as lowercase hex. */
  val fingerprint: String,
  /** False when the stored access code cannot be decrypted, and so must be entered again. */
  val hasCode: Boolean,
  /**
   * Whether a known authority issued the certificate; false when someone added the machine without
   * that, null for one added before it was checked (D101).
   */
  val issuerVerified: Boolean? = null,
  /** Whether the server may send prints straight to it over the local network (D116). Off unless switched on. */
  val lanSend: Boolean = false,
  /** Whether its camera may be looked through (D121). Off unless switched on. */
  val camera: Boolean = false,
)

@Serializable
data class Machines(
  val machines: List<Machine>,
  /** Why the server can neither save machines nor read their status, or null when it can. */
  val statusUnavailable: String?,
)

/** Not a data class, so that the access code cannot end up in a log through `toString`. */
@Serializable
class SaveMachine(
  val name: String,
  val printerId: String,
  val host: String,
  val serial: String,
  /** Needed for a new machine or another serial. Left out, the stored one is kept. */
  val code: String? = null,
  /**
   * SHA-256 of the one certificate to accept although no known authority issued it. The access code
   * is then sent to whatever holds that certificate, so a person must have been shown it (D101).
   * Means nothing without a [code].
   */
  val acceptFingerprint: String? = null,
)

/** Not a data class, for the same reason as [SaveMachine]. */
@Serializable
class TestMachine(
  val host: String,
  val serial: String,
  val code: String,
  /** As in [SaveMachine]. */
  val acceptFingerprint: String? = null,
)

/** How far a connection to a machine got, stage by stage. */
@Serializable
data class MachineTest(
  /** Something accepted a connection at the address. */
  val reachable: Boolean,
  /** The TLS handshake finished. */
  val secure: Boolean,
  /** Whether the certificate names the serial; null when none was presented. */
  val certificateMatches: Boolean?,
  /** SHA-256 of the certificate presented, as lowercase hex. */
  val fingerprint: String?,
  val signedIn: Boolean,
  /** False beside a [state] means the state may be missing parts, such as the loaded spools. */
  val fullReport: Boolean,
  val state: PrinterState?,
  /** What stopped it, or null when the status was read. */
  val problem: StatusProblem?,
  /** Who the certificate says issued it; null when none was presented. */
  val issuer: String? = null,
  /**
   * Whether a known authority issued the certificate. Null when that was not looked at: no
   * certificate, one for another serial, or a machine whose certificate is already remembered.
   */
  val issuerVerified: Boolean? = null,
  /** How many certificates were presented, the machine's own included. */
  val certificateCount: Int? = null,
)

/** The answer when a machine was not saved because its status could not be read. */
@Serializable
data class MachineNotRead(val error: String, val test: MachineTest)

/** A machine's state, or why there is none: exactly one of [state] and [problem] is set. */
@Serializable
data class MachineStatus(
  val machineId: String,
  val machineName: String,
  /** When the machine was read, or was tried. A few seconds old when the answer was kept from an earlier request. */
  val readAtEpochMillis: Long,
  val state: PrinterState?,
  val problem: StatusProblem?,
  /**
   * The code of the Printdesk print that [state] is about: the one it is at, or was at last. Null when
   * what the machine prints names none, as with a file that is not from here.
   */
  val printCode: String? = null,
  /** Beside a [problem], when the machine was last heard. Null when it has not been since the server started. */
  val lastHeardAtEpochMillis: Long? = null,
)
