package app.printdesk.model

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What the slicer writes about a preset file itself, which says nothing about how it prints. */
val PRESET_BOOKKEEPING = setOf("version", "from", "setting_id", "base_id", "user_id", "updated_time", "is_custom_defined")

/** What says which preset a file is and what it comes from: not settings either. */
private val IDENTITY = setOf("name", "inherits", "type", "instantiation", "filament_id", "filament_settings_id", "print_settings_id", "printer_settings_id")

/**
 * The settings a preset of the owner's sets itself, over what it inherits: the keys of its own
 * file that are settings. Empty for a preset of the slicer's, which differs from nothing.
 */
fun PresetVersion.ownSettings(): List<String> {
  val mine = (flattened["from"] as? JsonPrimitive)?.contentOrNull.equals("user", ignoreCase = true)
  return if (mine) document.keys.filter { it !in PRESET_BOOKKEEPING && it !in IDENTITY }.sorted() else emptyList()
}
