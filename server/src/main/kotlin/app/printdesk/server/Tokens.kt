package app.printdesk.server

import app.printdesk.model.ApiToken
import app.printdesk.model.CreatedToken
import app.printdesk.server.db.Api_token
import app.printdesk.server.db.PrintdeskDb
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

class Tokens(
  private val db: PrintdeskDb,
  private val clock: () -> Long,
  private val random: SecureRandom = SecureRandom(),
) {

  fun create(name: String): CreatedToken {
    require(name.isNotBlank()) { "a token needs a name" }
    val secret = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
    val id = UUID.randomUUID().toString()
    db.apiTokenQueries.insert(id, name.trim(), hash(secret), clock())
    return CreatedToken(db.apiTokenQueries.byId(id).executeAsOne().toModel(), secret)
  }

  /** The token this secret belongs to, if it exists and has not been revoked. Records the use. */
  fun authenticate(secret: String): ApiToken? {
    if (!secret.startsWith(PREFIX)) return null
    val row = db.apiTokenQueries.activeByHash(hash(secret)).executeAsOneOrNull() ?: return null
    db.apiTokenQueries.touch(clock(), row.id)
    return row.toModel()
  }

  fun list(): List<ApiToken> = db.apiTokenQueries.newestFirst().executeAsList().map { it.toModel() }

  /** True when a live token was revoked; false when there was none with that id. */
  fun revoke(id: String): Boolean {
    val live = db.apiTokenQueries.byId(id).executeAsOneOrNull()?.takeIf { it.revoked_at == null } ?: return false
    db.apiTokenQueries.revoke(clock(), live.id)
    return true
  }

  private fun Api_token.toModel() = ApiToken(id, name, created_at, last_used_at, revoked = revoked_at != null)

  // The secret is 256 random bits, so a plain SHA-256 is enough: there is nothing to brute-force.
  private fun hash(secret: String): String =
    MessageDigest.getInstance("SHA-256").digest(secret.encodeToByteArray()).joinToString("") { "%02x".format(it) }

  private companion object {
    const val PREFIX = "pd_"
  }
}
