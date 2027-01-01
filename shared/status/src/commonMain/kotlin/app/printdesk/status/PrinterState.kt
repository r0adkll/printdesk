package app.printdesk.status

import kotlinx.serialization.Serializable

enum class PrinterActivity {
  IDLE,
  PREPARING,
  PRINTING,
  PAUSED,
  FINISHED,
  FAILED,

  /** The printer named a state this version does not know; see [PrinterState.activityName]. */
  OTHER,
}

/** What a printer last said about itself. Everything it left out is null or an empty list. */
@Serializable
data class PrinterState(
  val activity: PrinterActivity?,
  /** The printer's own word for [activity], such as `RUNNING`. */
  val activityName: String?,
  val progressPercent: Int?,
  val remainingMinutes: Int?,
  val layer: Int?,
  val totalLayers: Int?,
  /** What the printer calls the print it has: as far as is known, the name of the file sent to it. */
  val jobName: String?,
  val nozzles: List<Nozzle>,
  val amsUnits: List<AmsUnit>,
  val externalSpools: List<Tray>,
  /** When the newest report behind this state arrived, by the clock of whoever received it. */
  val updatedAtEpochMillis: Long,
  /** The file the printer says it prints from, which can be a path inside the file sent to it. */
  val fileName: String? = null,
)

@Serializable
data class Nozzle(val id: Int, val diameterMm: Double?, val type: String?)

@Serializable
data class AmsUnit(val id: Int, val humidity: Int?, val temperatureCelsius: Double?, val trays: List<Tray>)

/**
 * One place a spool can be. "Tray" is the printer's word; a slot in Printdesk is a color role in a
 * project.
 */
@Serializable
data class Tray(
  /** The AMS unit the tray is in; null for an external spool. */
  val unit: Int?,
  val position: Int,
  /** An empty tray has none of the values below. A loaded one the printer cannot identify may not either. */
  val isEmpty: Boolean,
  val materialType: String? = null,
  /** `#RRGGBB`. */
  val colorHex: String? = null,
  /** The same identifier as a filament preset's `filament_id`. */
  val filamentId: String? = null,
  val subBrand: String? = null,
  val remainingPercent: Int? = null,
)
