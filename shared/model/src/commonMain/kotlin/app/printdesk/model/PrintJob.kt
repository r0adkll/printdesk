package app.printdesk.model

import kotlinx.serialization.Serializable

/**
 * One request to print a project with chosen options: what the glossary calls a job (D105). Not
 * [Job], which is the older name in code for a plate of a project's version.
 */
@Serializable
data class PrintJob(
  val id: String,
  /** Short and unique among all jobs there ever were, such as `PD-7KX2MQ`. */
  val code: String,
  val projectId: String,
  val projectName: String,
  /** The version it was made from, which stays the same when the project gets a newer one. */
  val versionId: String,
  val versionNumber: Int,
  val name: String,
  val note: String?,
  /** An order number or the like, from wherever the job was asked for. */
  val orderRef: String?,
  /** How many of each plate to print. */
  val quantity: Int,
  /** The colorway the choices started from. It may have been changed or deleted since. */
  val colorwayId: String?,
  /** Its name when the job was made. */
  val colorwayName: String?,
  /**
   * What was chosen for every option, defaults and the colorway's choices included, so that it still
   * means the same when those change. Resolve with these and without the colorway.
   */
  val choices: Map<String, String>,
  /** The colors as they were when the job was made, for the slots its plates print with. */
  val slots: List<PrintJobSlot>,
  /** In the project's order of plates, then by copy. Never empty. */
  val prints: List<JobPrint>,
  val createdAtEpochMillis: Long,
  /** When the job or any of its prints last changed. */
  val updatedAtEpochMillis: Long,
  /** See [overallStatus]. Sent, so every client reads the same answer. */
  val status: PrintStatus = overallStatus(prints.map { it.status }),
  /** How many prints have each status, those no print has included. */
  val counts: Map<PrintStatus, Int> = PrintStatus.entries.associateWith { status -> prints.count { it.status == status } },
  /**
   * What its slicing adjustments were set to when it was made, by [Adjustment.id] (D112). One that is
   * not here goes by its default when the job is sliced.
   */
  val adjustments: Map<String, AdjustmentValue> = emptyMap(),
)

/** What a slot was printed in, by name and shade, so that it can be read after the color is changed or deleted. */
@Serializable
data class PrintJobSlot(val slot: String, val colorId: String, val colorName: String, val materialName: String?, val hex: String)

/** One copy of one plate on one machine. */
@Serializable
data class JobPrint(
  val id: String,
  /** The job's code and a number, such as `PD-7KX2MQ-3`. It goes at the end of the sliced file's name. */
  val code: String,
  /** The plate's id and name in the job's version: a [Job] there. */
  val plateId: String,
  val plateName: String,
  /** From 1 to the job's quantity. */
  val copy: Int,
  /** What it is sliced for. The printer may have been deleted since; its name is kept. */
  val printerId: String,
  val printerName: String,
  /** Null when no machine was chosen. Like the printer, it may have been deleted since. */
  val machineId: String?,
  val machineName: String?,
  val status: PrintStatus,
  /** Who the status comes from. */
  val statusSource: StatusSource,
  /** Percent printed, when the machine says. */
  val progress: Int?,
  /** Why it failed or stopped. */
  val message: String?,
  /** What slicing came to, once it has been sliced. */
  val slice: PrintSlice?,
  /** The last time it was sent. */
  val sentAtEpochMillis: Long?,
  val startedAtEpochMillis: Long?,
  /** When it was done, stopped or cancelled. */
  val finishedAtEpochMillis: Long?,
  /** The slicer its plate is sliced with, as it was when the job was made (D114). */
  val engine: SlicerId = SlicerId.BAMBU,
  /** Whose it is to slice, now and when it is sliced again (D115). Only that one begins to. */
  val sliceOn: SliceOn = SliceOn.DESKTOP,
  /** It failed only because the server found its slice far lighter than an earlier one of the same plate. A person who knows that to be right can have it sliced at any weight. */
  val tooLight: Boolean = false,
  /** The last time it was sent, the server sent it straight to the machine (D116), and not a person through the slicer's own apps. */
  val sentOverLan: Boolean = false,
  /** Set while the server is sending it to the machine. Its status is still [PrintStatus.READY] then. */
  val lanSend: LanSendProgress? = null,
  /** What it has of its plate, when the job was made for some of its parts only (D125). Null when it has all of it. */
  val parts: PlateParts? = null,
)

@Serializable
data class LanSendProgress(
  val stage: LanSendStage,
  /** Of the upload. */
  val percent: Int,
)

enum class LanSendStage {
  UPLOADING,

  /** The machine has the file and was told to print it, and has yet to show that it does. */
  STARTING,
}

/** A print on a machine, with as much of its job as it takes to name it. */
@Serializable
data class MachinePrint(val jobId: String, val jobName: String, val projectName: String, val quantity: Int, val print: JobPrint)

/** Where a print is sliced (D115). */
enum class SliceOn {
  SERVER,

  /** On a computer with the desktop app. Which one, they settle among themselves (D107). */
  DESKTOP,
}

enum class PrintStatus {
  /** Waiting to be sliced, or being sliced, where [JobPrint.sliceOn] says. */
  SLICING,

  /** Sliced, and can be sent. */
  READY,

  /** Handed over, and not yet seen printing. */
  SENT,
  PRINTING,
  DONE,

  /** It could not be sliced. */
  FAILED,

  /** It stopped or was cancelled at the machine. */
  ATTENTION,
  CANCELLED,
}

/** [DESKTOP] stands for Printdesk itself, the server's slicing included: apps from before that know no other word. */
enum class StatusSource { DESKTOP, MACHINE, MANUAL }

/** A sliced file's numbers. */
@Serializable
data class PrintSlice(
  val seconds: Long,
  val grams: Double,
  /** Grams of each filament, in the order of the job package's filaments. */
  val filamentGrams: List<Double>,
  /** SHA-256 of the sliced file, as lowercase hex. */
  val fingerprint: String,
  /** The computer that sliced it, as it calls itself. */
  val slicedOn: String,
  /** The file as the server has it (D115). Null when it has none: it was sliced elsewhere, or was deleted some time after its job was done. Passed over in a report. */
  val file: SlicedFile? = null,
  /** What became of each slicing adjustment when it was sliced (D119). Null where that is not known: it was sliced before this was kept, or by an app that does not say. */
  val adjustments: List<PackageAdjustment>? = null,
)

/** A sliced file on the server. */
@Serializable
data class SlicedFile(
  val sizeBytes: Long,
  /** As lowercase hex, which is how printers are told of a file's content. */
  val md5: String,
)

/** What a print's slice was made from, for whoever checks it before sending. */
@Serializable
data class SliceRecord(
  val job: JobPackage,
  /** True when the plate did not fit as laid out and the slicer placed the parts again. */
  val rearranged: Boolean,
)

/** How the server slices, and with what (D115). */
@Serializable
data class Slicing(
  /** Off, every print the server is asked to slice fails and says so. */
  val enabled: Boolean,
  /** How many plates it slices at once. */
  val concurrency: Int,
  /** The slicers it has. */
  val engines: List<ServerSlicer>,
)

@Serializable
data class ServerSlicer(val engine: SlicerId, val version: String?)

@Serializable
data class SaveSlicing(val enabled: Boolean, val concurrency: Int)

/** The order in which a status speaks for a whole job: what needs a person first, then the least far along. */
private val precedence = listOf(
  PrintStatus.ATTENTION, PrintStatus.FAILED, PrintStatus.READY, PrintStatus.SLICING,
  PrintStatus.PRINTING, PrintStatus.SENT, PrintStatus.DONE,
)

/** One status for a job with prints of these [statuses]. Cancelled only when every print is. */
fun overallStatus(statuses: Collection<PrintStatus>): PrintStatus =
  precedence.firstOrNull { it in statuses } ?: PrintStatus.CANCELLED

/** Whether there is still something to do or to wait for. */
val PrintStatus.isActive: Boolean get() = this != PrintStatus.DONE && this != PrintStatus.CANCELLED

/** A new job. Its choices are as in [ResolveRequest], and are for the project's latest version. */
@Serializable
data class CreatePrintJob(
  val projectId: String,
  val name: String,
  val quantity: Int,
  /** The plates to print. Those not listed are left out. */
  val plates: List<PlateCopies>,
  val colorway: String? = null,
  val choices: Map<String, String> = emptyMap(),
  val note: String? = null,
  val orderRef: String? = null,
  /** What to set slicing adjustments to, by [Adjustment.id]. Those left out go by their defaults. */
  val adjustments: Map<String, AdjustmentValue> = emptyMap(),
  /** The slicer for a plate, by its name, where it is not to be its recipe's. */
  val engines: Map<String, SlicerId> = emptyMap(),
  /** Who slices its prints. Left out, as desktop apps from before the server could do, a desktop does. */
  val sliceOn: SliceOn? = null,
)

/** Asks what plates came to when the server last sliced them exactly as they would be now (D119). The choices are as in [CreatePrintJob]. */
@Serializable
data class EstimateRequest(
  val plates: List<PlateOnPrinter>,
  val colorway: String? = null,
  val choices: Map<String, String> = emptyMap(),
  val adjustments: Map<String, AdjustmentValue> = emptyMap(),
  val engines: Map<String, SlicerId> = emptyMap(),
)

/** A plate, by its name, sliced for a printer. */
@Serializable
data class PlateOnPrinter(
  val plate: String,
  val printerId: String,
  /** As in [PlateCopies]. */
  val parts: List<PlatePart>? = null,
)

/** What one copy of a plate takes, going by an earlier slice. */
@Serializable
data class PlateEstimate(val plate: String, val printerId: String, val seconds: Long, val grams: Double, val slicedAtEpochMillis: Long)

/** Where the copies of one plate are printed. They add up to the job's quantity. */
@Serializable
data class PlateCopies(
  val plate: String,
  val copies: List<CopiesOn>,
  /** The parts of the plate to print, the same for every copy (D125). Left out, all of them are. */
  val parts: List<PlatePart>? = null,
)

/** So many copies on one machine, or for a printer when no machine is chosen. */
@Serializable
data class CopiesOn(
  val count: Int,
  val machineId: String? = null,
  /** Needed without a machine. With one it can be left out, and must otherwise be the machine's own. */
  val printerId: String? = null,
)

/** The details of a job that can be changed after it was made. All three are replaced. */
@Serializable
data class SavePrintJob(val name: String, val note: String? = null, val orderRef: String? = null)

/** Another machine for a print, or only a printer; as in [CopiesOn]. */
@Serializable
data class SavePrintMachine(val machineId: String? = null, val printerId: String? = null)

@Serializable
data class ReportSlice(
  /** The printer it was sliced for. Refused when the print has been given another one meanwhile. */
  val printerId: String,
  val slice: PrintSlice,
)

@Serializable
data class ReportSliceFailure(
  /** As in [ReportSlice]. */
  val printerId: String,
  val message: String,
)

/** A status a person gives a print, whatever it was. */
@Serializable
data class SavePrintStatus(val status: PrintStatus, val message: String? = null)
