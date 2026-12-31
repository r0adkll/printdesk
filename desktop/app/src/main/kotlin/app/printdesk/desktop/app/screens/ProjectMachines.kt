package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Type
import app.printdesk.model.Printer
import app.printdesk.model.ResolvedJob
import app.printdesk.status.Machine

// Which machines a run could print on, wherever the project page names a printer (D98).

private const val NO_MACHINE = "no machine set up"

/** The most characters of a printer and its machines that go on one line of the picker's list. */
private const val MENU_LINE = 32

/** The printer a job is for: the one chosen for it, or the server's pick. */
internal fun ProjectScreen.State.printerOf(job: ResolvedJob): Printer? =
  printers[job.name]?.let { id -> setup?.printers?.firstOrNull { it.id == id } } ?: job.printer

/** Null when it is not known which machines there are. */
private fun ProjectScreen.State.machinesOf(printer: Printer): List<Machine>? = machines?.machines?.filter { it.printerId == printer.id }

/** What the picker's list says after a printer's name. */
internal fun ProjectScreen.State.machinesInMenu(printer: Printer): String? {
  val names = machinesOf(printer)?.map { it.name } ?: return null
  val all = names.joinToString(", ")
  return when {
    names.isEmpty() -> NO_MACHINE
    printer.name.length + 3 + all.length <= MENU_LINE -> all
    else -> count(names.size, "machine")
  }
}

/** Under a job's printer: its machines by name, or how many when the names do not fit. */
@Composable
internal fun MachineNames(state: ProjectScreen.State, printer: Printer?) {
  val names = printer?.let { state.machinesOf(it) }?.map { it.name } ?: return
  if (names.isEmpty()) {
    Text(NO_MACHINE, style = Type.label.copy(color = Ink.subtle), maxLines = 1)
    return
  }
  val measurer = rememberTextMeasurer()
  BoxWithConstraints {
    val all = names.joinToString(", ")
    val fits = names.size == 1 || measurer.measure(all, Type.label, maxLines = 1).size.width <= constraints.maxWidth
    Text(if (fits) all else count(names.size, "machine"), style = Type.label, maxLines = 1)
  }
}

/** Under the jobs: the machines of each printer the run uses, and what each is doing. It only informs. */
@Composable
internal fun RunMachines(state: ProjectScreen.State) {
  val machines = state.machines ?: return
  val using = state.resolution?.jobs.orEmpty().mapNotNull { state.printerOf(it) }.distinctBy { it.id }
  if (using.isEmpty()) return
  val area = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s)
  Divider()
  if (using.all { state.machinesOf(it).isNullOrEmpty() }) {
    Row(area, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Text("No machine set up yet. Add one under Machines.", Modifier.weight(1f), style = Type.muted)
      Button("Open Machines", { state.eventSink(ProjectScreen.Event.OpenMachines) })
    }
    return
  }
  val readings = using.mapNotNull { state.readings[it.id] }
  Row(area, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
    Column(Modifier.weight(1f).heightIn(max = 120.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
      // The oldest, so that nothing on these lines is older than it says.
      val at = readings.flatMap { it.statuses.orEmpty() }.minOfOrNull { it.readAtEpochMillis }
      Text("MACHINES" + at?.let { " · read at ${timeOf(it)}" }.orEmpty(), style = Type.label)
      for (printer in using) PrinterLine(printer, state.machinesOf(printer).orEmpty(), state.readings[printer.id])
      machines.statusUnavailable?.let { Text(it, style = Type.muted) }
    }
    if (machines.statusUnavailable == null) {
      val reading = readings.any { it.reading }
      Button(if (reading) "Reading…" else "Refresh", { state.eventSink(ProjectScreen.Event.ReadMachines) }, enabled = !reading)
    }
  }
}

@Composable
private fun PrinterLine(printer: Printer, machines: List<Machine>, reading: ProjectScreen.PrinterReading?) {
  FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(printer.name, style = Type.body, maxLines = 1)
    if (machines.isEmpty()) Text(NO_MACHINE, style = Type.body.copy(color = Ink.subtle), maxLines = 1)
    for (machine in machines) {
      val status = reading?.statuses?.firstOrNull { it.machineId == machine.id }
      val state = status?.state
      val (words, color) = when {
        state != null -> state.fewWords() to state.dot()
        status != null || reading?.problem != null -> "could not be read" to Ink.warn
        // Awaited: the name is there, and the state joins it.
        reading?.reading == true -> null to Ink.subtle
        else -> "not read yet" to Ink.subtle
      }
      Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Dot(color)
        Text(machine.name, Modifier.weight(1f, fill = false), maxLines = 1)
        if (words != null) Text(words, style = if (color == Ink.warn) Type.body.copy(color = Ink.warn) else Type.muted, maxLines = 1)
      }
    }
    reading?.problem?.let { Text(it, style = Type.muted) }
  }
}

@Composable
internal fun Dot(color: Color) = Box(Modifier.size(7.dp).clip(CircleShape).background(color))
