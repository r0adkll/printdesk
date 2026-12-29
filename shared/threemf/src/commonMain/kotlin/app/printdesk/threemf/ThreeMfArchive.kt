package app.printdesk.threemf

/**
 * The files inside a 3mf, in archive order. Reading and writing the zip container is a platform
 * concern; everything that understands the contents works on this.
 */
class ThreeMfArchive(val entries: Map<String, ByteArray>) {

  operator fun get(path: String): ByteArray? = entries[path]

  fun text(path: String): String? = entries[path]?.decodeToString()

  /** A copy with [path] replaced or added, keeping the position of an existing entry. */
  fun with(path: String, content: ByteArray): ThreeMfArchive {
    val copy = LinkedHashMap(entries)
    copy[path] = content
    return ThreeMfArchive(copy)
  }

  fun without(predicate: (String) -> Boolean): ThreeMfArchive =
    ThreeMfArchive(entries.filterTo(LinkedHashMap()) { !predicate(it.key) })

  companion object {
    const val PROJECT_SETTINGS = "Metadata/project_settings.config"
    const val MODEL_SETTINGS = "Metadata/model_settings.config"
    const val SLICE_INFO = "Metadata/slice_info.config"
  }
}
