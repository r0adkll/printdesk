package app.printdesk.presets

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.CRC32
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class OrcaPresetsTest {
  private val root: File = Files.createTempDirectory("printdesk-orca").toFile()
  private val system = File(root, "system").apply { mkdirs() }
  private val user = File(root, "user")
  @AfterTest fun cleanUp() { root.deleteRecursively() }

  /** Writes a made-up vendor's cache the way OrcaSlicer does. A setting is its name, its type, and its bytes. */
  private class CacheWriter {
    private class Setting(val name: String, val type: Int, val value: CacheWriter.() -> Unit)
    private val out = ByteArrayOutputStream()
    private fun numbers(bytes: Int, put: ByteBuffer.() -> Unit) = out.write(ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN).apply(put).array())
    fun byte(value: Int) = out.write(value)
    fun short(value: Int) = numbers(2) { putShort(value.toShort()) }
    fun int(value: Int) = numbers(4) { putInt(value) }
    fun long(value: Long) = numbers(8) { putLong(value) }
    fun double(value: Double) = numbers(8) { putDouble(value) }
    fun text(value: String) = value.encodeToByteArray().let { long(it.size.toLong()); out.write(it) }
    fun texts(vararg values: String) { long(values.size.toLong()); values.forEach(::text) }

    private val dictionary = listOf(
      Setting("layer_height", 1) { double(0.2) },
      Setting("tiny", 1) { double(0.00001234567) },
      Setting("wall_loops", 2) { int(3) },
      Setting("start_gcode", 3) { text("G28 ; home\nG1") },
      Setting("infill", 4) { double(15.0) },
      Setting("line_width", 5) { double(105.0); byte(1) },
      Setting("spiral", 8) { byte(1) },
      Setting("seam", 9) { int(1); short(1) },
      Setting("temps", 0x4001) { long(2); double(220.0); double(Double.NaN) },
      Setting("counts", 0x4002) { long(2); int(7); int(Int.MAX_VALUE) },
      Setting("colors", 0x4003) { texts("a;b", "") },
      Setting("parts", 0x4004) { long(1); double(70.5) },
      Setting("widths", 0x4005) { long(2); double(0.42); byte(0); double(50.0); byte(1) },
      Setting("bed", 0x4006) { long(2); double(0.0); double(0.0); double(256.0); double(0.5) },
      Setting("flags", 0x4008) { long(3); byte(0); byte(1); byte(255) },
      Setting("sides", 0x4009) { int(2); short(2); short(0); int(5) },
      Setting("areas", 0x400A) { long(1); long(2); double(1.0); double(2.0); double(3.0); double(4.0) },
      Setting("groups", 0x400B) { long(1); long(2); int(1); int(2) },
    )

    private fun preset(name: String, inherits: String, instantiation: String, filamentId: String, settings: List<String>) {
      text(name); text("sub/$name.json")
      int(settings.size)
      for (setting in settings) dictionary.indexOfFirst { it.name == setting }.let { short(it); dictionary[it].value(this) }
      text(inherits); texts(); text("A description"); text(instantiation); text("S1"); text(filamentId); texts("Old name")
    }

    fun cache(format: Int = 2, extra: Boolean = false): ByteArray {
      int(format); text("ACME"); text("2.0.0.1")
      texts(*dictionary.map { it.name }.toTypedArray())
      long(dictionary.size.toLong()); dictionary.forEach { short(it.type) }
      texts("", "nearest", "left")
      // The vendor itself, with one model of one variant.
      long(1); text("ACME")
      repeat(5) { text("v") }
      long(1); repeat(3) { text("m") }; byte(0); text("f"); texts("0.4"); texts("PLA"); texts(); repeat(9) { text("") }
      texts("PLA"); texts()
      int(1); preset("fdm_process", "", "false", "", dictionary.map { it.name })
      int(1); preset("PLA @Box", "PLA @shared", "true", "GFL99", listOf("temps"))
      int(1); preset("Box 0.4 nozzle", "", "true", "", emptyList())
      long(0)
      if (extra) byte(0)
      val body = out.toByteArray()
      return ByteBuffer.allocate(20 + body.size).order(ByteOrder.LITTLE_ENDIAN).putInt(0x4F52435A).putInt(format).putLong(body.size.toLong())
        .putInt(CRC32().apply { update(body) }.value.toInt()).put(body).array()
    }
  }

  private fun file(path: String, text: String) = File(root, path).apply { parentFile.mkdirs(); writeText(text) }

  @Test
  fun `a cached preset is the JSON it was made from`() {
    File(system, "ACME.opc").writeBytes(CacheWriter().cache())
    val preset = OrcaPresets(user, system).find(PresetKind.PROCESS, "fdm_process")!!

    assertEquals(PresetOrigin.SYSTEM, preset.origin)
    assertEquals(
      Json.parseToJsonElement(
        """{"type":"process","name":"fdm_process","from":"system","instantiation":"false","setting_id":"S1",
          "layer_height":"0.2","tiny":"1.23457e-05","wall_loops":"3","start_gcode":"G28 ; home\nG1","infill":"15%","line_width":"105%","spiral":"1","seam":"nearest",
          "temps":["220","nil"],"counts":["7","nil"],"colors":["a;b",""],"parts":["70.5%"],"widths":["0.42","50%"],"bed":["0x0","256x0.5"],"flags":["0","1","nil"],
          "sides":["left","5"],"areas":["1x2,3x4"],"groups":["1,2"]}""",
      ),
      preset.document,
    )
  }

  @Test
  fun `presets inherit across vendors, a cache or a folder each, and the person's own come first`() {
    File(system, "ACME.opc").writeBytes(CacheWriter().cache())
    file("system/OrcaFilamentLibrary.json", """{"version":"1.0.0.2"}""")
    file("system/OrcaFilamentLibrary/filament/PLA @shared.json", """{"name":"PLA @shared","temps":["210","205"],"filament_type":["PLA"]}""")
    file("user/filament/PLA tuned.json", """{"name":"PLA tuned","inherits":"PLA @Box","temps":["215","215"]}""")
    val presets = OrcaPresets(user, system)

    assertEquals("ACME 2.0.0.1, OrcaFilamentLibrary 1.0.0.2", presets.systemBase)
    assertEquals(listOf("PLA tuned"), presets.userNames(PresetKind.FILAMENT))
    assertEquals(listOf("PLA @Box", "PLA @shared"), presets.systemNames(PresetKind.FILAMENT))
    val built = PresetFlattener(presets).flatten(PresetKind.FILAMENT, "PLA @Box").document
    assertEquals(listOf("220", "205"), built.getValue("temps").jsonArray.map { it.jsonPrimitive.content })
    assertEquals(JsonPrimitive("GFL99"), built["filament_id"])
    val tuned = PresetFlattener(presets).flatten(PresetKind.FILAMENT, "PLA tuned")
    assertEquals(listOf("PLA tuned", "PLA @Box", "PLA @shared"), tuned.chain.map { it.name })
    assertEquals(Json.parseToJsonElement("""{"t":["PLA"]}""").jsonObject["t"], tuned.document["filament_type"])
  }

  @Test
  fun `a cache in a form not known, damaged, cut short or with more in it is refused and says so`() {
    fun refusal(bytes: ByteArray): String {
      File(system, "ACME.opc").writeBytes(bytes)
      return assertFailsWith<OrcaCacheUnreadable> { OrcaPresets(user, system).systemNames(PresetKind.MACHINE) }.message!!
    }
    val good = CacheWriter().cache()

    assertEquals(
      "ACME.opc, in which OrcaSlicer keeps its built-in presets, could not be read: it is of form 3, and only 2 is known. Printdesk may need an update for this version of OrcaSlicer.",
      refusal(CacheWriter().cache(format = 3)),
    )
    for ((bytes, why) in listOf(
      "not it".encodeToByteArray() to "it is not a preset cache",
      good.copyOf(good.size - 1) to "it is not whole",
      good.copyOf().also { it[60] = (it[60] + 1).toByte() } to "it is damaged",
      CacheWriter().cache(extra = true) to "there is more in it than expected",
    )) assertEquals("could not be read: $why.", refusal(bytes).substringAfter("presets, ").substringBefore(" Printdesk"))
  }

  @Test
  fun `with no vendors there is nothing, and it is no failure`() {
    val presets = OrcaPresets(user, File(root, "nowhere"))

    assertNull(presets.find(PresetKind.MACHINE, "Box"))
    assertEquals("unknown", presets.systemBase)
  }
}
