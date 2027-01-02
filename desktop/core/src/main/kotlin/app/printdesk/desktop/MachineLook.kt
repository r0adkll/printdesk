package app.printdesk.desktop

import app.printdesk.model.JobPackage
import app.printdesk.model.Material
import app.printdesk.model.PackageFilament
import app.printdesk.model.PresetRef
import app.printdesk.model.printCodeIn
import app.printdesk.status.FilamentFit
import app.printdesk.status.MachineStatus
import app.printdesk.status.NeededFilament
import app.printdesk.status.PrinterActivity
import app.printdesk.status.PrinterState
import app.printdesk.status.compareFilaments
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A machine as it was last read, and how what it has loaded compares with one job. It only informs (D95). */
data class MachineLook(
  val status: MachineStatus,
  /** For each of the job's filaments, by its position. Empty when the machine could not be read. */
  val fits: Map<Int, FilamentFit>,
)

/** True from the start of a job until it ends, a pause included. */
val PrinterState.isBusy: Boolean
  get() = activity == PrinterActivity.PREPARING || activity == PrinterActivity.PRINTING || activity == PrinterActivity.PAUSED

/** The code of the print a machine is at, or was at last (D117). A server from before that leaves it to be found in the name. */
val MachineStatus.code: String?
  get() = printCode ?: state?.let { printCodeIn(it.jobName.orEmpty()) }

/** What a job needs loaded, to compare a machine with whenever what it says changes. */
class JobNeeds internal constructor(private val needed: Map<Int, NeededFilament?>) {
  fun look(status: MachineStatus) = MachineLook(status, status.state?.let { compare(needed, it) }.orEmpty())
}

/** The [machines] of a job's printer, and what the job [needs] of them. */
class MachineLooks(val machines: List<MachineLook>, val needs: JobNeeds)

/**
 * Asks the server for the status of the machines of the job's printer, and compares each with the
 * job. Null when the server is too old to have machines. Throws when it cannot be asked or refuses.
 */
fun lookAtMachines(job: JobPackage, api: PrintdeskApi, materials: () -> List<Material>): MachineLooks? {
  val statuses = api.machineStatuses(job.printer.id) ?: return null
  val needs = JobNeeds(neededFilaments(job, api, materials))
  return MachineLooks(statuses.map(needs::look), needs)
}

/**
 * The machine to show first: one that could be read before one that could not, then the one with
 * the most of the job's filaments loaded, then one that is not printing, then the server's order.
 */
fun List<MachineLook>.best(): MachineLook? = maxWithOrNull(
  compareBy({ it.status.state != null }, { look -> look.fits.values.count { it is FilamentFit.Match } }, { it.status.state?.isBusy == false }),
)

/**
 * How one color of a job compares with what a machine has loaded, for a job that has no package yet.
 * [material] is what the color is of; without it nothing can be told.
 */
fun fitOf(hex: String, material: Material?, state: PrinterState): FilamentFit =
  material?.type?.ifBlank { null }?.let { compareFilaments(listOf(NeededFilament(it, hex)), state).single() } ?: FilamentFit.Unknown

/** A filament whose material's type is not known cannot be compared, which is not the same as not being loaded. */
private fun compare(needed: Map<Int, NeededFilament?>, state: PrinterState): Map<Int, FilamentFit> =
  needed.mapValues { (_, filament) -> filament?.let { compareFilaments(listOf(it), state).single() } ?: FilamentFit.Unknown }

/**
 * What to look for, by position. A package names a filament's material as the owner does ("Bambu PLA
 * Basic"), which is not a type of plastic, so the type comes from the material itself, or failing
 * that from the filament preset. The preset also has the id that tells one maker's lines apart.
 * Neither list has to be there: without them less can be told.
 */
private fun neededFilaments(job: JobPackage, api: PrintdeskApi, materials: () -> List<Material>): Map<Int, NeededFilament?> {
  val known = orNull(materials).orEmpty()
  val presets = job.filaments.map { it.preset }.distinct().associateWith { ref: PresetRef -> orNull { api.flattenedPreset(ref) } }
  return job.filaments.associate { filament ->
    val preset = presets[filament.preset]
    val type = known.of(filament)?.type?.ifBlank { null } ?: preset?.text("filament_type")
    filament.position to type?.let { NeededFilament(it, filament.color.hex, preset?.text("filament_id")) }
  }
}

private fun List<Material>.of(filament: PackageFilament) =
  firstOrNull { it.id == filament.color.materialId } ?: firstOrNull { it.name == filament.material }

/** A setting's value, or the first of a list of them, since the slicer writes most as lists. */
private fun JsonObject.text(key: String): String? =
  (this[key].let { if (it is JsonArray) it.firstOrNull() else it } as? JsonPrimitive)?.contentOrNull?.ifBlank { null }

private fun <T> orNull(read: () -> T): T? = try {
  read()
} catch (_: Exception) {
  null
}
