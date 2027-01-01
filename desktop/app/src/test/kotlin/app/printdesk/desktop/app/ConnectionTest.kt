package app.printdesk.desktop.app

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tokens in memory, standing in for the Keychain. */
internal class FakeVault : TokenVault {
  val tokens = mutableMapOf<String, String>()
  /** Why every call fails, when it should. */
  var refuse: String? = null
  /** True when a token written comes back as something else. */
  var garbles = false
  /** Why deleting alone fails, when it should. */
  var refuseDelete: String? = null
  /** Why reading alone fails, when it should. */
  var refuseRead: String? = null
  /** Every server a delete was asked for. */
  val deletes = mutableListOf<String>()

  private fun check() { refuse?.let { throw KeychainRefusal(it) } }
  override fun read(server: String): String? { check(); refuseRead?.let { throw KeychainRefusal(it) }; return tokens[server] }
  override fun write(server: String, token: String) { check(); tokens[server] = if (garbles) "$token?" else token }
  override fun delete(server: String) { deletes += server; check(); refuseDelete?.let { throw KeychainRefusal(it) }; tokens.remove(server) }
}

/** Where the connection and its token are kept (D91). Nothing here touches a real Keychain. */
class ConnectionTest {
  private val root: File = Files.createTempDirectory("printdesk-connection").toFile()
  private val file = File(root, "connection.json")
  private val vault = FakeVault()
  private val store = ConnectionStore(file, vault)
  private val connection = Connection("https://printdesk.test", "pd_secret")
  private val old = """{"server":"https://printdesk.test","token":"pd_secret"}"""
  @AfterTest fun cleanUp() { root.deleteRecursively() }

  @Test
  fun `a saved token is in the vault and not in the file`() {
    store.save(connection)

    assertEquals("""{"server":"https://printdesk.test"}""", file.readText())
    assertEquals(mapOf("https://printdesk.test" to "pd_secret"), vault.tokens.toMap())
    assertEquals(connection, store.load())
    // Another server's connection takes its place, and the first one's token does not stay behind.
    store.save(Connection("https://other.test", "pd_other"))
    assertEquals(mapOf("https://other.test" to "pd_other"), vault.tokens.toMap())
  }

  @Test
  fun `without a vault the token is kept in the file, as it was`() {
    val plain = ConnectionStore(file, null)
    plain.save(connection)

    assertEquals(old, file.readText())
    assertEquals(connection, plain.load())
    plain.forget()
    assertNull(plain.load())
  }

  @Test
  fun `a token from before the vault is moved into it`() {
    file.writeText(old)

    assertEquals(connection, store.load())
    assertEquals("""{"server":"https://printdesk.test"}""", file.readText())
    assertEquals("pd_secret", vault.tokens["https://printdesk.test"])
    assertEquals(connection, store.load())
  }

  @Test
  fun `a token the vault does not give back the same, or refuses, stays in the file until it can be moved`() {
    file.writeText(old)

    vault.garbles = true
    assertEquals(connection, store.load())
    assertEquals(old, file.readText())

    vault.garbles = false
    vault.refuse = "locked"
    assertEquals(connection, store.load())
    assertEquals(old, file.readText())

    vault.refuse = null
    assertEquals(connection, store.load())
    assertFalse("pd_secret" in file.readText())
  }

  @Test
  fun `forgetting removes the token and the file`() {
    store.save(connection)
    assertNull(store.forget())

    assertFalse(file.exists())
    assertTrue(vault.tokens.isEmpty())
    assertNull(store.load())
  }

  @Test
  fun `a vault that refuses to delete still loses the file, and the refusal is reported`() {
    store.save(connection)
    vault.refuseDelete = "locked"

    assertEquals("locked", store.forget()?.reason)
    assertFalse(file.exists())
    assertNull(store.load())
    assertEquals("pd_secret", vault.tokens["https://printdesk.test"])
  }

  @Test
  fun `another server is saved even when the last one's token will not delete, and that is reported`() {
    assertNull(store.save(connection))
    vault.refuseDelete = "locked"
    val other = Connection("https://other.test", "pd_other")

    val left = store.save(other)

    assertEquals("https://printdesk.test", left?.server)
    assertEquals("locked", left?.reason)
    assertEquals(other, store.load())
    assertEquals("pd_secret", vault.tokens["https://printdesk.test"])
  }

  @Test
  fun `saving the same server again deletes nothing, and a token that does delete is not reported`() {
    store.save(connection)
    assertNull(store.save(Connection("https://printdesk.test", "pd_new")))
    assertTrue(vault.deletes.isEmpty())

    assertNull(store.save(Connection("https://other.test", "pd_other")))
    assertEquals(listOf("https://printdesk.test"), vault.deletes.toList())
  }

  @Test
  fun `a vault that refuses fails the save, and leaves no token in the file`() {
    vault.refuse = "locked"

    assertEquals("locked", assertFailsWith<KeychainRefusal> { store.save(connection) }.message)
    assertFalse(file.exists())
  }

  /** Answers the security tool's commands in turn and keeps what it was asked. */
  private class FakeCommands(vararg answers: CommandResult) : CommandRunner {
    private val answers = ArrayDeque(answers.toList())
    val asked = mutableListOf<Pair<List<String>, String>>()
    override fun run(command: List<String>, input: String): CommandResult { asked += command to input; return answers.removeFirst() }
  }
  private val find = listOf("/usr/bin/security", "find-generic-password", "-s", "app.printdesk.desktop", "-a", "https://printdesk.test", "-w")
  private val delete = listOf("/usr/bin/security", "delete-generic-password", "-s", "app.printdesk.desktop", "-a", "https://printdesk.test")

  @Test
  fun `the Keychain is given the token on standard input, never as an argument, and it is read back`() {
    val commands = FakeCommands(CommandResult(0), CommandResult(0, "pd_secret\n"))
    MacKeychain(commands).write("https://printdesk.test", "pd_secret")

    val line = "add-generic-password -U -s \"app.printdesk.desktop\" -a \"https://printdesk.test\" -l \"Printdesk API token\" -w \"pd_secret\"\n"
    assertEquals(listOf(listOf("/usr/bin/security", "-i") to line, find to ""), commands.asked.toList())
    assertTrue(commands.asked.none { (command, _) -> command.any { "pd_secret" in it } })
  }

  @Test
  fun `a token the Keychain did not keep is an error, which does not repeat the token`() {
    for (back in listOf(CommandResult(0, "something else\n"), CommandResult(44))) {
      val commands = FakeCommands(CommandResult(0, error = "security: cannot add pd_secret\nadd-generic-password: returned 1\n"), back)
      val refusal = assertFailsWith<KeychainRefusal> { MacKeychain(commands).write("https://printdesk.test", "pd_secret") }
      assertEquals("the macOS Keychain did not keep the API token: security: cannot add …", refusal.message)
    }
    assertFailsWith<KeychainRefusal> { MacKeychain(FakeCommands(CommandResult(1))).write("https://printdesk.test", "pd_secret") }
  }

  @Test
  fun `what the security tool would misread is refused before it is run`() {
    val commands = FakeCommands()
    for (bad in listOf("a\"b", "a\\b", "a\nb", "a\rb")) {
      assertTrue("API token" in assertFailsWith<KeychainRefusal> { MacKeychain(commands).write("https://printdesk.test", bad) }.message!!)
      assertTrue("server's address" in assertFailsWith<KeychainRefusal> { MacKeychain(commands).write(bad, "pd_secret") }.message!!)
    }
    assertTrue(commands.asked.isEmpty())
  }

  @Test
  fun `reading and deleting name the item, and one that is not there is no error`() {
    val commands = FakeCommands(CommandResult(0, "pd_secret\n"), CommandResult(44), CommandResult(36, error = "User interaction is not allowed."), CommandResult(0), CommandResult(44), CommandResult(1))
    val keychain = MacKeychain(commands)

    assertEquals("pd_secret", keychain.read("https://printdesk.test"))
    assertNull(keychain.read("https://printdesk.test"))
    assertEquals("the macOS Keychain did not give the API token: User interaction is not allowed.", assertFailsWith<KeychainRefusal> { keychain.read("https://printdesk.test") }.message)
    keychain.delete("https://printdesk.test")
    keychain.delete("https://printdesk.test")
    assertFailsWith<KeychainRefusal> { keychain.delete("https://printdesk.test") }
    assertEquals(listOf(find, find, find, delete, delete, delete), commands.asked.map { it.first })
  }
}
