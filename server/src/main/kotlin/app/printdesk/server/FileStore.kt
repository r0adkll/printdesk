package app.printdesk.server

import app.printdesk.server.db.PrintdeskDb
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Keeps each distinct file once, named by the SHA-256 of its bytes. Files are never changed or
 * overwritten: the same bytes always land on the same path, and a write is a no-op if it exists.
 */
class FileStore(private val root: File, private val db: PrintdeskDb, private val clock: () -> Long) {

  init {
    root.mkdirs()
  }

  /** Stores [bytes] and returns their hash. Safe to call again with the same content. */
  fun put(bytes: ByteArray): String {
    val hash = hashOf(bytes)
    val target = pathFor(hash)
    if (!target.isFile) {
      target.parentFile.mkdirs()
      val temp = File.createTempFile("incoming", ".part", root)
      try {
        temp.writeBytes(bytes)
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
      } finally {
        temp.delete()
      }
    }
    db.storedFileQueries.insertIfAbsent(hash, bytes.size.toLong(), clock())
    return hash
  }

  fun get(hash: String): ByteArray? {
    if (!HASH.matches(hash)) return null
    return pathFor(hash).takeIf { it.isFile }?.readBytes()
  }

  private fun pathFor(hash: String) = File(root, "${hash.take(2)}/${hash.drop(2)}")

  /** What [bytes] would be stored as. */
  fun hashOf(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private companion object {
    val HASH = Regex("[0-9a-f]{64}")
  }
}
