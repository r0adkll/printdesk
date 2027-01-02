package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Icons
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.PickBox
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tick
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.model.JobPrint
import app.printdesk.model.LanSendStage
import app.printdesk.model.PrintJob
import app.printdesk.status.FilamentTray
import app.printdesk.status.LanReadiness
import app.printdesk.status.LanSendPlan
import app.printdesk.status.LanSending
import app.printdesk.status.Machine
import app.printdesk.status.PlannedFilament
import app.printdesk.status.SendOverLan
import app.printdesk.status.TrayOption
import app.printdesk.status.TrayPlace
import kotlinx.coroutines.CancellationException

// Sending a print from the server (D118): switching it on for a machine, the check before, and how far it is.
// `web/src/components/serverSend.tsx` says the same.

/** On a machine's card, where that is on. */
@Composable
internal fun SendsBadge() {
  val shape = RoundedCornerShape(5.dp)
  Text("Sends from server", Modifier.clip(shape).border(1.dp, Ink.border, shape).padding(horizontal = 6.dp, vertical = 1.dp), style = Type.label, maxLines = 1)
}

/** Whether the server sends prints to a machine, and what the machine says to that. Switching it on explains first what it takes. */
@Composable
internal fun SendSwitch(machine: Machine, sending: LanSending, busy: Boolean, onSwitch: (Boolean) -> Unit) {
  var explaining by remember { mutableStateOf(false) }
  if (explaining) SwitchOnDialog(machine, sending, onConfirm = { explaining = false; onSwitch(true) }, onClose = { explaining = false })
  val on = sending.enabled
  Row(
    Modifier.fillMaxWidth().alpha(if (busy) 0.45f else 1f).clip(RoundedCornerShape(7.dp))
      .toggleable(on, enabled = !busy, role = Role.Switch) { if (it) explaining = true else onSwitch(false) }
      .semantics { contentDescription = "Send from the server to ${machine.name}" }.padding(vertical = Space.xs),
    horizontalArrangement = Arrangement.spacedBy(Space.s),
  ) {
    Tick(on)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text("Send from the server")
      when {
        on -> Readiness(sending)
        sending.offSinceMachineChanged -> Text(SWITCHED_OFF, style = Type.body.copy(color = Ink.warn))
        else -> Text("Off. Prints for it are sent from the desktop app.", style = Type.muted)
      }
    }
  }
}

private const val SWITCHED_OFF = "The server switched this off, because the machine's serial number or certificate changed. Switch it on again if this is still the printer you want prints sent to."

@Composable
private fun Readiness(sending: LanSending) {
  val (words, color) = when (sending.readiness) {
    LanReadiness.ACCEPTS -> "Accepts prints" to Ink.ok
    LanReadiness.REFUSES -> "Refuses prints" to Ink.warn
    LanReadiness.UNKNOWN -> "Can't tell whether it accepts prints" to Ink.muted
  }
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    when (sending.readiness) {
      LanReadiness.ACCEPTS -> Glyph(Icons.check, color)
      LanReadiness.REFUSES -> Glyph(Icons.alert, color)
      LanReadiness.UNKNOWN -> Ring(color)
    }
    Text(words, style = Type.body.copy(color = color), maxLines = 1)
  }
  Text(sending.explanation, style = Type.muted)
}

@Composable
internal fun Panel(title: String, width: Int, onClose: () -> Unit, tallest: Int = 600, buttons: @Composable RowScope.() -> Unit, content: @Composable () -> Unit) {
  // By itself a dialog is never wider than 580.
  Dialog(onDismissRequest = onClose, DialogProperties(usePlatformDefaultWidth = width <= 620)) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.width(width.dp).heightIn(max = tallest.dp).clip(shape).background(Ink.ground).border(1.dp, Ink.border, shape)) {
      Text(title, Modifier.padding(horizontal = Space.l, vertical = Space.m), style = Type.heading, maxLines = 1)
      Divider()
      Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)) { content() }
      Divider()
      Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) { buttons() }
    }
  }
}

/** What it takes and what it costs, from `docs/LAN-SENDING.md`. */
@Composable
private fun SwitchOnDialog(machine: Machine, sending: LanSending, onConfirm: () -> Unit, onClose: () -> Unit) = Panel(
  "Send prints to ${machine.name} from the server?", 600, onClose,
  buttons = {
    Box(Modifier.weight(1f))
    Button("Cancel", onClose)
    Button("Switch on", onConfirm, kind = ButtonKind.Primary)
  },
) {
  Text("The server then puts a print's file on this printer over your network and starts it, without Bambu Connect. Every print is still started by a person, after a check.")
  Points("THE PRINTER NEEDS DEVELOPER MODE", "In the printer's own settings, switch on LAN Only Mode and then Developer Mode. Without it the printer refuses prints from Printdesk.")
  Points("IT ALSO NEEDS A PLACE FOR THE FILES", "A USB drive plugged into a P2S, or the SD card in a P1S. A P2S's built-in storage cannot be reached this way.")
  Points(
    "WHAT THAT TURNS OFF FOR THIS PRINTER",
    "The Handy app, and watching or controlling the printer from away.",
    "Bambu's cloud: cloud printing, print history, notifications and updates over the internet.",
    "Sending through Bambu Connect.",
  )
  Text("Anyone on your network who has the printer's access code can then control it.", style = Type.body.copy(color = Ink.warn))
  Points("WHAT THE SERVER DOES", "Uploads the file, starts the print, and deletes the file again if the print did not start. Files of prints that began stay on the printer.")
  Points("WHAT IT NEVER DOES", "Pause or stop a print, change the printer's settings, update it, or use Bambu's cloud. To stop a print, use the printer's own screen.")
  Text("It has worked on one P2S so far, and no P1S has been tried yet. Stand at the printer for the first print.", style = Type.muted)
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text("${machine.name.uppercase()} NOW", style = Type.label)
    Readiness(sending)
  }
}

@Composable
private fun Points(title: String, vararg points: String) = Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
  Text(title, style = Type.label)
  for (point in points) Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    if (points.size > 1) Text("•", style = Type.muted)
    Text(point)
  }
}

/** How far the server is with sending a print. */
@Composable
internal fun SendingNote(print: JobPrint, modifier: Modifier = Modifier) {
  val machine = print.machineName ?: "the machine"
  val progress = print.lanSend
  Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(
      when (progress?.stage) {
        null -> "Asking the server to send it"
        LanSendStage.UPLOADING -> "Uploading to $machine · ${progress.percent}%"
        LanSendStage.STARTING -> "Starting · waiting for $machine to begin"
      },
      style = Type.muted, maxLines = 1,
    )
    if (progress?.stage == LanSendStage.UPLOADING) Progress(progress.percent)
  }
}

/**
 * The check before the server sends a print: what the server would do, with a tray for each filament
 * that can be changed. The server says what speaks against it, and looks at all of it again itself.
 */
@Composable
internal fun ServerSendDialog(services: Services, job: PrintJob, print: JobPrint, onConnect: () -> Unit, onClose: () -> Unit) {
  val jobs = services.jobs
  val machine = print.machineName ?: print.printerName
  val status = print.machineId?.let(services.watch::status)
  val state = status?.state
  var picked by remember { mutableStateOf(emptyMap<Int, TrayPlace>()) }
  var levelBed by remember { mutableStateOf(true) }
  var timelapse by remember { mutableStateOf(false) }
  var clear by remember { mutableStateOf(false) }
  var asked by remember { mutableIntStateOf(0) }
  // With what was picked when it was asked for, so that nothing is sent by a plan for other trays.
  var answer by remember { mutableStateOf<Pair<Map<Int, TrayPlace>, LanSendPlan>?>(null) }
  var problem by remember { mutableStateOf<String?>(null) }
  var reading by remember { mutableStateOf(true) }
  val refusal = jobs.notBegun(print)
  // Asked again when what is loaded or what the machine is doing changes, and not for its temperatures.
  LaunchedEffect(picked, asked, refusal, status == null, status?.problem?.kind, state?.activity, state?.amsUnits?.map { it.trays }, state?.externalSpools) {
    reading = true
    try {
      answer = picked to jobs.checkSend(job, print, SendOverLan(picked.trays()))
      problem = null
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      answer = null
      problem = "The server could not check this print: ${e.message ?: "it did not answer"}"
    }
    reading = false
  }
  val plan = answer?.second
  val asking = jobs.askingToSend == print.id
  val ready = plan?.canSend == true && answer?.first == picked && clear && !asking
  Panel(
    "Before you send ${job.nameOf(print)}", 620, onClose,
    buttons = {
      Button("Use ${services.driver.name} instead", onConnect, enabled = !asking)
      Box(Modifier.weight(1f))
      Button("Cancel", onClose)
      Button(if (asking) "Sending…" else "Send to $machine", { jobs.sendFromServer(job, print, SendOverLan(picked.trays(), levelBed, timelapse)) }, kind = ButtonKind.Primary, enabled = ready)
    },
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(machine, style = Type.heading, maxLines = 1)
        Text(state?.let { "${it.words()} · ${if (services.live.isUp) "live" else "read at ${timeOf(status.readAtEpochMillis)}"}" } ?: status?.problem?.kind?.words() ?: "It has not said how it is yet.", style = Type.muted, maxLines = 1)
      }
      Button(if (reading) "Checking…" else "Check again", { asked++ }, enabled = !reading && !asking)
    }
    Text(listOfNotNull(print.plateName, "sliced for ${print.printerName}", print.slice?.let { duration(it.seconds) }, print.slice?.let { grams(it.grams) }).joinToString(" · "))
    print.parts?.let { Text(it.about) }
    // Most often the plan says the same by now.
    refusal?.takeIf { it != plan?.problems?.joinToString(" ") }?.let { Notice(listOf(it), Tone.Bad) }
    problem?.let { Notice(listOf(it), Tone.Bad) }
    plan?.problems?.ifEmpty { null }?.let { Notice(it, Tone.Warning) }
    if (plan == null && problem == null) Text("Asking the server which trays it would use…", style = Type.muted)
    if (plan != null && plan.filaments.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
      Row {
        Text("THE PRINT NEEDS", Modifier.weight(1f), style = Type.label)
        Text("TAKEN FROM", Modifier.width(TRAY_WIDTH), style = Type.label)
      }
      for (filament in plan.filaments) NeededRow(job, filament, enabled = !asking) { picked = picked + (filament.number to it) }
    }
    plan?.warnings?.filter { said -> plan.filaments.none { it.chosen?.warning == said } }?.forEach { Text(it, style = Type.body.copy(color = Ink.warn)) }
    Column {
      Choice("Level the bed first", levelBed, !asking) { levelBed = it }
      Choice("Record a timelapse", timelapse, !asking) { timelapse = it }
    }
    Divider()
    Choice("The plate on $machine is clear. Printing starts as soon as the file is there.", clear, !asking) { clear = it }
  }
}

private val TRAY_WIDTH = 270.dp

private fun Map<Int, TrayPlace>.trays() = map { (filament, tray) -> FilamentTray(filament, tray.unit, tray.position) }

private val PlannedFilament.chosen: TrayOption? get() = options.firstOrNull { it.tray == tray }

@Composable
private fun Choice(label: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) = Row(
  Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).toggleable(on, enabled = enabled, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 5.dp),
  verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s),
) {
  Tick(on)
  Text(label)
}

/** A filament, and the tray it is taken from. */
@Composable
private fun NeededRow(job: PrintJob, filament: PlannedFilament, enabled: Boolean, onPick: (TrayPlace) -> Unit) {
  // The sliced file knows a shade only by its number. The job has the name.
  val name = job.slots.firstOrNull { it.hex.equals(filament.colorHex, ignoreCase = true) }?.colorName ?: filament.colorHex
  Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      Swatch(filament.colorHex)
      Text(name, maxLines = 1)
      Text("${filament.materialType} · filament ${filament.number}", Modifier.weight(1f), style = Type.muted, maxLines = 1)
      PickBox(
        "Tray for $name", filament.options, filament.chosen, { onPick(it.tray) }, Modifier.width(TRAY_WIDTH), enabled = enabled && filament.options.isNotEmpty(),
        allowed = { it.canUse }, item = { TrayLine(it, full = true) },
      ) { filament.chosen?.let { TrayLine(it, full = false) } ?: Text(if (filament.options.isEmpty()) "No trays known" else "Choose a tray", style = Type.body.copy(color = Ink.warn), maxLines = 1) }
    }
    filament.chosen?.warning?.let { Text(it, style = Type.body.copy(color = Ink.warn)) }
  }
}

@Composable
private fun TrayLine(option: TrayOption, full: Boolean) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
  if (option.isEmpty) Ring(Ink.subtle) else Swatch(option.colorHex.orEmpty())
  Text(option.name.replaceFirstChar(Char::uppercase), maxLines = 1)
  Text(option.says() + if (full && option.warning != null && option.material != null) " · another color" else "", Modifier.weight(1f), style = Type.muted, maxLines = 1)
}

private fun TrayOption.says() = if (isEmpty) "Empty" else material ?: "Not known what it holds"
