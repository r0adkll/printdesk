package app.printdesk.live

import app.printdesk.status.MachineStatus
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Everything the server says over the live connection (D108), one JSON object to a text frame, told
 * apart by its `type`. Most only say that something changed, for the client to read again through the
 * API. `docs/LIVE.md` describes them for clients that are not written in Kotlin.
 */
@Serializable
sealed interface LiveMessage {

  /** Always the first. Statuses of the machines follow it. */
  @Serializable
  @SerialName("hello")
  data class Hello(val serverTimeEpochMillis: Long, val protocol: Int = PROTOCOL) : LiveMessage

  /** A job was made, changed or deleted, or one of its prints was. */
  @Serializable
  @SerialName("jobChanged")
  data class JobChanged(val jobId: String, val projectId: String, val deleted: Boolean = false) : LiveMessage

  /** A project was added or deleted, or the list's names or order changed. */
  @Serializable
  @SerialName("projectsChanged")
  data object ProjectsChanged : LiveMessage

  /** Something of one project changed. When it was [deleted], its jobs went with it. */
  @Serializable
  @SerialName("projectChanged")
  data class ProjectChanged(val projectId: String, val deleted: Boolean = false) : LiveMessage

  /** A machine was added, changed or deleted. Not sent for its status. */
  @Serializable
  @SerialName("machinesChanged")
  data object MachinesChanged : LiveMessage

  /** Printers, presets, materials, colors or recipes changed. */
  @Serializable
  @SerialName("settingsChanged")
  data object SettingsChanged : LiveMessage

  /** What `GET /machines/{id}/status` would answer now. */
  @Serializable
  @SerialName("machineStatus")
  data class MachineStatusChanged(val status: MachineStatus) : LiveMessage

  /** Something a person may want to be told of. Sent once, when it happens, and never again later. */
  @Serializable
  @SerialName("notification")
  data class Notification(
    /** Unique, so that a client that gets it twice can tell. */
    val id: String,
    val kind: NotificationKind,
    val jobId: String,
    val jobName: String,
    val projectId: String,
    /** The print it is about. This and the three after it are null when it is about the whole job, and this and [copy] when it is about several copies of a plate. */
    val printId: String?,
    val plateName: String?,
    val copy: Int?,
    val machineName: String?,
    /** One plain sentence or phrase, such as "Stopped on the printer at 61%". */
    val message: String,
    val atEpochMillis: Long,
  ) : LiveMessage

  companion object {
    /** Goes up only when a client that knows the older one would misunderstand. New types do not count. */
    const val PROTOCOL = 1

    private val json = Json {
      ignoreUnknownKeys = true
      encodeDefaults = true
    }

    fun encode(message: LiveMessage): String = json.encodeToString(serializer(), message)

    /** Null for a message of a type or shape this version does not know, which is to be passed over. */
    fun decode(text: String): LiveMessage? = try {
      json.decodeFromString(serializer(), text)
    } catch (_: SerializationException) {
      null
    }
  }
}

@Serializable
enum class NotificationKind {
  /** A machine finished a print. */
  PRINT_FINISHED,

  /** A print stopped at its machine, or the server lost sight of it there. */
  PRINT_NEEDS_ATTENTION,

  /** The last print of a job was done, or was cancelled with others done. */
  JOB_FINISHED,

  /** The server could not slice a plate. Once for all its copies that waited for the same slice. */
  SLICE_FAILED,
}
