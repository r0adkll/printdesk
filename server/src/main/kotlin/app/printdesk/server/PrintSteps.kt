package app.printdesk.server

import app.printdesk.model.JobPrint
import app.printdesk.model.PrintSlice
import app.printdesk.model.PrintStatus
import app.printdesk.model.StatusSource

/** A print is not at a point where that can happen to it, perhaps since someone else changed it. The message says so. */
class PrintNotReadyException(message: String) : Exception(message)

/*
 * Every way a print's status changes at a client's request (D105), as plain functions from the print as
 * it was to the print as it will be. Nothing else decides what may follow what.
 */

/** The desktop sliced it for [printerId]. */
fun JobPrint.sliced(printerId: String, result: PrintSlice): JobPrint {
  requireSlicingFor(printerId)
  return copy(status = PrintStatus.READY, statusSource = StatusSource.DESKTOP, message = null, slice = result)
}

/** The desktop could not slice it for [printerId]. */
fun JobPrint.sliceFailed(printerId: String, reason: String): JobPrint {
  requireSlicingFor(printerId)
  return copy(status = PrintStatus.FAILED, statusSource = StatusSource.DESKTOP, message = reason)
}

private fun JobPrint.requireSlicingFor(printerId: String) {
  requireStatus("is not waiting to be sliced", PrintStatus.SLICING)
  // A slice started before the print was moved would otherwise be sent to a printer it is not for.
  if (printerId != this.printerId) throw PrintNotReadyException("print $code is now for $printerName, so a slice for another printer is of no use to it")
}

fun JobPrint.sliceAgain(): JobPrint {
  requireStatus("cannot be sliced again", PrintStatus.READY, PrintStatus.FAILED)
  return toSlice()
}

/** Handed over to be printed, for the first time or again. */
fun JobPrint.sent(now: Long): JobPrint {
  requireStatus("cannot be sent", PrintStatus.READY, PrintStatus.SENT)
  return withoutTimes().copy(status = PrintStatus.SENT, statusSource = StatusSource.DESKTOP, progress = null, message = null, sentAtEpochMillis = now)
}

/** Moved to another machine, or to a printer with none. For another printer it has to be sliced again. */
fun JobPrint.movedTo(target: PrintTarget): JobPrint {
  requireStatus("cannot be moved", PrintStatus.SLICING, PrintStatus.READY, PrintStatus.FAILED)
  val moved = copy(printerId = target.printerId, printerName = target.printerName, machineId = target.machineId, machineName = target.machineName)
  return if (target.printerId == printerId) moved else moved.toSlice()
}

/** What a person says it is, which is always allowed. The times follow, as far as they can be known. */
fun JobPrint.setByHand(to: PrintStatus, message: String?, now: Long): JobPrint {
  val timed = when (to) {
    PrintStatus.SLICING, PrintStatus.FAILED -> withoutTimes().copy(slice = null)
    PrintStatus.READY -> withoutTimes()
    PrintStatus.SENT -> if (status == to) this else withoutTimes().copy(sentAtEpochMillis = now)
    PrintStatus.PRINTING -> copy(startedAtEpochMillis = startedAtEpochMillis ?: now, finishedAtEpochMillis = null)
    PrintStatus.DONE, PrintStatus.ATTENTION, PrintStatus.CANCELLED -> copy(finishedAtEpochMillis = finishedAtEpochMillis ?: now)
  }
  return timed.copy(status = to, statusSource = StatusSource.MANUAL, progress = null, message = message)
}

/** What a print is sliced for and, when one was chosen, the machine it goes to. */
class PrintTarget(val printerId: String, val printerName: String, val machineId: String?, val machineName: String?)

private fun JobPrint.toSlice() =
  withoutTimes().copy(status = PrintStatus.SLICING, statusSource = StatusSource.DESKTOP, progress = null, message = null, slice = null)

private fun JobPrint.withoutTimes() = copy(sentAtEpochMillis = null, startedAtEpochMillis = null, finishedAtEpochMillis = null)

private fun JobPrint.requireStatus(otherwise: String, vararg allowed: PrintStatus) {
  if (status !in allowed) throw PrintNotReadyException("print $code $otherwise: its status is ${status.name.lowercase()}")
}
