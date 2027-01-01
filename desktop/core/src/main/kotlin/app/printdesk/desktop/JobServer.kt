package app.printdesk.desktop

import app.printdesk.model.Adjustment
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.JobPackage
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintStatus
import app.printdesk.model.ReportSlice
import app.printdesk.model.ReportSliceFailure
import app.printdesk.model.SavePrintJob
import app.printdesk.model.SavePrintMachine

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

  fun createPrintJob(job: CreatePrintJob): PrintJob
  fun savePrintJob(id: String, details: SavePrintJob): PrintJob
  fun deletePrintJob(id: String)

  /** What to slice a print with: the version and colors its job was made with, for the printer it has now (D107). */
  fun printPackage(jobId: String, printId: String): JobPackage

  // Each of these changes one print, and answers its whole job.
  fun savePrintMachine(jobId: String, printId: String, machine: SavePrintMachine): PrintJob
  fun reportSlice(jobId: String, printId: String, report: ReportSlice): PrintJob
  fun reportSliceFailure(jobId: String, printId: String, report: ReportSliceFailure): PrintJob
  fun reslicePrint(jobId: String, printId: String): PrintJob
  fun markPrintSent(jobId: String, printId: String): PrintJob
  fun savePrintStatus(jobId: String, printId: String, status: PrintStatus): PrintJob
}
