package app.printdesk.engine

import app.printdesk.model.SlicerId
import java.io.File
import kotlin.test.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Runs a real slicer, when asked to. Nothing of it is in the repository: PRINTDESK_REAL_SLICE is a
 * folder with `job.3mf`, `machine.json`, `process.json` and `filament1.json`, and PRINTDESK_REAL_PLATE
 * the plate. PRINTDESK_REAL_SLICER is the slicer's id, PRINTDESK_REAL_BINARY its program and
 * PRINTDESK_REAL_OUT where to slice. It prints what came of it.
 */
class RealSlicerTest {
  @Test
  fun `a real slice, when asked for`() {
    val folder = System.getenv("PRINTDESK_REAL_SLICE")?.let(::File) ?: return
    fun preset(name: String) = Json.parseToJsonElement(File(folder, "$name.json").readText()).jsonObject
    val filaments = folder.list().orEmpty().filter { it.matches(Regex("filament\\d+\\.json")) }.map { it.removeSuffix(".json") }.sortedBy { it.removePrefix("filament").toInt() }
    val id = SlicerId(System.getenv("PRINTDESK_REAL_SLICER") ?: "bambu")
    val binary = File(System.getenv("PRINTDESK_REAL_BINARY") ?: error("say which program to run"))
    val install = SlicerInstall(binary, File(binary.parentFile.parentFile, "Resources/profiles"), null)
    val engine = when (id) {
      SlicerId.BAMBU -> BambuStudioCli(install)
      SlicerId.ORCA -> OrcaSlicerCli(install)
      else -> error("there is no engine for $id")
    }
    val job = insertPlate.copy(
      engine = id, plateIndex = System.getenv("PRINTDESK_REAL_PLATE").toInt(),
      filaments = filaments.mapIndexed { index, name -> insertPlate.filaments.single().copy(position = index + 1, preset = ref(name)) },
    )

    val sliced = engine.slice(job, FakeSource((filaments + "machine" + "process").associateWith(::preset), file = File(folder, "job.3mf").readBytes()), File(System.getenv("PRINTDESK_REAL_OUT")))

    println("REAL $id: ${sliced.printSeconds} s, ${sliced.grams} g, rearranged ${sliced.rearranged}, warnings ${sliced.job.warnings}, ${sliced.file}")
  }
}
