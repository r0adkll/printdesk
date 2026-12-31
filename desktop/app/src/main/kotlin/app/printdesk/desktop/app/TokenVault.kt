package app.printdesk.desktop.app

import java.io.File

/** Where API tokens are kept, one for each server's address. Each call throws when the vault cannot be used. */
interface TokenVault {
  /** The token for a server, or null when there is none. */
  fun read(server: String): String?
  fun write(server: String, token: String)
  /** Deleting a token that is not there is not an error. */
  fun delete(server: String)
}

/** What a finished command left behind. */
class CommandResult(val exitCode: Int, val output: String = "", val error: String = "")

/** Runs a command, with [input] on its standard input, and waits for it. Tests put their own in its place. */
fun interface CommandRunner {
  fun run(command: List<String>, input: String): CommandResult
}

object SystemCommands : CommandRunner {
  override fun run(command: List<String>, input: String): CommandResult {
    val process = ProcessBuilder(command).start()
    process.outputStream.use { it.write(input.toByteArray()) }
    // What these commands say is short, so reading one stream after the other cannot stall them.
    val output = process.inputStream.bufferedReader().readText()
    val error = process.errorStream.bufferedReader().readText()
    return CommandResult(process.waitFor(), output, error)
  }
}

/**
 * The macOS Keychain, through the system's own `security` tool (D91). It keeps the token out of
 * plain files; it does not keep it from other programs of the same user, who can ask that tool too.
 */
class MacKeychain(private val commands: CommandRunner, private val service: String = SERVICE) : TokenVault {
  override fun read(server: String): String? {
    val result = commands.run(listOf(TOOL, "find-generic-password", "-s", service, "-a", server, "-w"), "")
    if (result.exitCode == NOT_FOUND) return null
    if (result.exitCode != 0) throw KeychainRefusal("the macOS Keychain did not give the API token${reason(result)}")
    return result.output.removeSuffix("\n")
  }

  override fun write(server: String, token: String) {
    // The tool splits the line itself, and these are what it treats specially inside quotes.
    if (server.any { it in UNSAFE }) throw KeychainRefusal("the server's address has a double quote, a backslash or a line break in it, so it cannot be kept in the macOS Keychain")
    if (token.any { it in UNSAFE }) throw KeychainRefusal("the API token has a double quote, a backslash or a line break in it, so it cannot be kept in the macOS Keychain")
    // Sent on standard input, because every program can see the arguments of every other.
    val result = commands.run(listOf(TOOL, "-i"), "add-generic-password -U -s \"$service\" -a \"$server\" -l \"Printdesk API token\" -w \"$token\"\n")
    if (result.exitCode != 0) throw KeychainRefusal("the macOS Keychain did not take the API token${reason(result, token)}")
    // Read back, so that a token counts as kept only once it can be had again.
    if (read(server) != token) throw KeychainRefusal("the macOS Keychain did not keep the API token${reason(result, token)}")
  }

  override fun delete(server: String) {
    val result = commands.run(listOf(TOOL, "delete-generic-password", "-s", service, "-a", server), "")
    if (result.exitCode != 0 && result.exitCode != NOT_FOUND) throw KeychainRefusal("the macOS Keychain did not delete the API token${reason(result)}")
  }

  /** What the tool said first, for the message, since what follows only repeats the exit code; never with the token in it. */
  private fun reason(result: CommandResult, token: String? = null): String {
    val said = result.error.lines().firstOrNull { it.isNotBlank() }?.trim() ?: return ""
    return ": " + if (token == null) said else said.replace(token, "…")
  }

  companion object {
    const val SERVICE = "app.printdesk.desktop"
    private const val TOOL = "/usr/bin/security"
    /** The tool's exit code when there is no such item. */
    private const val NOT_FOUND = 44
    private const val UNSAFE = "\"\\\n\r"

    fun isAvailable() = System.getProperty("os.name").startsWith("Mac") && File(TOOL).canExecute()
  }
}

/** The Keychain could not be used. The message says why, and reads on from "could not be saved:". */
class KeychainRefusal(message: String) : Exception(message)
