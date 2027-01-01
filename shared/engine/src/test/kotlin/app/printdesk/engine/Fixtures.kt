package app.printdesk.engine

import app.printdesk.model.Color
import app.printdesk.model.JobPackage
import app.printdesk.model.PackageFilament
import app.printdesk.model.PresetRef
import app.printdesk.model.Printer
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A zip with these files in it, by path. */
internal fun zip(vararg files: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
  ZipOutputStream(out).use { zip -> files.forEach { (path, text) -> zip.putNextEntry(ZipEntry(path)); zip.write(text.encodeToByteArray()); zip.closeEntry() } }
}.toByteArray()

internal fun ref(name: String) = PresetRef("id-$name", name, 1)

internal val insertPlate = JobPackage(
  jobId = "plate", jobName = "Inserts", file = "a".repeat(64), plateIndex = 2, printer = Printer("p2s", "P2S", "Bambu Lab P2S", "m"),
  machine = ref("machine"), process = ref("process"),
  filaments = listOf(PackageFilament(1, "Insert", Color("c", "Red", "#C8102E", "mat"), "TPU", ref("filament"))),
)

/** A job file with two plates. The second has a tray twice, a lid insert, and a clip that is switched off. */
internal fun jobFile(): ByteArray {
  fun thing(id: Int, name: String) = """<object id="$id"><metadata key="name" value="$name"/></object>"""
  fun placed(id: Int, number: Int = 0) = """<model_instance><metadata key="object_id" value="$id"/><metadata key="instance_id" value="$number"/></model_instance>"""
  fun item(id: Int, printable: Int = 1) = """<item objectid="$id" transform="1 0 0 0 1 0 0 0 1 0 0 0" printable="$printable"/>"""
  return zip(
    "Metadata/model_settings.config" to "<config>${thing(2, "Case")}${thing(4, "Tray &amp; clip")}${thing(6, "Lid insert")}${thing(8, "Clip")}" +
      """<plate><metadata key="plater_id" value="1"/>${placed(2)}</plate>""" +
      """<plate><metadata key="plater_id" value="2"/>${placed(4)}${placed(4, 1)}${placed(6)}${placed(8)}</plate></config>""",
    "3D/3dmodel.model" to "<model><build>${item(2)}${item(4)}${item(4)}${item(6)}${item(8, printable = 0)}</build></model>",
  )
}

/** What a slicer writes of plate 2. */
internal fun sliceInfo(objects: List<String>, seconds: Int = 29605, grams: String = "104.88") =
  """<config><header><header_item key="X-BBL-Client-Type" value="slicer"/></header><plate><metadata key="index" value="2"/><metadata key="prediction" value="$seconds"/><metadata key="weight" value="$grams"/>""" +
    objects.joinToString("") { """<object identify_id="1" name="$it" skipped="false" />""" } +
    """<filament id="1" type="TPU" color="#C8102E" used_m="35.16" used_g="$grams" /></plate></config>"""

internal val allObjects = listOf("Tray &amp; clip", "Tray &amp; clip", "Lid insert")

/** Stands in for a slicer's program: keeps each command, and leaves what a test says the real one would. */
internal class FakeProgram(private val leaves: (command: List<String>, folder: File) -> Int) : ProcessRunner {
  val commands = mutableListOf<List<String>>()
  override fun run(command: List<String>, log: File): Int {
    commands += command
    log.writeText("log")
    return leaves(command, File(command[command.indexOf("--outputdir") + 1]))
  }
}

/** A program that slices plate 2 and writes [info] of it, with G-code unless told otherwise. */
internal fun slicing(info: String, gcode: String? = "G28", result: String? = null) = FakeProgram { command, folder ->
  val files = listOfNotNull(gcode?.let { "Metadata/plate_2.gcode" to it }, "Metadata/slice_info.config" to info)
  File(folder, command[command.indexOf("--export-3mf") + 1]).writeBytes(zip(*files.toTypedArray()))
  result?.let { File(folder, "result.json").writeText(it) }
  0
}

/** A package's files and presets, by name. A preset nobody gave has only its name. */
internal class FakeSource(private val presets: Map<String, JsonObject> = emptyMap(), private val own: Map<String, List<String>> = emptyMap(), private val file: ByteArray = jobFile()) : SliceSource {
  override fun file(hash: String) = file
  override fun flattenedPreset(ref: PresetRef) = presets[ref.name] ?: JsonObject(mapOf("name" to JsonPrimitive(ref.name)))
  override fun ownSettings(ref: PresetRef) = own[ref.name].orEmpty()
}
