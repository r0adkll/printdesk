package app.printdesk.presets

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class PresetFlattenerTest {

  private val presets = mutableMapOf<Pair<PresetKind, String>, SourcedPreset>()
  private val flattener = PresetFlattener { kind, name -> presets[kind to name] }

  private fun preset(kind: PresetKind, name: String, origin: PresetOrigin, json: String) {
    presets[kind to name] = SourcedPreset(Json.parseToJsonElement(json).jsonObject, origin)
  }

  private fun FlattenedPreset.text(key: String) = (document[key] as JsonPrimitive).content
  private fun FlattenedPreset.list(key: String) = (document[key] as JsonArray).map { (it as JsonPrimitive).content }

  @Test
  fun `child values win over the parent and inherited keys are kept`() {
    preset(PresetKind.PROCESS, "base", PresetOrigin.SYSTEM, """{"layer_height":"0.2","brim_type":"auto_brim"}""")
    preset(PresetKind.PROCESS, "mine", PresetOrigin.USER, """{"inherits":"base","brim_type":"no_brim"}""")

    val flat = flattener.flatten(PresetKind.PROCESS, "mine")

    assertEquals("0.2", flat.text("layer_height"))
    assertEquals("no_brim", flat.text("brim_type"))
    assertEquals(listOf(ChainLink("mine", PresetOrigin.USER), ChainLink("base", PresetOrigin.SYSTEM)), flat.chain)
  }

  @Test
  fun `the result is stamped with type, name and origin as the command line requires`() {
    preset(PresetKind.MACHINE, "base", PresetOrigin.SYSTEM, """{"name":"base","instantiation":"true"}""")
    preset(PresetKind.MACHINE, "mine", PresetOrigin.USER, """{"inherits":"base"}""")

    val user = flattener.flatten(PresetKind.MACHINE, "mine")
    val system = flattener.flatten(PresetKind.MACHINE, "base")

    assertEquals("machine", user.text("type"))
    assertEquals("mine", user.text("name"))
    assertEquals("User", user.text("from"))
    assertEquals("system", system.text("from"))
    assertFalse("instantiation" in user.document)
  }

  @Test
  fun `nil entries take the parent's value at the same position`() {
    preset(PresetKind.FILAMENT, "base", PresetOrigin.SYSTEM, """{"filament_flow_ratio":["0.98","0.97","0.96"]}""")
    preset(PresetKind.FILAMENT, "tuned", PresetOrigin.USER, """{"inherits":"base","filament_flow_ratio":["1.0198","nil","nil"]}""")

    val flat = flattener.flatten(PresetKind.FILAMENT, "tuned")

    assertEquals(listOf("1.0198", "0.97", "0.96"), flat.list("filament_flow_ratio"))
  }

  @Test
  fun `nil beyond the parent's length falls back to the parent's last value`() {
    preset(PresetKind.PROCESS, "base", PresetOrigin.SYSTEM, """{"outer_wall_speed":["200"]}""")
    preset(PresetKind.PROCESS, "mine", PresetOrigin.USER, """{"inherits":"base","outer_wall_speed":["50","nil","nil"]}""")

    assertEquals(listOf("50", "200", "200"), flattener.flatten(PresetKind.PROCESS, "mine").list("outer_wall_speed"))
  }

  @Test
  fun `included templates are merged and the include key is dropped`() {
    preset(PresetKind.MACHINE, "common", PresetOrigin.SYSTEM, """{"gcode_flavor":"marlin"}""")
    preset(PresetKind.MACHINE, "start gcode", PresetOrigin.SYSTEM, """{"machine_start_gcode":"G28"}""")
    preset(
      PresetKind.MACHINE, "P1S", PresetOrigin.SYSTEM,
      """{"inherits":"common","include":["start gcode"],"nozzle_diameter":["0.4"]}""",
    )

    val flat = flattener.flatten(PresetKind.MACHINE, "P1S")

    assertEquals("marlin", flat.text("gcode_flavor"))
    assertEquals("G28", flat.text("machine_start_gcode"))
    assertFalse("include" in flat.document)
  }

  @Test
  fun `a missing parent is reported with the preset that needed it`() {
    preset(PresetKind.FILAMENT, "tuned", PresetOrigin.USER, """{"inherits":"gone"}""")

    val error = assertFailsWith<PresetNotFoundException> { flattener.flatten(PresetKind.FILAMENT, "tuned") }

    assertEquals("gone", error.name)
    assertEquals("filament preset 'gone' not found (needed by 'tuned')", error.message)
  }

  @Test
  fun `an inheritance loop is an error, not a hang`() {
    preset(PresetKind.PROCESS, "a", PresetOrigin.USER, """{"inherits":"b"}""")
    preset(PresetKind.PROCESS, "b", PresetOrigin.USER, """{"inherits":"a"}""")

    assertFailsWith<PresetCycleException> { flattener.flatten(PresetKind.PROCESS, "a") }
  }
}
