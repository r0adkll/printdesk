package app.printdesk.desktop.app.screens

import androidx.compose.ui.graphics.Color
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.status.PrinterActivity
import app.printdesk.status.PrinterState
import app.printdesk.status.Tray
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// How a machine and what it has loaded are put in words, the same on every screen that shows one.

/** An AMS unit's name, counted from 1 as people do. An AMS HT holds one spool and is numbered from 128 by the printer. */
internal fun amsName(unit: Int): String = if (unit >= 128) "AMS HT ${unit - 127}" else "AMS ${unit + 1}"

/** Where a spool is. */
internal fun Tray.place(): String {
  val ams = unit ?: return "external spool"
  return if (ams >= 128) amsName(ams) else "${amsName(ams)}, slot ${position + 1}"
}

internal fun PrinterState.words(): String {
  val percent = progressPercent?.let { " $it%" }.orEmpty()
  val left = remainingMinutes?.let { ", $it min left" }.orEmpty()
  return when (activity) {
    PrinterActivity.IDLE -> "Idle"
    PrinterActivity.PREPARING -> "Preparing to print"
    PrinterActivity.PRINTING -> "Printing$percent$left"
    PrinterActivity.PAUSED -> "Paused" + (if (percent.isEmpty()) "" else " at$percent") + left
    PrinterActivity.FINISHED -> "Idle, last print finished"
    PrinterActivity.FAILED -> "Idle, last print failed"
    PrinterActivity.OTHER, null -> activityName?.let { "State: $it" } ?: "State not given"
  }
}

/** The state in the fewest words, for a line that names several machines. */
internal fun PrinterState.fewWords(): String {
  val percent = progressPercent?.let { " $it%" }.orEmpty()
  return when (activity) {
    PrinterActivity.IDLE, PrinterActivity.FINISHED, PrinterActivity.FAILED -> "idle"
    PrinterActivity.PREPARING -> "preparing"
    PrinterActivity.PRINTING -> "printing$percent"
    PrinterActivity.PAUSED -> "paused" + if (percent.isEmpty()) "" else " at$percent"
    PrinterActivity.OTHER, null -> "state not known"
  }
}

/** The dot beside a machine: free, at work, wanting someone, or not known. */
internal fun PrinterState.dot(): Color = when (activity) {
  PrinterActivity.IDLE, PrinterActivity.FINISHED, PrinterActivity.FAILED -> Ink.ok
  PrinterActivity.PREPARING, PrinterActivity.PRINTING -> Ink.accent
  PrinterActivity.PAUSED -> Ink.warn
  PrinterActivity.OTHER, null -> Ink.subtle
}

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
internal fun timeOf(epochMillis: Long): String = CLOCK.format(Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()))
