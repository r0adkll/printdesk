package app.printdesk.presets

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Finds presets in folders laid out the way Bambu Studio lays them out: `<root>/<kind>/<name>.json`,
 * with a user's own base presets under `<root>/<kind>/base/`. User folders are searched before the
 * system one, so a user preset shadows a system preset of the same name. Read-only.
 */
class DirectoryPresetSource(
  private val userRoots: List<File>,
  private val systemRoot: File,
) : PresetSource {

  override fun find(kind: PresetKind, name: String): SourcedPreset? {
    val fileName = "$name.json"
    for (root in userRoots) {
      for (candidate in listOf(File(root, "${kind.key}/$fileName"), File(root, "${kind.key}/base/$fileName"))) {
        if (candidate.isFile) return candidate.read(PresetOrigin.USER)
      }
    }
    return File(systemRoot, "${kind.key}/$fileName").takeIf { it.isFile }?.read(PresetOrigin.SYSTEM)
  }

  private fun File.read(origin: PresetOrigin) =
    SourcedPreset(Json.parseToJsonElement(readText()).jsonObject, origin)
}
