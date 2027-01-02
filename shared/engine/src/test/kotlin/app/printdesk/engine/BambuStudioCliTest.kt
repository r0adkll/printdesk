package app.printdesk.engine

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
  fun `the engine's identity is as it was before it moved, so that slices made then are still good`() {
    assertEquals("bambu-studio 0 0 handoff-2", engine(slicing("")).identity)
  }
}
