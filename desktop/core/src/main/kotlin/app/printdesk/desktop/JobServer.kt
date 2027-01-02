package app.printdesk.desktop

import app.printdesk.model.Adjustment
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.EstimateRequest
import app.printdesk.model.JobPackage
import app.printdesk.model.PlateEstimate
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintStatus
import app.printdesk.model.ReportSlice
import app.printdesk.model.ReportSliceFailure
import app.printdesk.model.SavePrintJob
import app.printdesk.model.SavePrintMachine
import app.printdesk.model.SliceOn
import app.printdesk.model.SliceRecord
import app.printdesk.model.Slicing
import app.printdesk.status.LanSendPlan
import app.printdesk.status.SendOverLan
import java.io.File

/**
 * The part of the server that keeps jobs (D105). The real one speaks HTTP; tests use a fake.
 * A step a print's status does not allow is a [ServerRefusal] of 409: someone else got there first,
 * so the job should be read again.
 */
interface JobServer {
  /** Newest first. [active] keeps only those with something left to do, or only those without. [before] is the last job of the page before. */
  fun printJobs(projectId: String? = null, active: Boolean? = null, limit: Int = 50, before: String? = null): List<PrintJob>
  /** Null when there is no such job. */
  fun printJob(id: String): PrintJob?
  /** What can be set on top of the presets when slicing (D112). None when the server is too old to have any. */
  fun adjustments(): List<Adjustment> = emptyList()

  /** What the server's last slices of exactly the same came to, for the plates it has any of (D119). None when it is too old to say. */
  fun estimates(projectId: String, request: EstimateRequest): List<PlateEstimate> = emptyList()

  fun createPrintJob(job: CreatePrintJob): PrintJob
  fun savePrintJob(id: String, details: SavePrintJob): PrintJob
  fun deletePrintJob(id: String)

  /** What to slice a print with: the version and colors its job was made with, for the printer it has now (D107). */
  fun printPackage(jobId: String, printId: String): JobPackage

  /** How the server slices (D115). Null when it is too old to, and then it is not to be asked to either. */
  fun slicing(): Slicing? = null
  /** What the print's slice was made from. */
  fun sliceRecord(jobId: String, printId: String): SliceRecord = throw ServerRefusal(404, "this server keeps no sliced files")
  /** Writes the print's sliced file to [into]. */
  fun downloadSliced(jobId: String, printId: String, into: File): Unit = throw ServerRefusal(404, "this server keeps no sliced files")
  /** Gives the server the file a print was sliced to here. */
  fun uploadSliced(jobId: String, printId: String, file: File) {}

  // Each of these changes one print, and answers its whole job.
  fun savePrintMachine(jobId: String, printId: String, machine: SavePrintMachine): PrintJob
  fun reportSlice(jobId: String, printId: String, report: ReportSlice): PrintJob
  fun reportSliceFailure(jobId: String, printId: String, report: ReportSliceFailure): PrintJob
  /** Has it sliced anew, or for the first time, [on] the server or a desktop. [anyWeight] is a person's word that it may be far lighter than before. */
  fun reslicePrint(jobId: String, printId: String, on: SliceOn = SliceOn.DESKTOP, anyWeight: Boolean = false): PrintJob
  fun markPrintSent(jobId: String, printId: String): PrintJob
  fun savePrintStatus(jobId: String, printId: String, status: PrintStatus): PrintJob

  /** What [sendOverLan] would do now. It does nothing, and asks the machine nothing (D116). */
  fun checkSendOverLan(jobId: String, printId: String, how: SendOverLan): LanSendPlan = throw ServerRefusal(404, "this server cannot send prints")
  /** Has the server begin to send a print to its machine, which then goes on by itself: see [app.printdesk.model.JobPrint.lanSend]. */
  fun sendOverLan(jobId: String, printId: String, how: SendOverLan): PrintJob = throw ServerRefusal(404, "this server cannot send prints")
}
