package app.printdesk.server

import app.printdesk.model.JobPrint
import app.printdesk.model.PrintSlice
import app.printdesk.model.PrintStatus
import app.printdesk.model.SliceOn
import app.printdesk.model.StatusSource

/** A print is not at a point where that can happen to it, perhaps since someone else changed it. The message says so. */
class PrintNotReadyException(message: String) : Exception(message)

/*
 * Every way a print's status changes at a client's request (D105), as plain functions from the print as
 * it was to the print as it will be. Nothing else decides what may follow what.
 */

/**
 * It was sliced for [printerId], [on] the server or a desktop. A desktop's is taken also when the print
 * was the server's to slice: that is an app from before there was a choice (D115), and what it made is good.
 */
fun JobPrint.sliced(printerId: String, result: PrintSlice, on: SliceOn = SliceOn.DESKTOP): JobPrint {
  requireSlicingFor(printerId, on)
  return copy(status = PrintStatus.READY, statusSource = StatusSource.DESKTOP, message = null, slice = result, sliceOn = on, tooLight = false)
}

/** It could not be sliced for [printerId], or only to something [tooLight] to be right. */
fun JobPrint.sliceFailed(printerId: String, reason: String, on: SliceOn = SliceOn.DESKTOP, tooLight: Boolean = false): JobPrint {
  requireSlicingFor(printerId, on)
  return copy(status = PrintStatus.FAILED, statusSource = StatusSource.DESKTOP, message = reason, sliceOn = on, tooLight = tooLight)
}

private fun JobPrint.requireSlicingFor(printerId: String, on: SliceOn) {
  requireStatus("is not waiting to be sliced", PrintStatus.SLICING)
  if (on == SliceOn.SERVER && sliceOn != on) throw PrintNotReadyException("print $code is being sliced on a computer now")
  // A slice started before the print was moved would otherwise be sent to a printer it is not for.
  if (printerId != this.printerId) throw PrintNotReadyException("print $code is now for $printerName, so a slice for another printer is of no use to it")
}

/** Has it sliced [on] the server or a desktop, anew or for the first time. One that is waiting to be sliced can only change hands. */
fun JobPrint.sliceAgain(on: SliceOn = SliceOn.DESKTOP): JobPrint {
  if (status != PrintStatus.SLICING || on == sliceOn) requireStatus("cannot be sliced again", PrintStatus.READY, PrintStatus.FAILED, PrintStatus.DONE, PrintStatus.CANCELLED)
  return toSlice().copy(sliceOn = on)
}

/** Handed over to be printed, for the first time or again. */
fun JobPrint.sent(now: Long): JobPrint {
  requireStatus("cannot be sent", PrintStatus.READY, PrintStatus.SENT)
  return withoutTimes().copy(status = PrintStatus.SENT, statusSource = StatusSource.DESKTOP, progress = null, message = null, sentAtEpochMillis = now)
}

/** Moved to another machine, or to a printer with none. For another printer it has to be sliced again. */
fun JobPrint.movedTo(target: PrintTarget): JobPrint {
  requireStatus("cannot be moved", PrintStatus.SLICING, PrintStatus.READY, PrintStatus.FAILED)
  val moved = copy(
    printerId = target.printerId, printerName = target.printerName, machineId = target.machineId, machineName = target.machineName,
    // Why it was not sent to the one before (D116) says nothing about this one.
    message = message.takeIf { status != PrintStatus.READY || target.machineId == machineId },
  )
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
  return timed.copy(status = to, statusSource = StatusSource.MANUAL, progress = null, message = message, tooLight = false)
}

/** What a print is sliced for and, when one was chosen, the machine it goes to. */
class PrintTarget(val printerId: String, val printerName: String, val machineId: String?, val machineName: String?)

private fun JobPrint.toSlice() =
  withoutTimes().copy(status = PrintStatus.SLICING, statusSource = StatusSource.DESKTOP, progress = null, message = null, slice = null, tooLight = false)

/**
 * The server sent it to its machine, which took it (D116). By then it can have been seen printing
 * already. Null when it is past that, by someone's word.
 */
fun JobPrint.sentOverLan(now: Long): JobPrint? = when {
  status == PrintStatus.READY -> sent(now).copy(sentOverLan = true)
  statusSource == StatusSource.MACHINE && !sentOverLan -> copy(sentAtEpochMillis = now, sentOverLan = true)
  else -> null
}

/** Why it was not sent, for a print that is still there to be sent. */
fun JobPrint.notSent(reason: String?): JobPrint? = if (status == PrintStatus.READY && message != reason) copy(message = reason) else null

private fun JobPrint.withoutTimes() = copy(sentOverLan = false, sentAtEpochMillis = null, startedAtEpochMillis = null, finishedAtEpochMillis = null)

private fun JobPrint.requireStatus(otherwise: String, vararg allowed: PrintStatus) {
  if (status !in allowed) throw PrintNotReadyException("print $code $otherwise: its status is ${status.name.lowercase()}")
}
