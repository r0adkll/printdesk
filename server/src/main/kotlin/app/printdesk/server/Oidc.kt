package app.printdesk.server

import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.URLBuilder
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** Sign-in through an OpenID Connect provider (Pocket ID in the owner's setup). */
data class OidcConfig(
  val issuer: String,
  val clientId: String,
  val clientSecret: String,
  /** Emails, usernames or subject ids allowed to sign in. Everyone else is refused. */
  val allowed: Set<String>,
)

data class OidcUser(val subject: String, val name: String, val email: String?, val username: String?)

class OidcException(message: String) : Exception(message)

/**
 * The authorization-code flow with PKCE. The user's identity is read from the provider's userinfo
 * endpoint with the access token just issued to us over TLS, so no token signature is verified here.
 */
class Oidc(private val config: OidcConfig, private val publicUrl: String, private val http: HttpClient) {

  private data class Endpoints(val authorization: String, val token: String, val userinfo: String)

  @Volatile private var endpoints: Endpoints? = null

  val redirectUri: String get() = publicUrl.trimEnd('/') + "/auth/callback"

  fun newState(): String = randomUrlSafe(24)

  fun newVerifier(): String = randomUrlSafe(48)

  suspend fun authorizationUrl(state: String, verifier: String): String {
    val challenge = Base64.getUrlEncoder().withoutPadding()
      .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray()))
    return URLBuilder(discover().authorization).apply {
      parameters.append("response_type", "code")
      parameters.append("client_id", config.clientId)
      parameters.append("redirect_uri", redirectUri)
      parameters.append("scope", "openid profile email")
      parameters.append("state", state)
      parameters.append("code_challenge", challenge)
      parameters.append("code_challenge_method", "S256")
    }.buildString()
  }

  suspend fun exchange(code: String, verifier: String): OidcUser {
    val found = discover()
    val tokenResponse = http.submitForm(
      url = found.token,
      formParameters = parameters {
        append("grant_type", "authorization_code")
        append("code", code)
        append("redirect_uri", redirectUri)
        append("client_id", config.clientId)
        append("client_secret", config.clientSecret)
        append("code_verifier", verifier)
      },
    )
    if (!tokenResponse.status.isSuccess()) throw OidcException("the provider refused the sign-in code")
    val accessToken = parse(tokenResponse.bodyAsText()).string("access_token")
      ?: throw OidcException("the provider returned no access token")

    val userResponse = http.get(found.userinfo) { bearerAuth(accessToken) }
    if (!userResponse.status.isSuccess()) throw OidcException("the provider would not say who signed in")
    val claims = parse(userResponse.bodyAsText())
    val subject = claims.string("sub") ?: throw OidcException("the provider returned no subject")
    val username = claims.string("preferred_username")
    val email = claims.string("email")
    return OidcUser(subject, claims.string("name") ?: username ?: email ?: subject, email, username)
  }

  fun isAllowed(user: OidcUser): Boolean {
    val identities = listOfNotNull(user.subject, user.email, user.username).map { it.lowercase() }
    return identities.any { it in config.allowed }
  }

  private suspend fun discover(): Endpoints {
    endpoints?.let { return it }
    val response = http.get(config.issuer.trimEnd('/') + "/.well-known/openid-configuration")
    if (!response.status.isSuccess()) throw OidcException("the sign-in provider could not be reached")
    val document = parse(response.bodyAsText())
    fun required(key: String) = document.string(key) ?: throw OidcException("the sign-in provider does not publish '$key'")
    return Endpoints(required("authorization_endpoint"), required("token_endpoint"), required("userinfo_endpoint"))
      .also { endpoints = it }
  }

  private fun parse(text: String): JsonObject = try {
    Json.parseToJsonElement(text).jsonObject
  } catch (e: Exception) {
    throw OidcException("the sign-in provider sent something that is not JSON")
  }

  private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

  private fun randomUrlSafe(bytes: Int): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also(SecureRandom()::nextBytes))
}
