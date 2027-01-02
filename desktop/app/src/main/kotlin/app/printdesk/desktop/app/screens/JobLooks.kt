package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.SlicingHere
import app.printdesk.desktop.app.Target
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.PickMenu
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Type
import app.printdesk.desktop.code
import app.printdesk.desktop.fitOf
import app.printdesk.model.JobPrint
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintJobSlot
import app.printdesk.model.PrintStatus
import app.printdesk.model.SliceOn
import app.printdesk.model.PlateParts
import app.printdesk.model.nameOf
import app.printdesk.model.only
import app.printdesk.model.plateWords
import app.printdesk.status.FilamentFit
import app.printdesk.status.MachineStatus
import java.util.Locale

// How a job and its prints are put in words and shown, the same on every screen that has them (D107).

internal fun PrintStatus.words(progress: Int? = null): String = when (this) {
  PrintStatus.SLICING -> "Slicing"
  PrintStatus.READY -> "Ready"
  PrintStatus.SENT -> "Sent"
  PrintStatus.PRINTING -> "Printing" + progress?.let { " $it%" }.orEmpty()
  PrintStatus.DONE -> "Done"
  PrintStatus.FAILED -> "Failed"
  PrintStatus.ATTENTION -> "Needs attention"
  PrintStatus.CANCELLED -> "Cancelled"
}

private fun PrintStatus.color(): Color = when (this) {
  PrintStatus.READY -> Ink.accentText
  PrintStatus.DONE -> Ink.ok
  PrintStatus.FAILED -> Ink.danger
  PrintStatus.ATTENTION -> Ink.warn
  PrintStatus.PRINTING -> Ink.text
  PrintStatus.SLICING, PrintStatus.SENT, PrintStatus.CANCELLED -> Ink.muted
}

/** A status as a pill. With [onChoose] it opens a list of those a person can give it. */
@Composable
internal fun StatusPill(status: PrintStatus, progress: Int?, label: String, modifier: Modifier = Modifier, choices: List<PrintStatus> = emptyList(), sending: Boolean = false, onChoose: ((PrintStatus) -> Unit)? = null) {
  if (onChoose == null) return Pill(status, progress, modifier, menu = false, sending)
  var open by remember { mutableStateOf(false) }
  Box(modifier) {
    PickMenu(open, { open = it }, choices, status, onChoose, 180.dp, item = { Text(it.words(), maxLines = 1) }) {
      Pill(status, progress, Modifier.clip(PILL).clickable(role = Role.DropdownList) { open = !open }.semantics { contentDescription = label }, menu = true, sending)
    }
  }
}

private val PILL = RoundedCornerShape(50)

@Composable
private fun Pill(status: PrintStatus, progress: Int?, modifier: Modifier, menu: Boolean, sending: Boolean) {
  if (sending) return Pill("Sending", Ink.text, modifier, menu) { Ring(Ink.text) }
  val color = status.color()
  Pill(status.words(progress), color, modifier, menu) {
    when (status) {
      PrintStatus.PRINTING -> MarkShape(Mark.Busy(progress))
      // Nothing to see to yet: a ring in place of a dot.
      PrintStatus.SLICING, PrintStatus.SENT, PrintStatus.CANCELLED -> Ring(color)
      else -> Dot(color)
    }
  }
}

@Composable
internal fun Ring(color: Color) = Box(Modifier.size(7.dp).border(1.5.dp, color, CircleShape))

/** A state in a word and a [mark], for a job, a print or a machine alike. */
@Composable
internal fun Pill(words: String, color: Color, modifier: Modifier = Modifier, menu: Boolean = false, mark: @Composable () -> Unit) {
  Row(
    modifier.clip(PILL).background(color.copy(alpha = 0.10f)).border(1.dp, color.copy(alpha = 0.40f), PILL).padding(horizontal = 9.dp, vertical = 3.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    mark()
    Text(words, style = Type.body.copy(color = color, fontWeight = FontWeight.Medium), maxLines = 1)
    if (menu) Text("▾", style = Type.label.copy(color = color))
  }
}

/** What a person can say a print is. Ready needs a slice to send, and being sliced is for one without. */
internal fun JobPrint.statusChoices(): List<PrintStatus> =
  listOf(if (slice != null) PrintStatus.READY else PrintStatus.SLICING, PrintStatus.SENT, PrintStatus.PRINTING, PrintStatus.DONE, PrintStatus.ATTENTION, PrintStatus.CANCELLED)

/** How far the job's printing copies are, on average. */
internal val PrintJob.progress: Int? get() =
  if (status != PrintStatus.PRINTING) null else prints.filter { it.status == PrintStatus.PRINTING }.mapNotNull { it.progress }.ifEmpty { null }?.average()?.toInt()

internal fun PrintJob.count(status: PrintStatus): Int = prints.count { it.status == status }

/** The print's plate, which copy it is when there are several, and what is printed of the plate when that is not all. */
internal fun PrintJob.nameOf(print: JobPrint): String = print.nameOf(quantity)

/** The line under a job's status: what there is to do, or how far it is. */
internal fun PrintJob.statusLine(): String {
  fun first(status: PrintStatus) = prints.first { it.status == status }
  val done = count(PrintStatus.DONE)
  val rest = listOfNotNull(
    "$done of ${prints.size} done".takeIf { done > 0 },
    "${count(PrintStatus.PRINTING)} printing".takeIf { count(PrintStatus.PRINTING) > 0 && status != PrintStatus.PRINTING },
    "${count(PrintStatus.READY)} ready".takeIf { count(PrintStatus.READY) > 0 && status != PrintStatus.READY },
  )
  val main = when (status) {
    PrintStatus.ATTENTION -> first(PrintStatus.ATTENTION).let { print -> print.message?.let { "${print.plateName}: $it" } ?: "${print.plateName} stopped" }
    PrintStatus.FAILED -> first(PrintStatus.FAILED).let { print -> print.message ?: "${print.plateName} could not be sliced" }
    PrintStatus.READY -> "${count(count(PrintStatus.READY), "print")} to send"
    PrintStatus.SLICING -> {
      // Copies of a plate for one printer share a file.
      val files = prints.groupBy { it.plateId to it.printerId }.values
      "${files.count { same -> same.none { it.status == PrintStatus.SLICING } }} of ${count(files.size, "file")}"
    }
    PrintStatus.SENT -> "Not started on the printer yet"
    PrintStatus.DONE -> return prints.mapNotNull { it.finishedAtEpochMillis }.maxOrNull()?.let { "finished ${moment(it)}" } ?: "finished"
    PrintStatus.CANCELLED -> return ""
    PrintStatus.PRINTING -> null
  }
  return (listOfNotNull(main) + rest).joinToString(" · ").ifEmpty { "On the printer" }
}

/** Every print of the job, by what it is. */
internal fun PrintJob.summary(): String {
  val done = count(PrintStatus.DONE)
  return (
    listOf("$done of ${count(prints.size, "print")} done") + listOf(
      PrintStatus.ATTENTION to "stopped", PrintStatus.FAILED to "failed", PrintStatus.PRINTING to "printing", PrintStatus.SENT to "sent",
      PrintStatus.READY to "ready to send", PrintStatus.SLICING to "to slice", PrintStatus.CANCELLED to "cancelled",
    ).mapNotNull { (status, words) -> count(status).takeIf { it > 0 }?.let { "$it $words" } }
  ).joinToString(" · ")
}

/** The order the job is for and the note on it, in one line. */
internal fun PrintJob.orderLine(): String = listOfNotNull(orderRef?.let { "Order $it" }, note).joinToString(" · ").ifEmpty { "No order" }

internal fun PrintJob.plates(): List<String> = prints.map { it.plateWords }.distinct()
internal fun PrintJob.platesLine(): String = plates().joinToString(", ") + if (quantity > 1) " × $quantity" else ""
internal fun PrintJob.machinesLine(): String = prints.map { it.machineName ?: it.printerName }.distinct().joinToString(", ")

/** Time and grams of every print, once all that are to be printed are sliced. */
internal fun PrintJob.totals(): Pair<Long, Double>? = prints.filter { it.status != PrintStatus.CANCELLED }.map { it.slice ?: return null }.ifEmpty { null }?.let { all -> all.sumOf { it.seconds } to all.sumOf { it.grams } }

internal fun grams(value: Double) = "%.1f g".format(Locale.ROOT, value)

/** A job's colors, one over the edge of the other. */
@Composable
internal fun Swatches(slots: List<PrintJobSlot>, modifier: Modifier = Modifier) {
  val colors = slots.distinctBy { it.hex }.take(4)
  Box(modifier.semantics { contentDescription = slots.joinToString(", ") { it.colorName } }) {
    colors.forEachIndexed { at, slot -> Swatch(slot.hex, Modifier.offset(x = 9.dp * at).size(14.dp)) }
  }
}

/** The colors a plate of a job prints with, in the printer's order; null when the project is not there to say. */
internal fun Services.slotsOf(job: PrintJob, plateId: String): List<PrintJobSlot>? {
  val version = recent.firstOrNull { it.id == job.projectId }?.versions?.firstOrNull { it.id == job.versionId } ?: return null
  val used = version.jobs.firstOrNull { it.id == plateId }?.only(job.partsOf(plateId))?.parts?.map { it.slotId }?.toSet() ?: return null
  return version.slots.filter { it.id in used }.sortedBy { it.filamentSlot }.mapNotNull { slot -> job.slots.firstOrNull { it.slot == slot.name } }
}

/** What is printed of a plate, the same for every copy. Null when it is all of it. */
internal fun PrintJob.partsOf(plateId: String): PlateParts? = prints.firstOrNull { it.plateId == plateId }?.parts

/** A color to load, and how a machine has it; null while that is not known. */
internal class ToLoad(val hex: String, val name: String, val fit: FilamentFit?)

internal fun Services.toLoad(job: PrintJob, print: JobPrint): List<ToLoad> {
  val state = print.machineId?.let(watch::state)
  return slotsOf(job, print.plateId).orEmpty().distinctBy { it.colorId }.map { slot ->
    ToLoad(slot.hex, slot.colorName, state?.let { fitOf(slot.hex, materials.firstOrNull { it.name == slot.materialName }, it) })
  }
}

@Composable
internal fun FitWords(fit: FilamentFit) {
  val (words, color) = when (fit) {
    is FilamentFit.Match -> fit.tray.place().replaceFirstChar { it.uppercase() } to Ink.ok
    is FilamentFit.SameMaterialOtherColor -> "Other color loaded" to Ink.warn
    FilamentFit.NotFound -> "Not loaded" to Ink.warn
    FilamentFit.Unknown -> "Can't tell" to Ink.muted
  }
  Text(words, style = Type.body.copy(color = color), maxLines = 1)
}

/** What to load, side by side, each with where it is. With [brief], only what is missing is named. */
@Composable
internal fun LoadLine(filaments: List<ToLoad>, modifier: Modifier = Modifier, brief: Boolean = false) {
  if (brief && filaments.isNotEmpty() && filaments.all { it.fit is FilamentFit.Match }) return Text("All filaments loaded", modifier, style = Type.body.copy(color = Ink.ok), maxLines = 1)
  val shown = if (brief && filaments.any { it.fit != null }) filaments.filter { it.fit !is FilamentFit.Match } else filaments
  FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    for (each in shown) {
      Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Swatch(each.hex)
        Text(each.name, maxLines = 1)
        each.fit?.let { FitWords(it) }
      }
    }
  }
}

/** What a print's machine says, when it is at this print. */
internal fun Services.machineAt(print: JobPrint): MachineStatus? = print.machineId?.let(watch::status)?.takeIf { it.code == print.code }

/** What there is to say of a print at this point: when it ends or ended or how long it takes, why it stopped, where its file is, or what to load. */
@Composable
internal fun PrintNote(services: Services, job: PrintJob, print: JobPrint, modifier: Modifier = Modifier) {
  val muted = Type.muted
  val timing = print.timing(services.machineAt(print), ticking(services.now), services.live.isUp)
  when (print.status) {
    PrintStatus.SLICING -> Text(
      when (services.jobs.slicingHere(print)) {
        SlicingHere.Now -> "Slicing now"
        SlicingHere.Waiting -> "Waiting to be sliced"
        SlicingHere.Elsewhere -> "Waiting for another computer"
        SlicingHere.OnServer -> "Slicing on the server"
      },
      modifier, style = muted, maxLines = 1,
    )
    PrintStatus.READY -> when {
      services.jobs.isServerSending(print) -> SendingNote(print, modifier)
      services.jobs.hasFile(print) -> Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        services.jobs.whyNotSent(print)?.let { Text(it, style = Type.body.copy(color = Ink.warn)) }
        timing?.let { Text(it, style = muted, maxLines = 1) }
        LoadLine(services.toLoad(job, print), brief = true)
      }
      print.slice == null -> Text("Not sliced", modifier, style = muted, maxLines = 1)
      else -> Text(if (print.sliceOn == SliceOn.SERVER) "Its file is no longer on the server" else if (services.jobs.slicedHere(print)) "Its file is no longer here" else "Sliced on another computer", modifier, style = Type.body.copy(color = Ink.warn), maxLines = 1)
    }
    PrintStatus.SENT, PrintStatus.PRINTING, PrintStatus.DONE -> Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(timing ?: if (print.status == PrintStatus.DONE) "Finished" else "On the printer", style = muted, maxLines = 2)
      if (print.status != PrintStatus.SENT) print.sentFromServer(services.now())?.let { Text(it, style = Type.label, maxLines = 1) }
    }
    PrintStatus.FAILED -> Text(print.message ?: "It could not be sliced", modifier, style = Type.body.copy(color = Ink.danger))
    PrintStatus.ATTENTION -> Text(print.message ?: "It stopped at the printer", modifier, style = Type.body.copy(color = Ink.warn))
    PrintStatus.CANCELLED -> Text("Not printed", modifier, style = muted, maxLines = 1)
  }
}

/** What can be done with a print's file: show it, send it, or have it sliced when there is none. One on the server is fetched when it is to be sent. */
@Composable
internal fun PrintActions(services: Services, job: PrintJob, print: JobPrint, modifier: Modifier = Modifier) {
  val jobs = services.jobs
  val made = jobs.local(print)
  val name = job.nameOf(print)
  // The check is of the slice it was opened for; another one, or none, closes it.
  var checking by remember(print.id, print.slice, print.status) { mutableStateOf(false) }
  if (checking && made != null) {
    PreflightDialog(made, services.driver.name, services::lookAtMachines, print.machineId, print.machineName, told = services.watch::newer, live = services.live.isUp, onSend = { checking = false; jobs.send(job, print) }, onClose = { checking = false })
  }
  // Gone as soon as it is being sent, whoever asked for that.
  var serverChecking by remember(print.id, print.slice, print.status, print.machineId, print.lanSend != null) { mutableStateOf(false) }
  val openConnect = {
    // The check is of the file itself, so it has to be here first.
    if (made != null) checking = true else jobs.fetch(job, print) { checking = true }
    // The printer app takes a while to be ready for a file, and the check takes the person a while.
    jobs.prepareToSend()
  }
  if (serverChecking) ServerSendDialog(services, job, print, onConnect = { serverChecking = false; openConnect() }, onClose = { serverChecking = false })
  Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    services.watch.withCamera(print.machineId)?.takeIf { print.status == PrintStatus.PRINTING }?.let { machine ->
      var watching by remember { mutableStateOf(false) }
      if (watching) CameraDialog(services, machine, services.watch.status(machine.id), onOpenJob = {}) { watching = false }
      Button("Watch", { watching = true }, Modifier.semantics { contentDescription = "Watch $name being printed" })
    }
    if (made != null) Button("Show file", { services.reveal(made.file) }, Modifier.semantics { contentDescription = "Show the file of $name" })
    val lost = !jobs.hasFile(print) && print.slice != null && (print.status == PrintStatus.READY || print.status == PrintStatus.SENT)
    when {
      jobs.sending == print.id -> Button("Opening…", {}, Modifier.semantics { contentDescription = "Opening ${services.driver.name}" }, enabled = false)
      jobs.fetching == print.id -> Button("Getting the file…", {}, Modifier.semantics { contentDescription = "Getting the file of $name" }, enabled = false)
      print.status == PrintStatus.READY && jobs.isServerSending(print) -> Button("Sending…", {}, Modifier.semantics { contentDescription = "Sending $name from the server" }, enabled = false)
      print.status == PrintStatus.READY && jobs.serverSends(print) -> Button(
        if (jobs.whyNotSent(print) != null) "Try again" else "Send from server", { jobs.forgetNotBegun(print); serverChecking = true },
        Modifier.semantics { contentDescription = "Send $name from the server" }, kind = ButtonKind.Primary, enabled = jobs.sending == null && jobs.fetching == null && jobs.askingToSend == null,
      )
      jobs.hasFile(print) && print.status == PrintStatus.READY -> Button(
        "Send", openConnect,
        Modifier.semantics { contentDescription = "Send $name" }, kind = ButtonKind.Primary, enabled = jobs.sending == null && jobs.fetching == null,
      )
      // Its machine has begun it, so there is nothing to send again.
      print.status == PrintStatus.SENT && print.sentOverLan -> Unit
      // Once handed over it is not checked again (D90).
      jobs.hasFile(print) && print.status == PrintStatus.SENT -> Button("Send again", { jobs.send(job, print) }, Modifier.semantics { contentDescription = "Send $name again" }, enabled = jobs.sending == null && jobs.fetching == null)
      (lost && print.status == PrintStatus.READY) || (print.status == PrintStatus.SLICING && jobs.slicingHere(print) == SlicingHere.Elsewhere) ->
        Button("Slice here", { jobs.sliceHere(job, print) }, Modifier.semantics { contentDescription = "Slice $name here" })
      print.status == PrintStatus.FAILED && print.sliceOn == SliceOn.SERVER -> {
        if (print.tooLight) Button("Accept weight", { jobs.sliceThere(job, print, anyWeight = true) }, Modifier.semantics { contentDescription = "Accept the lower weight of $name" })
        else if (jobs.serverSlices(print)) Button("Try again", { jobs.sliceThere(job, print) }, Modifier.semantics { contentDescription = "Slice $name on the server again" })
        Button("Slice here", { jobs.sliceHere(job, print) }, Modifier.semantics { contentDescription = "Slice $name here" })
      }
      print.status == PrintStatus.FAILED -> Button("Try again", { jobs.sliceHere(job, print) }, Modifier.semantics { contentDescription = "Slice $name again" })
    }
  }
}

/** Where a print goes. It can be changed until it is sent. */
@Composable
internal fun PrintMachine(services: Services, job: PrintJob, print: JobPrint, modifier: Modifier = Modifier, change: Boolean = true) {
  val target = Target(print.printerId, print.machineId)
  val name = print.machineName ?: print.printerName
  val open = print.status == PrintStatus.SLICING || print.status == PrintStatus.READY || print.status == PrintStatus.FAILED
  if (change && open && !services.jobs.isServerSending(print)) MachinePick(services.watch, "Machine for ${job.nameOf(print)}", target, { if (it != target) services.jobs.move(job, print, it) }, modifier, fallback = name)
  else MachineName(services.watch, target, name, modifier, words = open)
}

/** A job's colors and name on one line, over its order. */
@Composable
internal fun JobName(job: PrintJob, modifier: Modifier = Modifier) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(job.name, style = Type.heading, maxLines = 1)
    Text(job.orderLine(), style = Type.muted, maxLines = 1)
  }
}

@Composable
internal fun TwoLines(first: String, second: String, modifier: Modifier = Modifier, mono: Boolean = false) {
  val style = if (mono) Type.mono.copy(textAlign = androidx.compose.ui.text.style.TextAlign.End) else Type.body
  Column(modifier, horizontalAlignment = if (mono) Alignment.End else Alignment.Start, verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(first, style = style, maxLines = 1)
    if (second.isNotEmpty()) Text(second, style = if (mono) style.copy(color = Ink.muted) else Type.muted, maxLines = 1)
  }
}

@Composable
internal fun JobStatus(job: PrintJob, modifier: Modifier = Modifier) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
    StatusPill(job.status, job.progress, job.name)
    val line = job.statusLine()
    if (line.isNotEmpty()) Text(line, style = Type.label, maxLines = 1)
  }
}
