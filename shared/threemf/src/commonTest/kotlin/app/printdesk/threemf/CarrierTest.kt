package app.printdesk.threemf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class CarrierTest {

  private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
  private fun JsonObject.list(key: String) = (this[key] as JsonArray).map { (it as JsonPrimitive).content }
  private fun JsonObject.string(key: String) = (this[key] as JsonPrimitive).content

  private val machine = json("""{"type":"machine","name":"P2S 0.4","from":"User","inherits":"base","version":"2.5.0.5","nozzle_diameter":["0.4"],"printer_model":"P2S"}""")
  private val process = json("""{"type":"process","name":"Case","from":"User","version":"2.4.0.0","layer_height":"0.2","printer_model":"ignored?"}""")
  private val pla = json(
    """{"type":"filament","name":"PLA tuned","from":"User","inherits":"PLA","filament_id":"GFA00","setting_id":"X",
       "filament_extruder_variant":["Standard","High Flow"],"nozzle_temperature":["220","230"],"filament_type":["PLA"],"filament_note":"n"}""",
  )
  private val tpu = json(
    """{"type":"filament","name":"TPU tuned","from":"User","filament_id":"GFU99",
       "filament_extruder_variant":["Standard"],"nozzle_temperature":["245"],"filament_type":["TPU"]}""",
  )

  @Test
  fun `machine and process settings are merged and preset identity is replaced by the document's own`() {
    val carrier = Carrier.generate(machine, process, listOf(pla), listOf("#000000"))

    assertEquals(listOf("0.4"), carrier.list("nozzle_diameter"))
    assertEquals("0.2", carrier.string("layer_height"))
    assertEquals("P2S 0.4", carrier.string("printer_settings_id"))
    assertEquals("Case", carrier.string("print_settings_id"))
    assertEquals("project", carrier.string("from"))
    assertEquals("project_settings", carrier.string("name"))
    assertEquals("2.5.0.5", carrier.string("version"))
    for (key in listOf("type", "inherits", "setting_id", "filament_id")) assertFalse(key in carrier, key)
  }

  @Test
  fun `each filament's settings are laid end to end and indexed by the filament they belong to`() {
    val carrier = Carrier.generate(machine, process, listOf(pla, tpu, pla), listOf("#000000", "#FF00FF", "#FFFFFF"))

    assertEquals(listOf("220", "230", "245", "220", "230"), carrier.list("nozzle_temperature"))
    assertEquals(listOf("1", "1", "2", "3", "3"), carrier.list("filament_self_index"))
    assertEquals(listOf("PLA", "TPU", "PLA"), carrier.list("filament_type"))
    assertEquals(listOf("PLA tuned", "TPU tuned", "PLA tuned"), carrier.list("filament_settings_id"))
    assertEquals(listOf("GFA00", "GFU99", "GFA00"), carrier.list("filament_ids"))
    assertEquals(listOf("#000000", "#FF00FF", "#FFFFFF"), carrier.list("filament_colour"))
    assertEquals("n", carrier.string("filament_note"))
  }

  @Test
  fun `a filament preset with no variant list counts as one variant`() {
    val plain = json("""{"name":"Plain","nozzle_temperature":["200"]}""")

    assertEquals(listOf("1", "2"), Carrier.generate(machine, process, listOf(plain, tpu), listOf("#000000", "#111111")).list("filament_self_index"))
  }

  @Test
  fun `filaments and colours must line up`() {
    assertFailsWith<IllegalArgumentException> { Carrier.generate(machine, process, emptyList(), emptyList()) }
    assertFailsWith<IllegalArgumentException> { Carrier.generate(machine, process, listOf(pla), listOf("#000000", "#FFFFFF")) }
  }

  private val modelSettings = """
    <config>
      <object id="1"><metadata key="name" value="Case"/><metadata key="extruder" value="4"/>
        <part id="10" subtype="normal_part"><metadata key="name" value="Body"/><metadata key="extruder" value="6"/></part>
        <part id="11" subtype="normal_part"><metadata key="name" value="Logo"/></part>
      </object>
      <plate><metadata key="plater_id" value="1"/><metadata key="filament_maps" value="1 2 1 1 1 1"/><metadata key="filament_volume_maps" value="0 0 0 0 0 0"/><metadata key="bed_type" value="Cool Plate"/></plate>
      <plate><metadata key="plater_id" value="2"/><metadata key="filament_maps" value="1"/></plate>
    </config>
  """.trimIndent()
  private val archive = ThreeMfArchive(linkedMapOf(ThreeMfArchive.MODEL_SETTINGS to modelSettings.encodeToByteArray()))
  private fun ThreeMfArchive.metadata(key: String) =
    Regex("""key="$key" value="([^"]*)"""").findAll(text(ThreeMfArchive.MODEL_SETTINGS)!!).map { it.groupValues[1] }.toList()

  @Test
  fun `every object and part can be pointed at one filament, without adding assignments that were not there`() {
    val reset = JobFile.withEverySlot(archive, 1)

    assertEquals(listOf("1", "1"), reset.metadata("extruder"))
    assertEquals(listOf("Case", "Body", "Logo"), reset.metadata("name"))
  }

  @Test
  fun `plate filament lists are cut or padded to the job's filament count and other plate settings are untouched`() {
    val two = JobFile.withPlateFilamentCount(archive, 2)
    val three = JobFile.withPlateFilamentCount(archive, 3)

    assertEquals(listOf("1 2", "1 1"), two.metadata("filament_maps"))
    assertEquals(listOf("0 0"), two.metadata("filament_volume_maps"))
    assertEquals(listOf("1 2 1", "1 1 1"), three.metadata("filament_maps"))
    assertEquals(listOf("Cool Plate"), two.metadata("bed_type"))
  }
}
