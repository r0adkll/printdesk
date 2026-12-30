package app.printdesk.presets

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Reads presets from a slicer's folders: `<root>/<kind>/<name>.json`. A user root is searched
 * before the system one, so a user preset shadows a system preset of the same name. The system
 * folders keep some presets in sub-folders (by brand, or by printer), so they are searched all
 * the way down. Read-only. What has been read is kept, so asking again is cheap.
 */
class DirectoryPresetSource(
  private val userRoots: List<File>,
  private val systemRoot: File,
) : PresetSource {
  private val documents = HashMap<File, JsonObject?>()
  private val systemFiles = HashMap<PresetKind, Map<String, File>>()

  override fun find(kind: PresetKind, name: String): SourcedPreset? {
    userFile(kind, name)?.let { file -> read(file)?.let { return SourcedPreset(it, PresetOrigin.USER) } }
    return systemIndex(kind)[name]?.let(::read)?.let { SourcedPreset(it, PresetOrigin.SYSTEM) }
  }

  /** Names of the user's own presets of a kind. Their `base` folder holds parents, not things to print with. */
  fun userNames(kind: PresetKind): List<String> = userRoots
    .flatMap { root -> File(root, kind.key).listFiles { file -> file.isFile && file.extension == "json" }.orEmpty().toList() }
    .map { it.nameWithoutExtension }.distinct().sortedBy { it.lowercase() }

  /** Names of every system preset of a kind, parents and templates included. */
  fun systemNames(kind: PresetKind): List<String> = systemIndex(kind).keys.sortedBy { it.lowercase() }

  private fun userFile(kind: PresetKind, name: String): File? {
    for (root in userRoots) {
      for (candidate in listOf(File(root, "${kind.key}/$name.json"), File(root, "${kind.key}/base/$name.json"))) {
        if (candidate.isFile) return candidate
      }
    }
    return null
  }

  @Synchronized
  private fun systemIndex(kind: PresetKind): Map<String, File> = systemFiles.getOrPut(kind) {
    File(systemRoot, kind.key).walkTopDown().filter { it.isFile && it.extension == "json" }
      // A name at the top of the folder wins over the same name deeper down.
      .sortedBy { it.relativeTo(systemRoot).path.count { c -> c == File.separatorChar } }
      .groupBy { it.nameWithoutExtension }.mapValues { it.value.first() }
  }

  @Synchronized
  private fun read(file: File): JsonObject? = documents.getOrPut(file) {
    try {
      Json.parseToJsonElement(file.readText()).jsonObject
    } catch (e: Exception) {
      null
    }
  }
}
