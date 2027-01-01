package app.printdesk.desktop.app.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Type
import app.printdesk.model.Printer
import app.printdesk.model.ResolvedJob
import app.printdesk.status.Machine
import app.printdesk.status.PrinterActivity

// Which machines a run could print on, and what each is doing, wherever the project page names a printer (D98, D99).

/** The most characters of a printer and its machines that go on one line of the picker's list. */
private const val MENU_LINE = 32

/** The printer a job is for: the one chosen for it, or the server's pick. */
internal fun ProjectScreen.State.printerOf(job: ResolvedJob): Printer? =
  printers[job.name]?.let { id -> setup?.printers?.firstOrNull { it.id == id } } ?: job.printer

/** Null when it is not known which machines there are. */
internal fun ProjectScreen.State.machinesOf(printer: Printer): List<Machine>? = machines?.machines?.filter { it.printerId == printer.id }

/** What the picker's list says after a printer's name. */
internal fun ProjectScreen.State.machinesInMenu(printer: Printer): String? {
  val names = machinesOf(printer)?.map { it.name } ?: return null
  val all = names.joinToString(", ")
  return when {
    names.isEmpty() -> "no machine set up"
    printer.name.length + 3 + all.length <= MENU_LINE -> all
    else -> count(names.size, "machine")
  }
}

/** The small mark before a printer or a machine. */
internal sealed interface Mark {
  data object Idle : Mark
  /** At work, [percent] of the way when that is known. */
  data class Busy(val percent: Int? = null, val paused: Boolean = false) : Mark
  data object Unread : Mark
  data object NoMachine : Mark
  /** It answered, but not with a state the app knows. */
  data object Unclear : Mark
}

/** What a machine last said: its mark and a few words. Null until it has said anything. */
private fun ProjectScreen.State.said(machine: Machine): Pair<Mark, String>? {
  val reading = readings[machine.printerId]
  val status = reading?.statuses?.firstOrNull { it.machineId == machine.id }
  val state = status?.state
  return when {
    state != null -> when (state.activity) {
      PrinterActivity.IDLE, PrinterActivity.FINISHED, PrinterActivity.FAILED -> Mark.Idle
      PrinterActivity.PREPARING, PrinterActivity.PRINTING -> Mark.Busy(state.progressPercent)
      PrinterActivity.PAUSED -> Mark.Busy(state.progressPercent, paused = true)
      PrinterActivity.OTHER, null -> Mark.Unclear
    } to state.fewWords()
    status != null || reading?.problem != null -> Mark.Unread to "could not be read"
    else -> null
  }
}

/** The best that is known of a printer's machines, or null when there is nothing to say of them yet. */
internal fun ProjectScreen.State.markOf(printer: Printer): Mark? {
  val machines = machinesOf(printer) ?: return null
  if (machines.isEmpty()) return Mark.NoMachine
  val marks = machines.map { said(it)?.first }
  val readable = marks.filter { it != Mark.Unread }
  return when {
    Mark.Idle in marks -> Mark.Idle
    readable.isEmpty() -> Mark.Unread
    readable.all { it is Mark.Busy } -> Mark.Busy()
    else -> null
  }
}

/** A printer's mark in words, for those who cannot see it. */
internal fun Mark.words(): String = when (this) {
  Mark.Idle -> "a machine is idle"
  is Mark.Busy -> "every machine is printing"
  Mark.Unread -> "no machine could be read"
  Mark.NoMachine -> "no machine set up"
  Mark.Unclear -> "state not known"
}

/** Under a job's printers: the chosen one's machines and what each is doing. It only informs. */
@Composable
internal fun MachineLine(state: ProjectScreen.State, printer: Printer, modifier: Modifier = Modifier) {
  val machines = state.machinesOf(printer) ?: return
  FlowRow(modifier.heightIn(min = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    if (machines.isEmpty()) MarkedWords(Mark.NoMachine) { Text("No machine set up", style = SMALL.copy(color = Ink.muted), maxLines = 1) }
    for (machine in machines) {
      val said = state.said(machine)
      val mark = said?.first
      val warn = mark == Mark.Unread || (mark as? Mark.Busy)?.paused == true
      MarkedWords(mark) {
        Text(machine.name, Modifier.weight(1f, fill = false), style = if (mark == Mark.Unread) SMALL.copy(color = Ink.warn) else SMALL, maxLines = 1)
        said?.let { (_, words) -> Text(words, style = SMALL.copy(color = if (warn) Ink.warn else Ink.muted), maxLines = 1) }
      }
    }
  }
}

private val SMALL = Type.body.copy(fontSize = Type.mono.fontSize)

@Composable
private fun MarkedWords(mark: Mark?, words: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
  Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    mark?.let { MarkShape(it) }
    words()
  }
}

/** A [mark] drawn. [onAccent] is for one on the accent's fill, which takes darker shades. */
@Composable
internal fun MarkShape(mark: Mark, onAccent: Boolean = false) {
  val idle = if (onAccent) Color(0xFF1F7A41) else Ink.ok
  val warn = if (onAccent) Color(0xFF8A5A00) else Ink.warn
  val none = if (onAccent) Color(0xFF4E5626) else Ink.subtle
  val done = if (mark is Mark.Busy && mark.paused) warn else if (onAccent) Ink.onAccent else Ink.text
  val rest = if (onAccent) Ink.onAccent.copy(alpha = 0.27f) else Color(0xFF454A54)
  val round = mark is Mark.Idle || mark is Mark.NoMachine || mark is Mark.Unclear
  Canvas(Modifier.size(if (round) 8.dp else 10.dp)) {
    when (mark) {
      Mark.Idle -> drawCircle(idle)
      Mark.Unclear -> drawCircle(none)
      is Mark.Busy -> {
        drawCircle(rest)
        drawArc(done, startAngle = -90f, sweepAngle = 3.6f * (mark.percent ?: 50).coerceIn(0, 100), useCenter = true)
      }
      Mark.Unread -> drawPath(
        Path().apply {
          moveTo(size.width / 2, 0f)
          lineTo(size.width, size.height)
          lineTo(0f, size.height)
          close()
        },
        warn,
      )
      Mark.NoMachine -> {
        val line = 1.5.dp.toPx()
        val radius = (size.minDimension - line) / 2
        // Six dashes around, whatever the screen's scale.
        val dash = (2 * Math.PI * radius / 12).toFloat()
        drawCircle(none, radius, style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))))
      }
    }
  }
}

@Composable
internal fun Dot(color: Color) = Box(Modifier.size(7.dp).clip(CircleShape).background(color))
