package app.printdesk.model

import kotlinx.serialization.Serializable

/** Who the server thinks is calling. */
@Serializable
data class Me(
  val name: String,
  /** "session" for a person signed in through the browser, "token" for an API token. */
  val via: String,
)

@Serializable
data class ApiToken(
  val id: String,
  val name: String,
  val createdAtEpochMillis: Long,
  val lastUsedAtEpochMillis: Long?,
  val revoked: Boolean,
)

@Serializable
data class CreateToken(val name: String)

/** Returned once, when a token is made. The secret cannot be read again. */
@Serializable
data class CreatedToken(val token: ApiToken, val secret: String)

/** How a person can sign in to this server. Readable without signing in. */
@Serializable
data class SignInOptions(
  /** True when browser sign-in through the provider is set up; go to /auth/login. */
  val provider: Boolean,
)
