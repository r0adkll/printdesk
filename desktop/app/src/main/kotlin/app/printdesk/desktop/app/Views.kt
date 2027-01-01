package app.printdesk.desktop.app

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Keeps how each project was last looked at between launches, in a file under the work folder. What
 * is kept belongs to one server; another server's is not shown.
 */
class ViewStore(workRoot: File) {
  private val file = File(workRoot, "views.json")
  /** Where they were kept with the queue, which is no more (D107). Only the views are taken out of it. */
  private val before = File(workRoot, "queue.json")

  @Serializable
  private data class Kept(val server: String, val choices: Map<String, KeptView> = emptyMap())

  @Serializable
  private data class KeptView(val colorway: String? = null, val picks: Map<String, String> = emptyMap(), val picture: Boolean = false)

  private val json = Json { ignoreUnknownKeys = true }

  /** What was kept for [server]. Nothing when there is none, or it cannot be read. */
  fun load(server: String): Map<String, ViewChoices> {
    val kept = try {
      json.decodeFromString(Kept.serializer(), (if (file.isFile) file else before).takeIf { it.isFile }?.readText() ?: return emptyMap())
    } catch (_: Exception) {
      return emptyMap()
    }
    if (kept.server != server) return emptyMap()
    return kept.choices.mapValues { (_, it) -> ViewChoices(it.colorway, it.picks, it.picture) }
  }

  /** Failing to keep it loses only the convenience, so it is never an error. */
  fun save(server: String, views: Map<String, ViewChoices>) {
    val kept = Kept(server, views.mapValues { (_, it) -> KeptView(it.colorway, it.picks, it.picture) })
    try {
      file.parentFile?.mkdirs()
      file.writeText(json.encodeToString(Kept.serializer(), kept))
      before.delete()
    } catch (_: java.io.IOException) {
      // Next change tries again.
    }
  }
}
