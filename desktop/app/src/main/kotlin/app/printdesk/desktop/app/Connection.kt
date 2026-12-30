package app.printdesk.desktop.app

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Where the server is and the API token for it. */
@Serializable
data class Connection(val server: String, val token: String)

/**
 * Remembers the connection between launches, in a file only the owner can read. The token is as
 * good as a password for the server, so the file is made owner-only before anything is written.
 */
class ConnectionStore(private val file: File) {
  fun load(): Connection? = try {
    file.takeIf { it.isFile }?.let { Json.decodeFromString(Connection.serializer(), it.readText()) }
  } catch (e: Exception) {
    null
  }

  fun save(connection: Connection) {
    file.parentFile.mkdirs()
    if (!file.exists()) {
      try {
        Files.createFile(file.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
      } catch (e: UnsupportedOperationException) {
        file.createNewFile()
      }
    }
    file.writeText(Json.encodeToString(Connection.serializer(), connection))
  }

  fun forget() {
    file.delete()
  }
}
