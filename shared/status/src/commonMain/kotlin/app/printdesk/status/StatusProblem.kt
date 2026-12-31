package app.printdesk.status

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Why a printer's status could not be read. [message] is plain enough to show, and never holds the access code. */
@Serializable
data class StatusProblem(val kind: Kind, val message: String) {
  // Named here because "Kind" alone would say nothing in the API's list of types.
  @Serializable
  @SerialName("StatusProblemKind")
  enum class Kind {
    UNKNOWN_HOST,
    UNREACHABLE,
    PORT_CLOSED,
    TLS_FAILED,

    /** The certificate names another serial. The access code was not sent. */
    WRONG_PRINTER,

    /** The certificate is not the one pinned when the machine was added. The access code was not sent. */
    CERTIFICATE_CHANGED,
    NOT_AUTHORIZED,
    SIGN_IN_FAILED,
    NOT_ALLOWED_TO_LISTEN,
    NO_REPORT,
    CONNECTION_CLOSED,
    REQUEST_REFUSED,

    /** The stored access code cannot be decrypted, so it must be entered again. Nothing was contacted. */
    CODE_NEEDED,
  }
}
