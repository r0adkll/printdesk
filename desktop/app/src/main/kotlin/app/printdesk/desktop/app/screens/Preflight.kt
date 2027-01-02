package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.printdesk.desktop.MachineLook
import app.printdesk.desktop.MachineLooks
import app.printdesk.engine.SlicedJob
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tick
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.desktop.best
import app.printdesk.desktop.isBusy
import app.printdesk.model.plateWords
import app.printdesk.status.FilamentFit
import app.printdesk.status.MachineStatus
import app.printdesk.status.Tray
import app.printdesk.status.loadedUnits
import app.printdesk.status.place
import kotlinx.coroutines.CancellationException

/**
 * The check before a job is handed to the printer app (D23, D90): what has to be loaded, each to be
 * ticked by the person. What [look] finds loaded is shown beside it and only informs: it ticks
 * nothing and holds nothing back (D97). The ticks go with the dialog. The machine the print is for is
 * the one shown, when it has one. What the server [told] of a machine since it was read takes the
 * place of that, so that a spool put in now is seen now; while it is [live] no time is said.
 */
@Composable
internal fun PreflightDialog(job: SlicedJob, driverName: String, look: suspend (SlicedJob) -> MachineLooks?, machineId: String? = null, machineName: String? = null, told: (String, MachineStatus?) -> MachineStatus? = { _, _ -> null }, live: Boolean = false, onSend: () -> Unit, onClose: () -> Unit) {
  val filaments = job.toLoad()
  var loaded by remember(job) { mutableStateOf(emptySet<Int>()) }
  val ready = filaments.all { it.first.position in loaded }

  var printer by remember(job) { mutableStateOf<OnPrinter>(OnPrinter.Unread(null)) }
  var reading by remember(job) { mutableStateOf(true) }
  var asked by remember(job) { mutableIntStateOf(0) }
  // Settled once a machine has been read, so that reading again never swaps the one being looked at.
  var chosen by remember(job) { mutableStateOf<String?>(null) }
  LaunchedEffect(job, asked) {
    reading = true
    try {
      val found = look(job)
      if (chosen == null) chosen = machineId?.takeIf { id -> found?.machines.orEmpty().any { it.status.machineId == id } } ?: found?.machines?.best()?.status?.takeIf { it.state != null }?.machineId
      printer = if (found == null) OnPrinter.Unsupported else OnPrinter.Read(found)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val why = e.message ?: "the server did not answer"
      printer = (printer as? OnPrinter.Read)?.copy(problem = why) ?: OnPrinter.Unread(why)
    }
    reading = false
  }
  val shown = (printer as? OnPrinter.Read)?.let { read -> read.found.machines.map { look -> told(look.status.machineId, look.status)?.takeIf { it != look.status }?.let(read.found.needs::look) ?: look } }
  val machine = shown?.let { all -> all.firstOrNull { it.status.machineId == chosen } ?: all.best() }
  // Before the first answer the rows keep room for it, so that they do not move under the pointer.
  val waiting = reading && printer is OnPrinter.Unread

  Dialog(onDismissRequest = onClose) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.width(560.dp).heightIn(max = 660.dp).clip(shape).background(Ink.ground).border(1.dp, Ink.border, shape)) {
      Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
        Text("Before you send ${plateWords(job.job.jobName, job.job.parts)}", Modifier.weight(1f), style = Type.heading, maxLines = 1)
        Button("Close", onClose)
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.border))
      // Many filaments or long warnings scroll; the buttons below stay in reach.
      Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Text("Sliced for ${job.job.printer.name} · ${duration(job.printSeconds)} · ${grams(job.grams.sum())}")
        job.job.parts?.let { Text(it.about) }
        MachineArea(job.job.printer.name, printer, shown.orEmpty(), machine, reading, live, onChoose = { chosen = it }, onRefresh = { asked++ })
        machine?.status?.state?.let(::loadedUnits)?.ifEmpty { null }?.let { units ->
          val fits = machine.fits.mapNotNull { (position, fit) -> (fit as? FilamentFit.Match)?.let { it.tray.place to position } }
          AmsPicture(units, usedBy = { place -> fits.filter { it.first == place }.map { it.second } })
        }
        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
          Text("TICK EACH FILAMENT ONCE IT IS LOADED", style = Type.label)
          for ((filament, weight) in filaments) {
            val on = filament.position in loaded
            val fit = machine?.fits?.get(filament.position)
            Row(
              Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).background(if (on) Ink.accent.copy(alpha = 0.07f) else Color.Transparent)
                .clickable(role = Role.Checkbox) { loaded = if (on) loaded - filament.position else loaded + filament.position }
                .semantics(mergeDescendants = true) { selected = on; contentDescription = (if (on) "Loaded: " else "Not loaded: ") + "${filament.position}, ${filament.color.name}"; if (fit != null) stateDescription = "On the printer: ${fit.words()}" }
                .padding(horizontal = 10.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s),
            ) {
              Tick(on)
              Text("${filament.position}", Modifier.width(18.dp), style = Type.mono.copy(color = Ink.muted), maxLines = 1)
              Swatch(filament.color.hex)
              Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                  Text(filament.color.name, maxLines = 1)
                  Text("${filament.material} · ${filament.slot}", Modifier.weight(1f), style = Type.muted, maxLines = 1)
                }
                if (fit != null) FitLine(fit) else if (waiting) Text("…", style = Type.muted)
              }
              Text(grams(weight), style = Type.mono.copy(color = Ink.muted), maxLines = 1)
            }
          }
        }
        val warnings = job.job.warnings + if (job.rearranged) listOf("Parts were placed again to fit this printer.") else emptyList()
        for (warning in warnings) Text(warning, style = Type.body.copy(color = Ink.warn))
        Text(if (machineName != null) "This print is for $machineName. Choose it in $driverName." else "Which printer it goes to is chosen in $driverName.", style = Type.muted)
        Text("$driverName also asks which tray each filament comes from.", style = Type.muted)
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.border))
      Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Button("Tick all", { loaded = filaments.map { it.first.position }.toSet() }, enabled = !ready)
        Box(Modifier.weight(1f))
        Button("Cancel", onClose)
        Button("Open in $driverName", onSend, kind = ButtonKind.Primary, enabled = ready)
      }
    }
  }
}

/** What is known of the machines of the job's printer. */
private sealed interface OnPrinter {
  /** Nothing yet; [problem] is why the last try failed, or null before the first answer. */
  data class Unread(val problem: String?) : OnPrinter
  /** The server is from before machines. */
  data object Unsupported : OnPrinter
  /** [problem] is why reading again failed; [found] is then from before. */
  data class Read(val found: MachineLooks, val problem: String? = null) : OnPrinter
}

/** The chosen machine's state, with a choice when the printer has several. */
@Composable
private fun MachineArea(printerName: String, printer: OnPrinter, machines: List<MachineLook>, machine: MachineLook?, reading: Boolean, live: Boolean, onChoose: (String) -> Unit, onRefresh: () -> Unit) {
  if (printer == OnPrinter.Unsupported) return
  if (printer is OnPrinter.Read && machine == null) {
    Text("No machine is set up for $printerName; add one under Machines to see what is loaded.", style = Type.muted)
    return
  }
  Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Text("ON THE PRINTER", style = Type.label)
      Box(Modifier.weight(1f)) {
        when {
          machine == null -> Unit
          machines.size == 1 -> Text(machine.status.machineName, style = Type.heading, maxLines = 1)
          // Long names scroll sideways rather than push the button out.
          else -> Row(Modifier.horizontalScroll(rememberScrollState())) { Segments(machines.map { it.status.machineId to it.status.machineName }, machine.status.machineId, onChoose) }
        }
      }
      Button(if (reading) "Reading…" else "Refresh", onRefresh, enabled = !reading)
    }
    val problem = when (printer) { is OnPrinter.Unread -> printer.problem; is OnPrinter.Read -> printer.problem; OnPrinter.Unsupported -> null }
    if (machine != null) {
      val at = timeOf(machine.status.readAtEpochMillis)
      val state = machine.status.state
      if (state == null) {
        Notice(listOf(machine.status.problem?.message ?: "This machine could not be read.", "Tried at $at."), Tone.Warning)
      } else {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
          Text("${state.words()} · ${if (live) "live" else "read at $at"}", Modifier.weight(1f, fill = false), style = Type.muted, maxLines = 1)
          if (state.isBusy) Text("This machine is printing now.", style = Type.body.copy(color = Ink.warn), maxLines = 1)
        }
      }
      if (problem != null) Text("It could not be read again: $problem", style = Type.muted)
    } else {
      Text(if (problem == null) "Reading what is loaded…" else "What is loaded could not be read: $problem", style = Type.muted)
    }
  }
}

/** How one filament compares with what the machine has loaded. */
@Composable
private fun FitLine(fit: FilamentFit) {
  val other = (fit as? FilamentFit.SameMaterialOtherColor)?.trays?.firstOrNull()
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    val color = when (fit) {
      is FilamentFit.Match -> Ink.ok
      is FilamentFit.SameMaterialOtherColor, FilamentFit.NotFound -> Ink.warn
      FilamentFit.Unknown -> Ink.muted
    }
    Text(if (other != null) OTHER_COLOR else fit.words(), style = Type.body.copy(color = color), maxLines = 1)
    if (other != null) {
      Swatch(other.colorHex.orEmpty())
      Text(other.colorAndPlace(), Modifier.weight(1f), style = Type.muted, maxLines = 1)
    }
  }
}

private const val OTHER_COLOR = "Same material, different color"

private fun FilamentFit.words(): String = when (this) {
  is FilamentFit.Match -> "Loaded · ${tray.place()}"
  is FilamentFit.SameMaterialOtherColor -> OTHER_COLOR + trays.firstOrNull()?.let { ": ${it.colorAndPlace()}" }.orEmpty()
  FilamentFit.NotFound -> "Not loaded"
  FilamentFit.Unknown -> "Can't tell"
}

private fun Tray.colorAndPlace() = "${colorHex ?: "color not given"} · ${place()}"
