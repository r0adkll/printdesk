package app.printdesk.engine

import app.printdesk.model.AdjustmentOutcome
import app.printdesk.model.PackageAdjustment
import app.printdesk.model.SlicerId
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class OrcaSlicerCliTest {
  private val root: File = Files.createTempDirectory("printdesk-orca").toFile()
  private val work = File(root, "work")
  private val profiles = File(root, "profiles").apply { mkdirs() }
  @AfterTest fun cleanUp() { root.deleteRecursively() }

  private val job = insertPlate.copy(engine = SlicerId.ORCA)
  private fun engine(program: ProcessRunner) = OrcaSlicerCli(SlicerInstall(File("/fake/OrcaSlicer"), profiles, null), program)
  private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
  private fun read(file: File) = json(file.readText())

  /** Presets as OrcaSlicer's own: the owner's printer and process, each made from a built-in one, and a built-in filament. */
  private val presets = mapOf(
    "machine" to json("""{"type":"machine","name":"My Box","from":"User","inherits":"Box 0.4 nozzle","extruder_clearance_radius":"68"}"""),
    "process" to json("""{"type":"process","name":"My TPU","from":"User","inherits":"0.20mm @Box","compatible_printers":["Box 0.4 nozzle"],"layer_height":"0.2"}"""),
    "filament" to json("""{"type":"filament","name":"TPU @Box","from":"system","inherits":"TPU @base","filament_id":"GFU99"}"""),
  )

  /** A vendor's built-in presets as OrcaSlicer ships them, with nothing but their names. */
  private fun vendor(name: String, process: List<String> = emptyList(), machine: List<String> = emptyList()) {
    val out = ByteArrayOutputStream()
    fun numbers(bytes: Int, put: ByteBuffer.() -> Unit) = out.write(ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN).apply(put).array())
    fun int(value: Int) = numbers(4) { putInt(value) }
    fun long(value: Int) = numbers(8) { putLong(value.toLong()) }
    fun text(value: String) { long(value.length); out.write(value.encodeToByteArray()) }
    fun presets(names: List<String>) { int(names.size); for (each in names) { text(each); text(""); int(0); text(""); long(0); repeat(4) { text("") }; long(0) } }
    int(2); text(name); text("1.0"); repeat(3) { long(0) }; long(0)
    presets(process); presets(emptyList()); presets(machine); long(0)
    val body = out.toByteArray()
    File(profiles, "$name.opc").writeBytes(
      ByteBuffer.allocate(20 + body.size).order(ByteOrder.LITTLE_ENDIAN).putInt(0x4F52435A).putInt(2).putLong(body.size.toLong())
        .putInt(CRC32().apply { update(body) }.value.toInt()).put(body).array(),
    )
  }

  /** What was in the folder while the program ran, by path. Its data is gone by the time a slice is done. */
  private fun watching(seen: MutableMap<String, String>, inner: FakeProgram) = ProcessRunner { command, log ->
    work.walkTopDown().filter { it.isFile }.forEach { seen[it.relativeTo(work).path] = it.readText() }
    inner.run(command, log)
  }

  @Test
  fun `it is run with a data folder of its own, and may open what a newer Bambu Studio saved`() {
    val orca = slicing(sliceInfo(allObjects))
    engine(orca).slice(job, FakeSource(presets), work)

    val command = orca.commands.single()
    assertEquals(listOf("/fake/OrcaSlicer", "--datadir", "$work/orca-data", "--allow-newer-file", "--slice", "2", "--load-settings"), command.take(7))
    assertFalse("--arrange" in command)
    assertEquals("$work/job.3mf", command.last())
  }

  @Test
  fun `the owner's presets lie where OrcaSlicer finds what they were made from, and a built-in one goes alone`() {
    vendor("ACME", process = listOf("0.20mm @Box"), machine = listOf("Box 0.4 nozzle"))
    vendor("OrcaFilamentLibrary")
    vendor("Other", machine = listOf("Tower"))
    val seen = mutableMapOf<String, String>()
    val orca = slicing(sliceInfo(allObjects))
    engine(watching(seen, orca)).slice(job, FakeSource(presets), work)

    val own = "orca-data/user/default"
    assertEquals(setOf("job.3mf", "filament1.json", "$own/machine/My Box.json", "$own/process/My TPU.json", "orca-data/system/ACME.opc", "orca-data/system/OrcaFilamentLibrary.opc"), seen.keys)
    assertEquals(presets["machine"], json(seen.getValue("$own/machine/My Box.json")))
    assertEquals(JsonObject(presets.getValue("filament") - "inherits"), json(seen.getValue("filament1.json")))
    val command = orca.commands.single()
    assertEquals("$work/$own/machine/My Box.json;$work/$own/process/My TPU.json", command[command.indexOf("--load-settings") + 1])
    assertEquals("$work/filament1.json", command[command.indexOf("--load-filaments") + 1])
    assertFalse(File(work, "orca-data").exists(), "its data is not kept with the slice")
  }

  @Test
  fun `a preset made from one this OrcaSlicer does not have goes alone, and its process is told of the printer`() {
    File(profiles, "ACME.opc").writeText("in some later form")
    engine(slicing(sliceInfo(allObjects))).slice(job, FakeSource(presets), work)

    assertEquals(JsonObject(presets.getValue("machine") - "inherits"), read(File(work, "machine.json")))
    val process = read(File(work, "process.json"))
    assertEquals(null, process["inherits"])
    assertEquals(json("""{"p":["Box 0.4 nozzle","machine"]}""")["p"], process["compatible_printers"])
  }

  @Test
  fun `settings that have Bambu Studio's newer names get OrcaSlicer's, and adjustments are laid over the printer's`() {
    val bambu = presets + mapOf(
      "machine" to json("""{"name":"m","from":"system","extruder_clearance_max_radius":"68"}"""),
      "process" to json("""{"name":"p","from":"system","reduce_infill_retraction_mode":"Auto"}"""),
    )
    val adjusted = job.copy(adjustments = listOf(PackageAdjustment("x", AdjustmentOutcome.APPLIED, json("""{"farthest_point_timelapse":"1"}"""))))
    engine(slicing(sliceInfo(allObjects))).slice(adjusted, FakeSource(bambu), work)

    assertEquals(json("""{"name":"m","from":"system","farthest_point_timelapse":"1","extruder_clearance_radius":"68"}"""), read(File(work, "machine.json")))
    assertEquals(json("""{"name":"p","from":"system","reduce_infill_retraction":"1"}"""), read(File(work, "process.json")))
    // OrcaSlicer's own name wins where there are both.
    assertEquals(json("""{"reduce_infill_retraction":"1"}"""), OrcaSettings.translated(json("""{"reduce_infill_retraction":"1","reduce_infill_retraction_mode":"Disabled"}""")))
  }

  @Test
  fun `a plate that would have to be arranged is refused, never arranged, and says what to do`() {
    val orca = FakeProgram { _, _ -> 256 - 50 }
    val failure = assertFailsWith<SliceFailed> { engine(orca).slice(job, FakeSource(presets), work) }

    assertEquals(1, orca.commands.size)
    assertEquals(
      "Inserts could not be sliced for P2S: nothing on the plate fits on the printer's bed as it is laid out (log). Printdesk cannot have OrcaSlicer place the parts again. " +
        "Slice this plate with Bambu Studio, which can, or lay it out for P2S and import the project again.",
      failure.message,
    )
  }

  @Test
  fun `any other failure is told by its code and by what was printed`() {
    fun failing(exit: Int, printed: String) = ProcessRunner { _, log -> log.writeText(printed); exit }
    fun message(exit: Int, printed: String) = assertFailsWith<SliceFailed> { engine(failing(exit, printed)).slice(job, FakeSource(presets), work) }.message

    assertEquals("Inserts could not be sliced for P2S: a preset could not be read (can not resolve preset p.json)", message(251, "can not resolve preset p.json\nrun found error, exit\n"))
    assertEquals("Inserts could not be sliced for P2S: OrcaSlicer stopped with code 139 and did not say why", message(139, ""))
    assertEquals("Inserts could not be sliced for P2S: OrcaSlicer stopped with code 0: nothing to do", message(0, "nothing to do"))
  }

  @Test
  fun `an object that is missing from its output fails the slice like any other slicer's`() {
    val failure = assertFailsWith<SliceFailed> { engine(slicing(sliceInfo(allObjects.take(2)))).slice(job, FakeSource(presets), work) }

    assertEquals("Inserts was sliced for P2S without Lid insert. The slicer leaves out what does not fit on the plate. Check the plate in OrcaSlicer.", failure.message)
  }

  @Test
  fun `a slice of OrcaSlicer's is never taken for one of Bambu Studio's`() {
    assertTrue(engine(slicing("")).identity.let { it.startsWith("orca-slicer ") && it.endsWith(" handoff-2") })
    assertEquals(SlicerId.ORCA, engine(slicing("")).id)
  }
}
