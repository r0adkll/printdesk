package app.printdesk.status

import kotlinx.serialization.Serializable

/** Whether the server may send prints straight to a machine over the local network (D116), and whether the machine would take them. */
@Serializable
data class LanSending(
  val machineId: String,
  /** Off unless a person switched it on for this machine. */
  val enabled: Boolean,
  val readiness: LanReadiness,
  /** What [readiness] rests on, in a sentence to show. */
  val explanation: String,
  /** It was on, and the server switched it off by itself, as the machine got another serial or certificate. Until a person switches it again. */
  val offSinceMachineChanged: Boolean = false,
)

/** As far as the machine says by itself. Nothing is sent to it to find out. */
enum class LanReadiness {
  /** It says that it takes commands from others than Bambu Lab's own software: Developer Mode is on. */
  ACCEPTS,

  /** It says that it does not, or has just refused one. */
  REFUSES,

  /** It is not connected, or does not say. Then only sending a print tells. */
  UNKNOWN,
}

@Serializable
data class SaveLanSending(val enabled: Boolean)

/** How to send a print over the local network. Everything can be left out. */
@Serializable
data class SendOverLan(
  /** Which tray to take a filament from, for those not to be left to the server. */
  val trays: List<FilamentTray> = emptyList(),
  /** Whether the machine levels its bed first. */
  val levelBed: Boolean = true,
  val timelapse: Boolean = false,
)

@Serializable
data class FilamentTray(
  /** As the sliced file numbers it, from 1. */
  val filament: Int,
  /** As in [Tray]: null for an external spool. */
  val unit: Int? = null,
  val position: Int,
)

/** What sending a print over the local network would do now, without doing any of it. */
@Serializable
data class LanSendPlan(
  /** Nothing speaks against it as far as can be told before. */
  val canSend: Boolean,
  /** What speaks against it, each in a sentence. */
  val problems: List<String>,
  /** What a person may want to know first. */
  val warnings: List<String>,
  /** The name the file gets on the machine. */
  val fileName: String,
  val sizeBytes: Long?,
  val filaments: List<PlannedFilament>,
  /** What the machine has loaded, as it stands in it. Empty when it is not connected. */
  val loaded: List<LoadedUnit> = emptyList(),
)

/** An AMS unit and its slots in order, or the external spools. */
@Serializable
data class LoadedUnit(
  /** As in [Tray]: null for external spools. */
  val unit: Int?,
  /** Such as `AMS 1`. */
  val name: String,
  val slots: List<LoadedSlot>,
)

@Serializable
data class LoadedSlot(
  val tray: TrayPlace,
  /** Such as `A1`. */
  val name: String,
  /** As in [TrayOption]. */
  val material: String?,
  val colorHex: String?,
  /** What the job or the color list calls that very color, when one of them has it. */
  val colorName: String?,
  /** When the machine says how much is left. */
  val remainingPercent: Int?,
  val isEmpty: Boolean,
)

/** A filament the print uses, and the tray it would come from. */
@Serializable
data class PlannedFilament(
  val number: Int,
  val materialType: String,
  val colorHex: String,
  /** Null when none could be chosen, which one of the plan's problems is about. */
  val tray: TrayPlace?,
  /** Such as `A1`. */
  val trayName: String?,
  /** Every tray the machine has, and what choosing it by hand would mean. */
  val options: List<TrayOption> = emptyList(),
  /** What the job calls the color. The sliced file knows it only by its number. */
  val colorName: String? = null,
  /** How much the print takes of it, when the sliced file says. */
  val grams: Double? = null,
  /** Why it has no tray: the one of the plan's problems that is about it. */
  val problem: String? = null,
  /** No tray is left that it could come from, however the others are chosen. One has to be loaded for it. */
  val needsLoading: Boolean = false,
)

/** A tray as a choice for one filament. */
@Serializable
data class TrayOption(
  val tray: TrayPlace,
  /** Such as `A1`. */
  val name: String,
  /** What is in it, as its maker calls it or failing that the kind of plastic. Null when it is empty or the machine does not know. */
  val material: String?,
  val colorHex: String?,
  val isEmpty: Boolean,
  /** False for an empty tray, for a plastic that is known to be another, and for a tray another filament of the print has. */
  val canUse: Boolean,
  /** What a person should know before choosing it. */
  val warning: String?,
  /** Why it cannot be used, in a sentence. */
  val reason: String? = null,
  /** The filament that has this tray and could take this one's in exchange. To swap, both are chosen by hand. */
  val swapWith: Int? = null,
)
