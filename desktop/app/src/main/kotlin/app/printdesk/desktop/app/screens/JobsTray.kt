package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.printdesk.desktop.SlicedJob
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.IconButton
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Select
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Type
import app.printdesk.model.Printer
import app.printdesk.model.ResolvedJob

// The tray under the picture: what prints, on which printer, and after slicing its time, filament and hand-off (D99).

/** How a job's row is laid out, the same for every row. */
private data class RowPlan(
  /** Every printer as a chip, or a drop-down when they do not fit. */
  val chips: Boolean,
  /** The printers beside the job's name, or null for a line of their own under it. */
  val nameWidth: Dp?,
  /** The hand-off names the printer app. */
  val wholeLabel: Boolean,
)

@Composable
internal fun JobsTray(state: ProjectScreen.State, modifier: Modifier = Modifier) {
  val sliced = (state.run as? ProjectScreen.Run.Sliced)?.jobs.orEmpty().associateBy { it.job.jobId }
  // The slice whose check is open. It closes by itself if that slice is put aside.
  var checking by remember { mutableStateOf<SlicedJob?>(null) }
  sliced.values.firstOrNull { it === checking }?.let { made ->
    PreflightDialog(made, state.driverName, state.look, onSend = { checking = null; state.eventSink(ProjectScreen.Event.Send(made.job.jobId)) }, onClose = { checking = null })
  }
  val jobs = state.resolution?.jobs
  BoxWithConstraints(modifier.fillMaxWidth()) {
    val plan = rowPlan(state.setup?.printers.orEmpty(), maxWidth - Space.l * 2, sliced.isNotEmpty())
    Column {
      TrayHeader(state)
      Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        if (jobs == null) Text("Working out what would print…", Modifier.padding(horizontal = Space.l, vertical = Space.m), style = Type.muted)
        jobs.orEmpty().forEachIndexed { index, job ->
          if (index > 0) Divider()
          JobRow(state, job, sliced[job.jobId], sliced.isNotEmpty(), plan) { checking = it }
        }
        MachineNotes(state)
        if (sliced.isNotEmpty()) {
          Divider()
          Row(Modifier.padding(horizontal = Space.l, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            Button("Slice again", { state.eventSink(ProjectScreen.Event.Slice(fresh = true)) }, enabled = state.sending == null)
            Text("Makes each plate anew, whatever was sliced before.", style = Type.muted, maxLines = 1)
          }
        }
      }
    }
  }
}

/** The printers the run uses, each once. */
private fun ProjectScreen.State.using(): List<Printer> = resolution?.jobs.orEmpty().mapNotNull { printerOf(it) }.distinctBy { it.id }

@Composable
private fun TrayHeader(state: ProjectScreen.State) {
  val using = state.using().filter { !state.machinesOf(it).isNullOrEmpty() }
  val readings = using.mapNotNull { state.readings[it.id] }
  Row(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    Text("PLATES" + state.resolution?.let { " · ${it.jobs.size}" }.orEmpty(), style = Type.label.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp))
    Spacer(Modifier.weight(1f))
    if (using.isNotEmpty() && state.machines?.statusUnavailable == null) {
      val reading = readings.any { it.reading }
      // The oldest, so that nothing in the tray is older than it says.
      val at = readings.flatMap { it.statuses.orEmpty() }.minOfOrNull { it.readAtEpochMillis }
      if (reading) Text("reading machines…", style = Type.label) else if (at != null) Text("machines read at ${timeOf(at)}", style = Type.label)
      IconButton(REFRESH, "Refresh machines", { state.eventSink(ProjectScreen.Event.ReadMachines) }, enabled = !reading)
    }
  }
  Divider()
}

/** What there is to say of the machines that belongs to no one job. */
@Composable
private fun MachineNotes(state: ProjectScreen.State) {
  val machines = state.machines ?: return
  val using = state.using()
  if (using.isEmpty()) return
  if (using.all { state.machinesOf(it).isNullOrEmpty() }) {
    Divider()
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Text("No machine set up yet. Add one under Machines.", Modifier.weight(1f), style = Type.muted)
      Button("Open Machines", { state.eventSink(ProjectScreen.Event.OpenMachines) })
    }
    return
  }
  val notes = listOfNotNull(machines.statusUnavailable) + using.mapNotNull { printer -> state.readings[printer.id]?.problem?.let { "${printer.name}: $it" } }
  if (notes.isEmpty()) return
  Divider()
  Column(Modifier.padding(horizontal = Space.l, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    for (note in notes) Text(note, style = Type.muted)
  }
}

@Composable
private fun JobRow(state: ProjectScreen.State, job: ResolvedJob, made: SlicedJob?, done: Boolean, plan: RowPlan, onCheck: (SlicedJob) -> Unit) {
  val beside = plan.nameWidth != null
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = if (beside) Space.m else 10.dp), verticalArrangement = Arrangement.spacedBy(if (beside) Space.s else 6.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
      // Level with the words in the chips and in the button beside it.
      Text(job.name, (plan.nameWidth?.let { Modifier.width(it) } ?: Modifier.weight(1f)).padding(top = 9.dp), style = Type.heading, maxLines = 2)
      if (beside) Printers(state, job, plan.chips, Modifier.weight(1f))
      if (done) {
        Column(Modifier.width(TIME_WIDTH).padding(top = 2.dp)) {
          val right = Type.mono.copy(textAlign = TextAlign.End)
          Text(made?.let { duration(it.printSeconds) } ?: "—", Modifier.fillMaxWidth(), style = right, maxLines = 1)
          Text(made?.let { grams(it.grams.sum()) } ?: "—", Modifier.fillMaxWidth(), style = right.copy(color = Ink.muted), maxLines = 1)
        }
        // Once one has been handed over its button says more, and they all keep room for that.
        val short = if (state.sent.isEmpty() && state.sending == null) OPEN_WIDTH else SHORT_ACTION_WIDTH
        Box(Modifier.width(if (plan.wholeLabel) ACTION_WIDTH else short).padding(top = 2.dp), contentAlignment = Alignment.CenterEnd) {
          if (made != null) HandOff(state, job, plan.wholeLabel) { onCheck(made) }
        }
      }
    }
    if (!beside) Printers(state, job, plan.chips)
    // In line with the printers, and free to run on under the time and the button.
    val inset = (plan.nameWidth?.let { it + GAP } ?: 0.dp) + if (plan.chips && state.setup?.printers.orEmpty().size > 1) 4.dp else 0.dp
    state.printerOf(job)?.let { MachineLine(state, it, Modifier.padding(start = inset)) }
    // A note about the row gets the row's whole width, under it.
    if (made?.reused == true) Text("Sliced earlier, and nothing it depends on has changed since.", style = Type.muted)
    if (made?.rearranged == true) Text("Parts were placed again to fit this printer.", style = Type.body.copy(color = Ink.warn))
  }
}

@Composable
private fun HandOff(state: ProjectScreen.State, job: ResolvedJob, wholeLabel: Boolean, onCheck: () -> Unit) {
  val sent = job.jobId in state.sent
  if (state.sending == job.jobId) {
    val label = "Opening ${state.driverName}…"
    Button(if (wholeLabel) label else "Opening…", {}, Modifier.semantics { contentDescription = label }, enabled = false)
  } else {
    val label = if (sent) "Open again" else "Open in ${state.driverName}"
    Button(
      if (wholeLabel || sent) label else "Open", { if (sent) state.eventSink(ProjectScreen.Event.Send(job.jobId)) else onCheck() },
      Modifier.semantics { contentDescription = label }, kind = if (sent) ButtonKind.Quiet else ButtonKind.Primary, enabled = state.sending == null,
    )
  }
}

/** A job's printer, chosen among all there are. Another choice puts a slice aside (D88). */
@Composable
private fun Printers(state: ProjectScreen.State, job: ResolvedJob, chips: Boolean, modifier: Modifier = Modifier) {
  val known = state.setup?.printers.orEmpty()
  val on = state.printerOf(job)
  val mine = state.printers[job.name]
  fun choose(id: String?) = state.eventSink(ProjectScreen.Event.Printer(job.name, id))
  Row(modifier.height(GROUP_HEIGHT), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    if (known.size <= 1) {
      // Nothing to choose between.
      Text(on?.name ?: "none yet", style = if (on == null) Type.body.copy(color = Ink.warn) else Type.body, maxLines = 1)
    } else if (chips) {
      val shape = RoundedCornerShape(10.dp)
      Row(Modifier.clip(shape).background(Ink.raised).border(1.dp, Ink.border, shape).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(CHIP_GAP)) {
        for (printer in known) PrinterChip(printer, state.markOf(printer), "Print ${job.name} on ${printer.name}", chosen = printer.id == on?.id, auto = mine == null) { choose(printer.id) }
      }
      if (mine != null) AutoButton(job.name) { choose(null) }
    } else {
      Select(
        "Printer for ${job.name}", listOf<Pair<String?, String>>(null to (job.printer?.takeIf { mine == null }?.name ?: "Let the server pick")) + known.map { it.id to it.name },
        mine, { choose(it) }, Modifier.weight(1f, fill = false), labelled = false,
        detail = { id -> known.firstOrNull { it.id == id }?.let { state.machinesInMenu(it) } },
      )
      Text(if (mine == null) "picked for you" else "your pick", style = Type.muted, maxLines = 1)
    }
  }
}

@Composable
private fun PrinterChip(printer: Printer, mark: Mark?, description: String, chosen: Boolean, auto: Boolean, onClick: () -> Unit) {
  val interaction = remember { MutableInteractionSource() }
  val hovered by interaction.collectIsHoveredAsState()
  Row(
    Modifier.height(CHIP_HEIGHT).widthIn(min = CHIP_MIN).clip(RoundedCornerShape(7.dp))
      .background(if (chosen) Ink.accent else if (hovered) Ink.border else Color.Transparent)
      .hoverable(interaction)
      .clickable(role = Role.RadioButton, onClick = onClick)
      .semantics { selected = chosen; contentDescription = description; mark?.let { stateDescription = it.words() } }
      .padding(horizontal = CHIP_PADDING),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MARK_GAP, Alignment.CenterHorizontally),
  ) {
    mark?.let { MarkShape(it, onAccent = chosen) }
    Text(printer.name, style = CHIP_TEXT.copy(color = if (chosen) Ink.onAccent else if (mark == Mark.NoMachine) Ink.muted else Ink.text), maxLines = 1)
    if (chosen && auto) Badge("AUTO", Ink.onAccent, Ink.onAccent.copy(alpha = 0.33f))
  }
}

/** Gives a job's printer back to the server to pick. The badge it brings back to the chip is the same shape. */
@Composable
private fun AutoButton(job: String, onClick: () -> Unit) {
  val interaction = remember { MutableInteractionSource() }
  val hovered by interaction.collectIsHoveredAsState()
  Box(
    Modifier.height(CHIP_HEIGHT).clip(RoundedCornerShape(7.dp)).hoverable(interaction)
      .clickable(role = Role.Button, onClickLabel = "Let the server pick the printer for $job", onClick = onClick)
      .semantics { contentDescription = "Let the server pick" }.padding(horizontal = 2.dp),
    contentAlignment = Alignment.Center,
  ) { Badge("AUTO", if (hovered) Ink.text else Ink.muted, if (hovered) Ink.subtle else Ink.border) }
}

@Composable
private fun Badge(text: String, color: Color, border: Color) {
  Text(text, Modifier.border(1.dp, border, RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp), style = BADGE_TEXT.copy(color = color), maxLines = 1)
}

/** Decides the rows' layout from what fits in [width]. A job's name always keeps a readable width. */
@Composable
private fun rowPlan(known: List<Printer>, width: Dp, done: Boolean): RowPlan {
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  val group = remember(known, density) {
    fun wide(text: String, style: TextStyle) = with(density) { measurer.measure(text, style, maxLines = 1).size.width.toDp() }
    // As wide as it gets: every chip with its mark, and "AUTO" in the chosen one or beside them.
    val chips = known.map { maxOf(CHIP_MIN, CHIP_PADDING * 2 + 10.dp + MARK_GAP + wide(it.name, CHIP_TEXT)) }
    chips.fold(8.dp) { sum, chip -> sum + chip + CHIP_GAP } + wide("AUTO", BADGE_TEXT) + 22.dp
  }
  val chips = group <= width
  val printers = if (known.size <= 1) ONE_PRINTER_WIDTH else if (chips) group else SELECT_WIDTH
  fun after(action: Dp) = if (done) GAP * 2 + TIME_WIDTH + action else 0.dp
  fun fits(action: Dp) = NAME_MIN + GAP + printers + after(action) <= width
  val whole = fits(ACTION_WIDTH)
  val beside = whole || fits(SHORT_ACTION_WIDTH)
  // What is left over goes mostly to the machines under the printers, which are the longer line.
  val spare = width - NAME_MIN - GAP - printers - after(if (whole) ACTION_WIDTH else SHORT_ACTION_WIDTH)
  val name = (NAME_MIN + spare / 3).coerceIn(NAME_MIN, NAME_MAX)
  return RowPlan(chips, name.takeIf { beside }, whole)
}

private val CHIP_TEXT = Type.body.copy(fontWeight = FontWeight.SemiBold)
private val BADGE_TEXT = Type.label.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.3.sp)
private val CHIP_HEIGHT = 28.dp
private val CHIP_MIN = 64.dp
private val CHIP_PADDING = 12.dp
private val CHIP_GAP = 3.dp
private val MARK_GAP = 7.dp
private val GROUP_HEIGHT = 36.dp

private val GAP = 14.dp
private val NAME_MIN = 140.dp
private val NAME_MAX = 200.dp
private val ONE_PRINTER_WIDTH = 160.dp
private val SELECT_WIDTH = 230.dp
private val TIME_WIDTH = 72.dp
/** Room for the hand-off with the printer app's name in it, for "Open again" without, and for "Open". */
private val ACTION_WIDTH = 190.dp
private val SHORT_ACTION_WIDTH = 104.dp
private val OPEN_WIDTH = 68.dp

private val REFRESH = ImageVector.Builder("Refresh", 13.dp, 13.dp, 16f, 16f).apply {
  for (path in listOf("M13.5 8a5.5 5.5 0 1 1-1.7-4", "M12.5 1.5v3h-3")) {
    addPath(addPathNodes(path), stroke = SolidColor(Ink.text), strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
  }
}.build()
