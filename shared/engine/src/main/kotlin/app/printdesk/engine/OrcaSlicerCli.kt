package app.printdesk.engine

import app.printdesk.model.JobPackage
import app.printdesk.model.PresetRef
import app.printdesk.model.SlicerId
import app.printdesk.model.machineSettings
import app.printdesk.presets.OrcaPresetCache
import app.printdesk.presets.PresetKind
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Slices with OrcaSlicer's command line (D114). It is given a folder of its own for its data, so it
 * neither reads nor touches what the person's OrcaSlicer keeps.
 */
class OrcaSlicerCli(install: SlicerInstall, runner: ProcessRunner = ProcessRunner.REAL) : CommandLineSlicer(install, runner) {
  override val id get() = SlicerId.ORCA
  override val program get() = "orca-slicer"
  override val handoff get() = "handoff-2"

  // Asked to, it fails on real plates that Bambu Studio arranges, or places them where they collide.
  override val arranging get() = Arranging.UNSUPPORTED

  /** Without the second, it refuses a file that a newer Bambu Studio saved. */
  override fun options(workDir: File) = listOf("--datadir", dataDir(workDir).path, "--allow-newer-file")

  /**
   * Each preset has everything it inherits filled in. One of the owner's also keeps the name of the
   * built-in preset it was made from, and lies where OrcaSlicer looks for a person's presets with the
   * built-in ones beside it: OrcaSlicer then works out itself which settings differ, and the sliced
   * file says so when it is opened (as D86 does for Bambu Studio). Where that built-in preset is not
   * in this OrcaSlicer, the preset goes without the name, and slices just the same.
   */
  override fun writePresets(job: JobPackage, source: SliceSource, workDir: File): PresetFiles {
    dataDir(workDir).deleteRecursively()
    fun preset(kind: PresetKind, ref: PresetRef, name: String, change: (JsonObject) -> JsonObject = { it }): Pair<File, Boolean> {
      val settings = OrcaSettings.translated(change(source.flattenedPreset(ref)))
      val parent = settings.text("inherits")?.takeIf { it.isNotEmpty() && settings.text("from").equals("user", ignoreCase = true) }
      val vendor = parent?.let { vendors.having(kind, it) }
      if (vendor == null) return write(File(workDir, "$name.json"), JsonObject(settings - "inherits")) to false
      val system = File(dataDir(workDir), "system").apply { mkdirs() }
      (listOf(vendor) + vendors.shared).forEach { it.copyTo(File(system, it.name), overwrite = true) }
      // The file has to be called what the preset is.
      val file = File(dataDir(workDir), "user/default/${kind.key}/${settings.text("name") ?: ref.name}.json").apply { parentFile.mkdirs() }
      return write(file, settings) to true
    }

    val (machine, machineKnown) = preset(PresetKind.MACHINE, job.machine, "machine") { JsonObject(it + job.adjustments.machineSettings) }
    val (process, _) = preset(PresetKind.PROCESS, job.process, "process") { settings ->
      // It knows a printer by the built-in preset it came from, and refuses a process made for that one when it cannot tell.
      val printers = (settings[PRINTERS] as? JsonArray).orEmpty()
      if (machineKnown || printers.isEmpty()) settings else JsonObject(settings + (PRINTERS to JsonArray((printers + JsonPrimitive(job.machine.name)).distinct())))
    }
    return PresetFiles(machine, process, job.filaments.sortedBy { it.position }.map { preset(PresetKind.FILAMENT, it.preset, "filament${it.position}").first })
  }

  override fun finished(workDir: File) {
    dataDir(workDir).deleteRecursively()
  }

  override fun reason(exit: Int, error: String?, log: File): String {
    val said = error ?: ERRORS[code(exit)]
    // On a Mac it leaves no result, and what it printed is all there is to go by.
    val detail = log.takeIf { it.isFile }?.readLines().orEmpty().map { it.trim() }.lastOrNull { line -> line.isNotEmpty() && NOISE.none { it in line } && !line.startsWith("[") }?.take(MAX_DETAIL)
    return when {
      said != null && detail != null -> "$said ($detail)"
      said != null -> said
      detail != null -> "OrcaSlicer stopped with code $exit: $detail"
      else -> "OrcaSlicer stopped with code $exit and did not say why"
    }
  }

  override fun advice(exit: Int, job: JobPackage) = if (code(exit) !in LAYOUT) "" else
    ". Printdesk cannot have OrcaSlicer place the parts again. Slice this plate with Bambu Studio, which can, or lay it out for ${job.printer.name} and import the project again."

  /** Its codes are negative, and a program's exit code is not. */
  private fun code(exit: Int) = if (exit > 127) exit - 256 else exit

  private fun dataDir(workDir: File) = File(workDir, "orca-data")

  private val vendors by lazy { Vendors(install.systemPresets) }

  /** The presets this OrcaSlicer ships with, a file for each vendor. Each is read only when it is looked in. */
  private class Vendors(folder: File) {
    private val files = folder.listFiles { file -> file.isFile && file.extension == "opc" }.orEmpty().sortedWith(compareBy({ it.nameWithoutExtension != "BBL" }, { it.name }))
    private val read = HashMap<File, OrcaPresetCache?>()

    /** Filaments of all vendors inherit from these. */
    val shared: List<File> = files.filter { it.nameWithoutExtension == "OrcaFilamentLibrary" }

    @Synchronized
    fun having(kind: PresetKind, name: String): File? = files.firstOrNull { file ->
      // One in a form not known here only means that the sliced file will not say what differs.
      read.getOrPut(file) { runCatching { OrcaPresetCache.read(file) }.getOrNull() }?.presets?.get(kind)?.containsKey(name) == true
    }
  }

  private companion object {
    const val PRINTERS = "compatible_printers"
    const val MAX_DETAIL = 300
    val NOISE = listOf("run found error, exit", "maximum resident")

    /** What its codes mean, for those a person can come upon. */
    val ERRORS = mapOf(
      -5 to "a preset could not be read",
      -6 to "the plate's file could not be read",
      -14 to "there was not enough memory",
      -17 to "the process preset is not for this printer",
      -18 to "the plate's file has a setting with a value it does not allow",
      -20 to "the printer's bed is smaller than the one the plate was laid out for",
      -24 to "the plate's file is from a version of Bambu Studio it does not know",
      -50 to "nothing on the plate fits on the printer's bed as it is laid out",
      -51 to "it does not accept these settings together",
      -52 to "parts of the plate are over the edge of the printer's bed",
      -61 to "a filament is not for the kind of bed plate",
      -62 to "the filaments need temperatures too far apart",
      -63 to "the print head would hit parts already printed, as the plate prints one object at a time",
      -64 to "parts of the plate are in each other's way",
      -100 to "the plate could not be sliced",
      -101 to "parts of the plate, or the prime tower, are in each other's way",
      -102 to "the plate reaches where the printer cannot print",
    )

    /** Those that another layout of the plate would mend. */
    val LAYOUT = setOf(-20, -50, -52, -63, -64, -101, -102)

    fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
  }
}
