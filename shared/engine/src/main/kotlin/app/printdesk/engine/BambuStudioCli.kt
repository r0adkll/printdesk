package app.printdesk.engine

import app.printdesk.model.JobPackage
import app.printdesk.model.PresetRef
import app.printdesk.model.SlicerId
import app.printdesk.model.machineSettings
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The setting in which a preset file tells the slicer which of its settings differ from the slicer's own preset. */
private const val DIFFERENCES = "different_settings_to_system"

/**
 * Slices with Bambu Studio's command line. The job file carries a full settings document, and
 * every setting that matters is loaded on top from the package's presets (D45, D50).
 */
class BambuStudioCli(install: SlicerInstall, runner: ProcessRunner = ProcessRunner.REAL) : CommandLineSlicer(install, runner) {
  override val id get() = SlicerId.BAMBU
  override val program get() = "bambu-studio"
  override val handoff get() = "handoff-3"
  override val arranging get() = Arranging.ON_FAILURE

  override fun writePresets(job: JobPackage, source: SliceSource, workDir: File): PresetFiles {
    // Each preset is written with everything it inherits filled in, so the slicer needs nothing
    // else to slice with it. But the sliced file also says which settings differ from the slicer's
    // own presets, and the slicer takes that only from a note in the files it is given. Without
    // it, opening the sliced file in the slicer shows the parent presets' values under the
    // owner's presets' names, though the G-code was made with the right ones (D86).
    fun differences(ref: PresetRef) = source.ownSettings(ref).joinToString(";")
    fun noting(differences: List<String>) = { settings: JsonObject ->
      if (differences.all { it.isEmpty() }) settings else JsonObject(settings + (DIFFERENCES to JsonArray(differences.map(::JsonPrimitive))))
    }
    val inOrder = job.filaments.sortedBy { it.position }
    val ofFilaments = inOrder.map { differences(it.preset) }
    return PresetFiles(
      // What the package's adjustments set is laid over the printer's preset (D112). No note goes with
      // it, since the slicer never keeps a printer's differences (below); its window does not show these settings.
      machine = write(File(workDir, "machine.json"), source, job.machine) { JsonObject(it + job.adjustments.machineSettings) },
      // The process file's note is taken whole, for every preset of the run in the sliced file's
      // order: the process, each filament, then the printer, whose differences the slicer never keeps.
      process = write(File(workDir, "process.json"), source, job.process, noting(listOf(differences(job.process)) + ofFilaments + "")),
      filaments = inOrder.mapIndexed { index, it -> write(File(workDir, "filament${it.position}.json"), source, it.preset, noting(listOf(ofFilaments[index]))) },
    )
  }

  override fun reason(exit: Int, error: String?, log: File) = error ?: "the slicer stopped with code $exit and wrote no result"
}
