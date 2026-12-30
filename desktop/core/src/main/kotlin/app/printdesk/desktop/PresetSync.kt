package app.printdesk.desktop

import app.printdesk.model.SavePreset
import app.printdesk.model.SavedPreset
import app.printdesk.presets.DirectoryPresetSource
import app.printdesk.presets.PresetFlattener
import app.printdesk.presets.PresetKind
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** A preset to copy, named the way the slicer names it. */
data class PresetName(val kind: PresetKind, val name: String)

/** Where presets are sent. The real one talks to a Printdesk server; tests use a fake. */
fun interface PresetUploader {
  fun upload(preset: SavePreset): SavedPreset
}

sealed interface SyncResult {
  val preset: PresetName

  data class Sent(override val preset: PresetName, val version: Int, val newVersion: Boolean) : SyncResult
  data class Failed(override val preset: PresetName, val reason: String) : SyncResult
}

/**
 * Copies presets from a slicer's folders to a Printdesk server (D29). It only ever reads the
 * slicer's folders. Each preset is sent twice over: as the slicer stores it, and flattened against
 * the slicer's own system presets, which is the form a command-line slice needs.
 */
class PresetSync(private val userRoot: File, private val systemRoot: File, private val systemBase: String) {
  private val source = DirectoryPresetSource(listOf(userRoot), systemRoot)
  private val flattener = PresetFlattener(source)

  /** The user's own presets, by kind then name. */
  fun userPresets(): List<PresetName> = PresetKind.entries.flatMap { kind -> source.userNames(kind).map { PresetName(kind, it) } }

  /** The slicer's folders, for looking presets up without sending them. */
  val presets: DirectoryPresetSource get() = source

  /** [preset] with everything it inherits filled in. Throws with the reason when a parent is missing. */
  fun flatten(preset: PresetName) = flattener.flatten(preset.kind, preset.name)

  /** What would be sent for [preset]. Throws with the reason when the preset or one of its parents is missing. */
  fun prepare(preset: PresetName): SavePreset {
    val flattened = flattener.flatten(preset.kind, preset.name)
    val own = source.find(preset.kind, preset.name)!!.document
    return SavePreset(
      kind = app.printdesk.model.PresetKind.valueOf(preset.kind.name),
      name = preset.name,
      flavor = FLAVOR,
      systemBase = systemBase,
      document = own,
      flattened = flattened.document,
    )
  }

  /** Sends each preset. One that fails does not stop the rest. */
  fun push(presets: List<PresetName>, uploader: PresetUploader): List<SyncResult> = presets.map { preset ->
    try {
      val saved = uploader.upload(prepare(preset))
      SyncResult.Sent(preset, saved.preset.latestVersion, saved.newVersion)
    } catch (e: Exception) {
      SyncResult.Failed(preset, e.message ?: e::class.simpleName ?: "unknown error")
    }
  }

  companion object {
    const val FLAVOR = "bambu"

    /**
     * The version of the system presets in [systemRoot], read from the `<vendor>.json` beside it,
     * which is how Bambu Studio ships them. Null when it cannot be read.
     */
    fun systemBaseOf(systemRoot: File): String? {
      val manifest = File(systemRoot.parentFile ?: return null, "${systemRoot.name}.json").takeIf { it.isFile } ?: return null
      return try {
        (Json.parseToJsonElement(manifest.readText()).jsonObject["version"] as? JsonPrimitive)?.contentOrNull?.let { "${systemRoot.name} $it" }
      } catch (e: Exception) {
        null
      }
    }
  }
}
