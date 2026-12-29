package app.printdesk.presets

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

enum class PresetKind(val key: String) {
  MACHINE("machine"),
  PROCESS("process"),
  FILAMENT("filament"),
}

enum class PresetOrigin { USER, SYSTEM }

/** A preset document as a slicer stores it: usually a few overrides plus an `inherits` name. */
data class SourcedPreset(val document: JsonObject, val origin: PresetOrigin)

/** Looks a preset up by kind and name, wherever presets live on this platform. */
fun interface PresetSource {
  fun find(kind: PresetKind, name: String): SourcedPreset?
}

data class ChainLink(val name: String, val origin: PresetOrigin)

data class FlattenedPreset(
  val kind: PresetKind,
  val name: String,
  /** Every key resolved; safe to hand to a slicer's command line. */
  val document: JsonObject,
  /** The presets that contributed, starting with the one asked for. */
  val chain: List<ChainLink>,
)

class PresetNotFoundException(val kind: PresetKind, val name: String, requestedBy: String?) :
  Exception("${kind.key} preset '$name' not found" + (requestedBy?.let { " (needed by '$it')" } ?: ""))

class PresetCycleException(path: List<String>) : Exception("preset inheritance loops: ${path.joinToString(" -> ")}")

/**
 * Resolves a Bambu-flavored preset into the full document the slicer's command line requires.
 *
 * Presets inherit from a parent by name and can `include` template presets; values of `"nil"`
 * inside a list mean "the parent's value at this position". The command line resolves none of
 * this for machine and process presets, so it is done here.
 */
class PresetFlattener(private val source: PresetSource) {

  fun flatten(kind: PresetKind, name: String): FlattenedPreset {
    val chain = mutableListOf<ChainLink>()
    val resolved = resolve(kind, name, requestedBy = null, path = emptyList(), chain = chain)

    val document = LinkedHashMap(resolved)
    document.remove("instantiation")
    document["type"] = JsonPrimitive(kind.key)
    document["name"] = JsonPrimitive(name)
    document["from"] = JsonPrimitive(if (chain.first().origin == PresetOrigin.USER) "User" else "system")

    return FlattenedPreset(kind, name, JsonObject(document), chain)
  }

  private fun resolve(
    kind: PresetKind,
    name: String,
    requestedBy: String?,
    path: List<String>,
    chain: MutableList<ChainLink>,
  ): Map<String, JsonElement> {
    if (name in path) throw PresetCycleException(path + name)
    val preset = source.find(kind, name) ?: throw PresetNotFoundException(kind, name, requestedBy)
    chain += ChainLink(name, preset.origin)
    val here = path + name

    val out = LinkedHashMap<String, JsonElement>()
    preset.document.string("inherits")?.takeIf { it.isNotEmpty() }?.let { parent ->
      out += resolve(kind, parent, name, here, chain)
    }
    for (include in preset.document.strings("include")) {
      out += resolve(kind, include, name, here, chain)
    }
    for ((key, value) in preset.document) {
      if (key == "include") continue
      out[key] = fillNil(value, out[key])
    }
    return out
  }

  /** Replaces `"nil"` entries in a list with the parent's value at the same position. */
  private fun fillNil(value: JsonElement, parent: JsonElement?): JsonElement {
    if (value !is JsonArray || parent !is JsonArray || parent.isEmpty()) return value
    if (value.none { it.isNil() }) return value
    return JsonArray(
      value.mapIndexed { index, item ->
        if (item.isNil()) parent.getOrElse(index) { parent.last() } else item
      },
    )
  }

  private fun JsonElement.isNil(): Boolean = this is JsonPrimitive && isString && content == "nil"

  private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

  private fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
}
