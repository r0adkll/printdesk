package app.printdesk.desktop.app

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Where the server is and the API token for it. */
data class Connection(val server: String, val token: String)

/** The vault would not delete [server]'s token, so it is still in there. [reason] is what the vault said, if anything. */
class TokenLeft(val server: String, val reason: String?)

/**
 * Remembers the connection between launches (D62, D91). The server's address is in [file] and the
 * token in [vault], under that address. Without a vault, as on a computer with no Keychain, the
 * token is in the file too. The token is as good as a password for the server, so the file is made
 * readable only by its owner before anything is written.
 *
 * Everything but [server] may start a process, so it is not for the window's thread.
 */
class ConnectionStore(private val file: File, private val vault: TokenVault?) {
  /** What the file holds. The token is there only without a vault, or from before there was one. */
  @Serializable
  private data class Kept(val server: String, val token: String? = null)

  /** The server last connected to, whether or not its token can be had. */
  fun server(): String? = kept()?.server

  fun load(): Connection? {
    val kept = kept() ?: return null
    val token = when {
      vault == null -> kept.token
      kept.token != null -> kept.token.also { moveToVault(vault, kept.server, it) }
      else -> try {
        vault.read(kept.server)
      } catch (e: Exception) {
        null
      }
    }
    return token?.let { Connection(kept.server, it) }
  }

  /**
   * Throws when the token cannot be put in the vault; it is never written to the file instead.
   * Returns null unless the server has changed and the vault refused to delete the last one's token,
   * which is then left behind. The connection is saved either way.
   */
  fun save(connection: Connection): TokenLeft? {
    val vault = vault ?: run {
      write(Kept(connection.server, connection.token))
      return null
    }
    val before = server()
    vault.write(connection.server, connection.token)
    write(Kept(connection.server))
    // Nothing points at the last server's token any more, so it would never be deleted.
    if (before == null || before == connection.server) return null
    return runCatching { vault.delete(before) }.exceptionOrNull()?.let { TokenLeft(before, it.message) }
  }

  /**
   * The file goes even if the vault refuses, so that disconnecting always disconnects. Returns null
   * unless the vault refused, leaving the token behind.
   */
  fun forget(): TokenLeft? {
    val left = server()?.let { server -> runCatching { vault?.delete(server) }.exceptionOrNull()?.let { TokenLeft(server, it.message) } }
    file.delete()
    return left
  }

  /** Moves a token out of the file. The file is left as it is, to try again next launch, unless the vault is seen to have the token. */
  private fun moveToVault(vault: TokenVault, server: String, token: String) {
    runCatching {
      vault.write(server, token)
      if (vault.read(server) == token) write(Kept(server))
    }
  }

  private fun kept(): Kept? = try {
    file.takeIf { it.isFile }?.let { Json.decodeFromString(Kept.serializer(), it.readText()) }
  } catch (e: Exception) {
    null
  }

  private fun write(kept: Kept) {
    file.parentFile.mkdirs()
    if (!file.exists()) {
      try {
        Files.createFile(file.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
      } catch (e: UnsupportedOperationException) {
        file.createNewFile()
      }
    }
    file.writeText(Json.encodeToString(Kept.serializer(), kept))
  }
}
