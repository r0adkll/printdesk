package app.printdesk.server

import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SecretsTest {
  private val key = Secrets.newKey()
  private val secrets = Secrets.fromText(key)

  @Test
  fun `a value opens only with the same key, for the same row, and untouched`() {
    val sealed = secrets.seal(TEST_CODE, "row-1")

    assertEquals(TEST_CODE, Secrets.fromText(" $key\n").open(sealed, "row-1"))
    assertNull(secrets.open(sealed, "row-2"))
    assertNull(Secrets.fromText(Secrets.newKey()).open(sealed, "row-1"))
    for (at in 0 until Base64.getDecoder().decode(sealed).size) {
      val bytes = Base64.getDecoder().decode(sealed).also { it[at] = (it[at].toInt() xor 1).toByte() }
      assertNull(secrets.open(Base64.getEncoder().encodeToString(bytes), "row-1"), "byte $at was changed")
    }
    for (junk in listOf("", "AAAA", "not base64")) assertNull(secrets.open(junk, "row-1"))
  }

  @Test
  fun `the same value is sealed differently each time, as nonce, text and tag`() {
    val sealed = List(2) { secrets.seal(TEST_CODE, "row-1") }

    assertNotEquals(sealed[0], sealed[1])
    assertEquals(12 + TEST_CODE.length + 16, Base64.getDecoder().decode(sealed[0]).size)
  }

  @Test
  fun `a new key is 32 bytes, and never the same`() {
    assertEquals(32, Base64.getDecoder().decode(key).size)
    assertNotEquals(key, Secrets.newKey())
    assertNull(secrets.problem)
  }

  @Test
  fun `a missing or malformed key is explained without being repeated`() {
    for (text in listOf(null, "", "  ", "not a key!", "c2hvcnQ=", key + key)) {
      val without = Secrets.fromText(text)

      val problem = assertNotNull(without.problem)
      assertContains(problem, "PRINTDESK_SECRET_KEY")
      if (!text.isNullOrBlank()) assertFalse(text in problem)
      assertFailsWith<SecretKeyException> { without.seal(TEST_CODE, "row-1") }
      assertFailsWith<SecretKeyException> { without.open("AAAAAAAAAAAAAAAAAAAAAAAA", "row-1") }
    }
  }

  @Test
  fun `the key comes from the environment and does not show in the settings`() {
    val config = Config.fromEnv(mapOf("PRINTDESK_SECRET_KEY" to key))

    assertNull(config.secrets.problem)
    assertFalse(key in config.toString())
    assertNotNull(Config.fromEnv(emptyMap()).secrets.problem)
  }
}
