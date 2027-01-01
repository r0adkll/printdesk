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

    /**
     * On first contact, no known authority issued the certificate (D101). The access code was not
     * sent. Trying again with the certificate's fingerprint accepted goes past this.
     */
    UNKNOWN_ISSUER,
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
