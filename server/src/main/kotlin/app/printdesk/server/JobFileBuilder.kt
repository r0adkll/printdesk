package app.printdesk.server

import app.printdesk.engine.OrcaSettings
import app.printdesk.model.SlicerId
import app.printdesk.threemf.Carrier
import app.printdesk.threemf.JobFile
import app.printdesk.threemf.PartRef
import app.printdesk.threemf.PurgeVolumes
import app.printdesk.threemf.ThreeMfArchive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** What a job file is made from. Presets are flattened, with what adjustments set laid over them. */
class JobFileParts(
  val template: ThreeMfArchive,
  /** The plates' own settings, kept from the imported file. */
  val layout: JsonObject,
  val machine: JsonObject,
  val process: JsonObject,
  /** In the job file's filament order, like [colors]. */
  val filaments: List<JsonObject>,
  val colors: List<String>,
  /** The filament number each part prints with. */
  val parts: Map<PartRef, Int>,
)

/** Makes the file a slicer is given, with the settings document that slicer expects in it (D50, D113). One for each slicer. */
fun interface JobFileBuilder {
  /** The job file, and the parts that are no longer in its template. */
  fun build(from: JobFileParts): Pair<ThreeMfArchive, Set<PartRef>>

  companion object {
    /** Null for a slicer the server was not built with. */
    fun of(engine: SlicerId): JobFileBuilder? = when (engine) {
      SlicerId.BAMBU -> BambuJobFile
      SlicerId.ORCA -> OrcaJobFile
      else -> null
    }
  }
}

/** A job file for Bambu Studio. */
object BambuJobFile : JobFileBuilder {
  override fun build(from: JobFileParts) = build(from, Carrier.generate(from.machine, from.process, from.filaments, from.colors))

  /** The job file with the settings document [carrier], which slicers descended from Bambu Studio read alike. */
  internal fun build(from: JobFileParts, carrier: JsonObject): Pair<ThreeMfArchive, Set<PartRef>> {
    var archive = JobFile.withCarrier(from.template, Json.encodeToString(JsonObject.serializer(), carrier).encodeToByteArray(), from.layout)
    // Purge volumes are calculated from the colours the way the slicer's own button does (D60).
    // The multiplier is whatever the imported file had: someone chose it for this model.
    val nozzleVolume = firstNumber(carrier["nozzle_volume"])?.toInt() ?: PurgeVolumes.DEFAULT_NOZZLE_MM3
    val multiplier = firstNumber(from.layout["flush_multiplier"])?.takeIf { it > 0 } ?: 1.0
    archive = JobFile.withPurge(archive, PurgeVolumes.matrix(from.colors, nozzleVolume), multiplier)
    archive = JobFile.withPlateFilamentCount(archive, from.filaments.size)
    archive = JobFile.withEverySlot(archive, 1)
    return JobFile.withPartSlots(archive, from.parts)
  }

  private fun firstNumber(value: JsonElement?): Double? = when (value) {
    is JsonArray -> (value.firstOrNull() as? JsonPrimitive)?.doubleOrNull
    is JsonPrimitive -> value.doubleOrNull
    else -> null
  }
}

/**
 * A job file for OrcaSlicer (D114). It is as for Bambu Studio, with OrcaSlicer's names for the
 * settings. The clearance around the nozzle has to be the same here as in the machine preset it is
 * given beside the file: where it is not, OrcaSlicer places the parts of a plate that prints one
 * object at a time anew. Both are made from the same preset by the same [OrcaSettings].
 */
object OrcaJobFile : JobFileBuilder {
  override fun build(from: JobFileParts) = BambuJobFile.build(from, OrcaSettings.translated(Carrier.generate(from.machine, from.process, from.filaments, from.colors)))
}
