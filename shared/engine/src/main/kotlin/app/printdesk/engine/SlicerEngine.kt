package app.printdesk.engine

import app.printdesk.model.JobPackage
import app.printdesk.model.PresetRef
import app.printdesk.model.SlicerId
import java.io.File
import kotlinx.serialization.json.JsonObject

/** Turns a job package into a sliced file. One implementation per slicer (D5, D113). */
fun interface SlicerEngine {
  /** Slices [job] in [workDir], which is its own. Throws [SliceFailed], with what a person can do about it. */
  fun slice(job: JobPackage, source: SliceSource, workDir: File): SlicedJob

  /** The slicer, and so the packages, this one is for. */
  val id: SlicerId get() = SlicerId.BAMBU

  /** Changes when the slicer itself does, so that slices made by an older one are not reused (D70). */
  val identity: String get() = ""
}

/** Where a package's files and presets come from: a server over the network, or the server itself. */
interface SliceSource {
  fun file(hash: String): ByteArray
  fun flattenedPreset(ref: PresetRef): JsonObject

  /**
   * The settings one of the owner's own presets sets itself, over what it inherits. Empty for a
   * preset of the slicer's. The sliced file says so, for whoever opens it in the slicer (D86).
   */
  fun ownSettings(ref: PresetRef): List<String> = emptyList()
}

open class SliceFailed(message: String) : Exception(message)

/** It was sliced, but weighs so much less than before that something is probably missing. Only a person can say that it is right. */
class SliceTooLight(message: String) : SliceFailed(message)

/** The slicers that can be run here. What a package is sliced with is looked up by what it is for. */
class SlicerEngines(private val engines: List<SlicerEngine>) {
  constructor(vararg engines: SlicerEngine) : this(engines.toList())

  init {
    require(engines.distinctBy { it.id }.size == engines.size) { "two engines are for the same slicer" }
  }

  val ids: List<SlicerId> get() = engines.map { it.id }

  /** Throws [SliceFailed] for a slicer this app was not built with. */
  operator fun get(id: SlicerId): SlicerEngine =
    engines.firstOrNull { it.id == id } ?: throw SliceFailed("This version of Printdesk cannot slice with ${id.label}. Update it, or choose another slicer.")
}

/** One installed slicer. */
data class SlicerInstall(
  /** The program that is run. */
  val binary: File,
  /** The presets it ships with. */
  val systemPresets: File,
  /** Its own folder for a person's settings and presets. Only ever read, and not there on a server. */
  val dataDir: File?,
  /** Its release, where that is known without running it. Null leaves it to the program's file to tell one from another. */
  val version: String? = null,
)

/** Where slicers are on this kind of computer. One implementation per operating system. */
fun interface SlicerLocator {
  /** Where [id] belongs, whether or not it is there. Null when this kind of computer has no place for it. */
  fun locate(id: SlicerId): SlicerInstall?
}

/** Every slicer Printdesk can run, as [locator] finds them. [programs] are other copies of them to run, by slicer. */
fun slicerEngines(locator: SlicerLocator, programs: Map<SlicerId, File> = emptyMap(), runner: ProcessRunner = ProcessRunner.REAL): SlicerEngines {
  fun engine(id: SlicerId, make: (SlicerInstall, ProcessRunner) -> SlicerEngine): SlicerEngine? =
    locator.locate(id)?.let { found -> make(programs[id]?.let { found.copy(binary = it) } ?: found, runner) }
  return SlicerEngines(listOfNotNull(engine(SlicerId.BAMBU, ::BambuStudioCli), engine(SlicerId.ORCA, ::OrcaSlicerCli)))
}

/** Runs a program and waits for it. Returns its exit code. Replaced in tests. */
fun interface ProcessRunner {
  fun run(command: List<String>, log: File): Int

  companion object {
    val REAL = ProcessRunner { command, log ->
      ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log).start().waitFor()
    }
  }
}
