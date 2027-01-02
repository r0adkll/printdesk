package app.printdesk.status

import kotlinx.serialization.Serializable

/** A machine's camera as the server has it (D121): whether it may be looked through, and how that stands. */
@Serializable
data class Camera(
  val machineId: String,
  /** Off unless a person switched it on for this machine. */
  val enabled: Boolean,
  /** How this model sends what its camera sees. Null while that is not known. */
  val kind: CameraKind?,
  val state: CameraState,
  /** [state] in a sentence to show. It names no address, serial or access code. */
  val message: String,
  /** What the printer and the network have to allow, in a few sentences to show. */
  val needs: String,
  /** When the server last tried to connect to the camera. Null when it has not since it started. */
  val lastTriedAtEpochMillis: Long? = null,
  /** When the newest picture the server has was taken. */
  val pictureAtEpochMillis: Long? = null,
  /** It was on, and the server switched it off by itself, as the machine got another serial or certificate. Until a person switches it again. */
  val offSinceMachineChanged: Boolean = false,
)

@Serializable
enum class CameraKind {
  /** Real video. */
  VIDEO,

  /** One picture after another, about one a second. */
  FRAMES,
}

@Serializable
enum class CameraState {
  /** Switched off in Printdesk. */
  OFF,

  /** Switched on, nobody is watching, and nothing is known to be wrong. */
  READY,
  CONNECTING,
  LIVE,

  /** The printer says that it gives no video to the local network. */
  OFF_ON_PRINTER,

  /** The printer refused the access code, or most likely did. It is not tried again until a person asks for that. */
  REFUSED,

  /** What answers does not have the certificate the machine was added with. The access code was not sent. */
  NOT_TRUSTED,

  /** The printer takes the access code elsewhere but ended the camera's connection: another program may be watching. */
  BUSY,

  UNREACHABLE,

  /** It was connected, and then broke off or went quiet. */
  INTERRUPTED,

  /** The model has no camera Printdesk can show. */
  NOT_SUPPORTED,

  /** The server shows as many cameras, or this one to as many viewers, as it will. */
  TOO_MANY,

  /** It was watched for so long that the server asks whether someone still does. */
  PAUSED,
}

@Serializable
data class SaveCamera(val enabled: Boolean)
