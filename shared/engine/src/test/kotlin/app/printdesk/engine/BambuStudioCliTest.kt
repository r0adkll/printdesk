package app.printdesk.engine

import app.printdesk.model.JobPackage
import app.printdesk.model.PlatePart
import app.printdesk.model.PlateParts
import app.printdesk.threemf.JobFile
import app.printdesk.threemf.ZipIo
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BambuStudioCliTest {
  private val work: File = Files.createTempDirectory("printdesk-engine").toFile()
  @AfterTest fun cleanUp() { work.deleteRecursively() }

  private fun engine(program: ProcessRunner) = BambuStudioCli(SlicerInstall(File("/fake/BambuStudio"), File("/fake/profiles"), null), program)
  private fun slice(program: ProcessRunner) = engine(program).slice(insertPlate, FakeSource(), work)

  @Test
  fun `time and grams come from the sliced file itself, with no result file needed`() {
    val sliced = slice(slicing(sliceInfo(allObjects)))

    assertEquals(29605, sliced.printSeconds)
    assertEquals(listOf(104.88), sliced.grams)
    assertEquals(emptyList(), sliced.job.warnings)
  }

  @Test
  fun `a result file that agrees but for rounding says nothing more, and one that does not is warned of`() {
    fun result(seconds: Double, grams: Double) = """{"return_code":0,"error_string":"Success.","sliced_plates":[{"total_predication":$seconds,"filaments":[{"id":1,"total_used_g":$grams}]}]}"""

    assertEquals(emptyList(), slice(slicing(sliceInfo(allObjects), result = result(29605.4, 104.875))).job.warnings)
    assertEquals(listOf("the slicer gives two different weights for this slice"), slice(slicing(sliceInfo(allObjects), result = result(29605.4, 52.1))).job.warnings)
  }

  @Test
  fun `a slice that left an object out fails, though the slicer called it a success`() {
    val failure = assertFailsWith<SliceFailed> { slice(slicing(sliceInfo(allObjects.drop(1)))) }

    assertEquals("Inserts was sliced for P2S without Tray & clip. The slicer leaves out what does not fit on the plate. Check the plate in Bambu Studio.", failure.message)
  }

  @Test
  fun `a slice that prints a part in the filament of another fails, and a hole needs no filament`() {
    fun part(id: Int, filament: Int, kind: String = "normal_part") = """<part id="$id" subtype="$kind"><metadata key="extruder" value="$filament"/></part>"""
    fun file(vararg parts: String) = zip(
      "Metadata/model_settings.config" to """<config><object id="2"><metadata key="name" value="Cube"/>${parts.joinToString("")}</object>""" +
        """<plate><metadata key="plater_id" value="2"/><model_instance><metadata key="object_id" value="2"/><metadata key="instance_id" value="0"/></model_instance></plate></config>""",
      "3D/3dmodel.model" to """<model><build><item objectid="2" printable="1"/></build></model>""",
    )
    val job = insertPlate.copy(filaments = listOf("Body", "Lid").mapIndexed { at, slot -> insertPlate.filaments.single().copy(position = at + 1, slot = slot) })
    fun slice(file: ByteArray) = engine(slicing(sliceInfo(listOf("Cube")))).slice(job, FakeSource(file = file), work)

    val failure = assertFailsWith<SliceFailed> { slice(file(part(1, 1), part(2, 2))) }
    assertEquals("Inserts was sliced for P2S without using Lid (Red), so parts of it would come out in the wrong color.", failure.message)
    assertEquals(listOf(104.88, 0.0), slice(file(part(1, 1), part(2, 2, "negative_part"))).grams)
  }

  @Test
  fun `objects named otherwise in the sliced file are counted, not missed`() {
    slice(slicing(sliceInfo(listOf("a", "b", "c"))))
    val failure = assertFailsWith<SliceFailed> { slice(slicing(sliceInfo(listOf("a", "b")))) }

    assertEquals("Inserts was sliced for P2S without 1 of its 3 objects. The slicer leaves out what does not fit on the plate. Check the plate in Bambu Studio.", failure.message)
  }

  @Test
  fun `a sliced file with no G-code, no filament or nothing to read is no slice`() {
    fun message(program: ProcessRunner) = assertFailsWith<SliceFailed> { slice(program) }.message

    assertEquals("Inserts was sliced for P2S, but the sliced file has no G-code in it, so there is nothing to print.", message(slicing(sliceInfo(allObjects), gcode = null)))
    assertEquals("Inserts was sliced for P2S, but the sliced file has no G-code in it, so there is nothing to print.", message(slicing(sliceInfo(allObjects), gcode = "")))
    assertEquals("Inserts was sliced for P2S, but it uses no filament, so something is wrong with the slice.", message(slicing(sliceInfo(allObjects, grams = "0.00"))))
    assertEquals("Inserts was sliced but the slicer's result could not be read", message(slicing("<config/>")))
  }

  @Test
  fun `slices made before parts kept their own filament are not used again`() {
    assertEquals("bambu-studio 0 0 handoff-3", engine(slicing("")).identity)
  }

  @Test
  fun `of a plate printed in part, exactly the chosen parts have to be there`() {
    val parts = PlateParts(listOf(PlatePart("Lid insert", 1, "6")), listOf(PlatePart("Tray & clip", 1, "4")))
    // As the server leaves the tray out: off, and not on the plate's list.
    val file = jobFile().let { bytes ->
      JobFile.withoutObjects(ZipIo.read(bytes), 2, setOf("4")).let(ZipIo::write)
    }
    fun slice(objects: List<String>) = engine(slicing(sliceInfo(objects))).slice(insertPlate.copy(parts = parts), FakeSource(file = file), work)

    assertEquals(listOf(104.88), slice(listOf("Lid insert")).grams)
    val failure = assertFailsWith<SliceFailed> { slice(allObjects) }
    assertEquals("Inserts was sliced for P2S with 3 parts, where only 1 was to be printed.", failure.message)
  }

  @Test
  fun `another choice of parts is another slice and another weight, and the whole plate is what it always was`() {
    fun of(vararg printed: String) = insertPlate.copy(parts = PlateParts(printed.map { PlatePart(it) }, listOf(PlatePart("Clip"))))
    val slicer = engine(slicing(sliceInfo(allObjects)))
    val all = listOf(insertPlate, of("Lid insert"), of("Lid insert", "Tray"))
    assertEquals(3, all.map { it.weighing() }.toSet().size)
    assertEquals(3, all.map { it.sliceKey(slicer) }.toSet().size)
  }

  @Test
  fun `of a plate printed in part, only the filaments of the chosen parts have to be used`() {
    fun thing(id: Int, name: String, filament: Int) = """<object id="$id"><metadata key="name" value="$name"/><part id="${id * 10}" subtype="normal_part"><metadata key="extruder" value="$filament"/></part></object>"""
    val whole = zip(
      "Metadata/model_settings.config" to "<config>${thing(1, "Body", 2)}${thing(2, "Lid", 1)}" + """<plate><metadata key="plater_id" value="2"/>""" +
        listOf(1, 2).joinToString("") { """<model_instance><metadata key="object_id" value="$it"/><metadata key="instance_id" value="0"/></model_instance>""" } + "</plate></config>",
      "3D/3dmodel.model" to """<model><build><item objectid="1" printable="1"/><item objectid="2" printable="1"/></build></model>""",
    )
    fun without(id: String) = ZipIo.write(JobFile.withoutObjects(ZipIo.read(whole), 2, setOf(id)))
    fun only(name: String, other: String) = insertPlate.copy(parts = PlateParts(listOf(PlatePart(name)), listOf(PlatePart(other))))
    fun slice(job: JobPackage, file: ByteArray) = engine(slicing(sliceInfo(listOf(job.parts!!.printed.single().name)))).slice(job, FakeSource(file = file), work)

    // The slice uses filament 1, which is the lid's. That the body's goes unused is as it should be.
    assertEquals(listOf(104.88), slice(only("Lid", "Body"), without("1")).grams)
    assertEquals("Inserts was sliced for P2S without using filament 2, so parts of it would come out in the wrong color.", assertFailsWith<SliceFailed> { slice(only("Body", "Lid"), without("2")) }.message)
  }
}
