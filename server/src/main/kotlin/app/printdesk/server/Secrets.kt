package app.printdesk.server

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** There is no usable key, so nothing can be encrypted or decrypted. */
class SecretKeyException(override val message: String) : Exception(message)

/**
 * Encrypts what must not be readable in the database or its backups, with a key that is only in
 * the server's environment (D96). AES-256-GCM; a sealed value is base64 of nonce, ciphertext and tag.
 */
class Secrets private constructor(
  private val key: SecretKeySpec?,
  /** Why there is no key, in words for the owner; null when there is one. */
  val problem: String?,
) {
  /** Throws [SecretKeyException] when there is no key. */
  fun requireKey() {
    problem?.let { throw SecretKeyException(it) }
  }

  /** [owner] is the id of the row the value is for; it opens for no other. */
  fun seal(text: String, owner: String): String {
    val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
    val sealed = cipher(Cipher.ENCRYPT_MODE, nonce, owner).doFinal(text.encodeToByteArray())
    return Base64.getEncoder().encodeToString(nonce + sealed)
  }

  /** Null when the value was sealed with another key or for another row, or is damaged. */
  fun open(sealed: String, owner: String): String? = try {
    val bytes = Base64.getDecoder().decode(sealed)
    if (bytes.size < NONCE_BYTES) {
      null
    } else {
      cipher(Cipher.DECRYPT_MODE, bytes.copyOf(NONCE_BYTES), owner)
        .doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES)
        .decodeToString()
    }
  } catch (_: IllegalArgumentException) {
    null
  } catch (_: GeneralSecurityException) {
    null
  }

  private fun cipher(mode: Int, nonce: ByteArray, owner: String): Cipher {
    requireKey()
    return Cipher.getInstance("AES/GCM/NoPadding").apply {
      init(mode, key, GCMParameterSpec(TAG_BITS, nonce))
      updateAAD(owner.encodeToByteArray())
    }
  }

  companion object {
    const val VARIABLE = "PRINTDESK_SECRET_KEY"
    private const val KEY_BYTES = 32
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    fun newKey(): String = Base64.getEncoder().encodeToString(ByteArray(KEY_BYTES).also(random::nextBytes))

    /** Never throws: a server with a bad key still has everything else to do. */
    fun fromText(text: String?): Secrets {
      if (text.isNullOrBlank()) {
        return Secrets(null, "the server needs $VARIABLE to keep access codes and read printers; see docs/DEPLOY.md")
      }
      val bytes = try {
        Base64.getDecoder().decode(text.trim())
      } catch (_: IllegalArgumentException) {
        null
      }
      if (bytes?.size != KEY_BYTES) {
        return Secrets(
          null,
          "the server needs $VARIABLE, and what it was given is not a key: it must be base64 of $KEY_BYTES bytes, " +
            "as 'printdesk secret-key' prints",
        )
      }
      return Secrets(SecretKeySpec(bytes, "AES"), null)
    }
  }
}
