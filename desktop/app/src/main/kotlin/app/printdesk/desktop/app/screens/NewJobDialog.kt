package app.printdesk.desktop.app.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.printdesk.desktop.app.Adjusting
import app.printdesk.desktop.app.ui.Select
import app.printdesk.desktop.app.CopyRow
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.NewJobForm
import app.printdesk.desktop.app.NewJobSeed
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.Target
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Card
import app.printdesk.desktop.app.ui.Field
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.PickBox
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Stepper
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tick
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.model.ObjectShape
import app.printdesk.model.OptionKind
import app.printdesk.model.PrintJob
import app.printdesk.model.Project
import app.printdesk.model.SlicerId
import app.printdesk.model.offered
import app.printdesk.model.plateWords
import app.printdesk.model.title
import kotlinx.coroutines.launch

/**
 * Putting a job together, over whatever screen is in front (D107). Pressing outside does not close
 * it, since what was filled in would be lost. [onCreated] is told of the job once it is there.
 */
@Composable
internal fun NewJobDialog(services: Services, seed: NewJobSeed, onClose: () -> Unit, onCreated: (PrintJob) -> Unit) {
  val session = services.session ?: return
  var projectId by remember(seed) { mutableStateOf(seed.projectId) }
  val project = services.recent.firstOrNull { it.id == projectId }
  Dialog(onDismissRequest = onClose, DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
    Box(Modifier.fillMaxSize().padding(Space.l), contentAlignment = Alignment.Center) {
      if (project == null) {
        ProjectStep(services.recent, onClose) { projectId = it.id }
      } else {
        val form = remember(seed, project.id, session) { NewJobForm(services, session, project, seed) }
        FormWindow(services, form, onClose, onCreated)
      }
    }
  }
}

private val WINDOW = RoundedCornerShape(14.dp)

@Composable
private fun Head(title: String, about: String, onClose: () -> Unit) {
  Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(title, style = Type.heading)
    Text(about, Modifier.weight(1f), style = Type.muted, maxLines = 1)
    Button("Close", onClose)
  }
  Divider()
}

/** From the Jobs screen there is no project in hand, so it is asked first. */
@Composable
private fun ProjectStep(projects: List<Project>, onClose: () -> Unit, onChoose: (Project) -> Unit) {
  Column(Modifier.width(460.dp).heightIn(max = 560.dp).clip(WINDOW).background(Ink.ground).border(1.dp, Ink.border, WINDOW)) {
    Head("New job", "Which project?", onClose)
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
      if (projects.isEmpty()) Text("There are no projects on this server yet.", style = Type.muted)
      for (project in projects) {
        val shape = RoundedCornerShape(Space.radius)
        Box(
          Modifier.fillMaxWidth().clip(shape).background(Ink.raised).border(1.dp, Ink.border, shape)
            .clickable(role = Role.Button) { onChoose(project) }.semantics { contentDescription = "New job of ${project.name}" }.padding(horizontal = Space.m, vertical = 10.dp),
        ) { Text(project.name, maxLines = 1) }
      }
    }
  }
}

@Composable
private fun FormWindow(services: Services, form: NewJobForm, onClose: () -> Unit, onCreated: (PrintJob) -> Unit) {
  LaunchedEffect(form) { form.load() }
  LaunchedEffect(form, form.asked) { form.resolve() }
  LaunchedEffect(form, form.resolution, form.slicedFor, form.adjusted) { form.checkPrinters(form.using) }
  // Once the machines have answered, the one offered stays put.
  LaunchedEffect(form, form.resolution, services.watch.reading) { if (!services.watch.reading) form.settle() }

  val missing = form.missing
  Column(Modifier.widthIn(max = 1100.dp).heightIn(max = 800.dp).fillMaxSize().clip(WINDOW).background(Ink.ground).border(1.dp, Ink.border, WINDOW)) {
    Head("New job", form.project.name, onClose)
    Row(Modifier.weight(1f)) {
      Column(Modifier.weight(1.04f).fillMaxHeight().verticalScroll(rememberScrollState())) {
        Details(form)
        Divider()
        Options(services, form)
        Divider()
        Plates(services, form)
        Divider()
        Slicing(form, form.adjustments)
      }
      Divider(vertical = true)
      Column(Modifier.weight(1f).fillMaxHeight().background(Ink.sunken).verticalScroll(rememberScrollState())) { Outcome(services, form) }
    }
    Divider()
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
      form.error?.let { Notice(listOf(it), Tone.Bad) }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(
          missing ?: if (form.quantity > 1) "Slices ${count(form.files, "file")} for ${count(form.prints, "print")}. Nothing is sent yet." else "Slices in the background. Nothing is sent yet.",
          Modifier.weight(1f), style = Type.muted, maxLines = 1,
        )
        Button("Cancel", onClose)
        Button(
          if (form.creating) "Creating…" else "Create job",
          // Not held to the dialog: closed meanwhile, the job is still made and is then in the list.
          { services.scope.launch { form.create()?.let(onCreated) } },
          kind = ButtonKind.Primary, enabled = missing == null && !form.creating,
        )
      }
    }
  }
}

@Composable
private fun Section(title: String, beside: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(Space.m)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      Text(title, Modifier.weight(1f), style = Type.heading)
      beside()
    }
    content()
  }
}

@Composable
private fun Details(form: NewJobForm) = Section("Details") {
  Row(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.Bottom) {
    // A field keeps its own text, so a new name from the colors needs a new field. Once typed in, it is left alone.
    val from = remember { mutableStateOf(form.name) }
    val auto = form.autoName
    LaunchedEffect(auto, form.ownName) { if (form.ownName == null) from.value = auto }
    key(from.value) { Field("Name", from.value, { if (it != from.value || form.ownName != null) form.ownName = it.takeIf { typed -> typed != form.autoName } }, Modifier.weight(1f), description = "Job name") }
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
      Text("Quantity", style = Type.label)
      Stepper("Quantity", form.quantity, 1..NewJobForm.MAX_QUANTITY, form::changeQuantity)
    }
  }
  Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
    Field("Order reference (optional)", form.orderRef, { form.orderRef = it }, Modifier.width(170.dp), placeholder = "None", description = "Order reference")
    Field("Note (optional)", form.note, { form.note = it }, Modifier.weight(1f), placeholder = "Anything to remember", description = "Note")
  }
}

/** Things side by side, so many to a line, all as wide. */
@Composable
private fun <T> Grid(items: List<T>, across: Int, cell: @Composable (T) -> Unit) {
  for (line in items.chunked(across)) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      for (item in line) Box(Modifier.weight(1f)) { cell(item) }
      repeat(across - line.size) { Spacer(Modifier.weight(1f)) }
    }
  }
}

@Composable
private fun Under(label: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
  Text(label, style = Type.label, maxLines = 1)
  content()
}

@Composable
private fun Options(services: Services, form: NewJobForm) = Section("Options") {
  val project = form.project
  val ways: List<@Composable () -> Unit> = listOf<@Composable () -> Unit>({
    val all = listOf<String?>(null) + project.colorways.map { it.id }
    fun name(id: String?) = project.colorways.firstOrNull { it.id == id }?.name ?: "The defaults"
    Under("Colorway") { PickBox("Colorway", all, form.colorway, form::chooseColorway, Modifier.fillMaxWidth(), item = { Text(name(it), maxLines = 1) }) { Text(name(form.colorway), maxLines = 1) } }
  }) + project.options.filter { it.kind == OptionKind.SHAPE }.map { option ->
    {
      val now = form.answer(option)
      Under(option.name) { PickBox(option.name, option.choices.map { it.name }, now, { form.pick(option.name, it) }, Modifier.fillMaxWidth(), item = { Text(it, maxLines = 1) }) { Text(now ?: "Choose", maxLines = 1) } }
    }
  }
  Grid(ways, 2) { it() }
  Grid(project.options.filter { it.kind == OptionKind.COLOR }, 3) { option ->
    val offered = option.offered(form.colors).sortedBy { it.name.lowercase() }
    Under(option.name + if (option.slot?.let(form::isNeeded) == false) " · not needed" else "") { ColorPick("${option.slot ?: option.name} color", offered, services.materials, form.answer(option), Modifier.fillMaxWidth()) { form.pick(option.name, it) } }
  }
}

@Composable
private fun Plates(services: Services, form: NewJobForm) = Section(
  "Plates and machines",
  beside = {
    if (form.ticked.size > 1) {
      Text("Use for all plates", style = Type.muted, maxLines = 1)
      MachinePick(services.watch, "Machine for all plates", null, form::useForAll, Modifier.width(190.dp))
    }
  },
) {
  val targets = services.watch.targets()
  if (form.gaps.isNotEmpty()) Notice(listOf("Still to set up:") + form.gaps.map { "• $it" } + WHERE_TO_SET_UP, Tone.Warning)
  if (form.notCarried.isNotEmpty()) Notice(form.notCarried, Tone.Warning)
  for (plate in form.plates) {
    val on = form.isTicked(plate)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Row(
        Modifier.width(112.dp).clip(RoundedCornerShape(6.dp)).clickable(role = Role.Checkbox) { form.tick(plate, !on) }
          .semantics(mergeDescendants = true) { toggleableState = if (on) ToggleableState.On else ToggleableState.Off; contentDescription = "Print $plate" }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s),
      ) {
        Tick(on)
        Text(plate, Modifier.alpha(if (on) 1f else 0.5f), style = Type.heading, maxLines = 1)
      }
      if (on) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.s)) {
          val rows = form.rowsOf(plate)
          rows.forEachIndexed { at, row -> CopiesRow(services, form, plate, at, row, split = rows.size > 1) }
          if (form.quantity > 1) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
              Button("Add a machine", { form.addRow(plate, targets) }, Modifier.semantics { contentDescription = "Add a machine for $plate" }, enabled = form.canAddRow(plate))
              val sum = rows.sumOf { it.count }
              Text("$sum of ${form.quantity} copies placed", style = if (sum == form.quantity) Type.muted else Type.body.copy(color = Ink.warn), maxLines = 1)
            }
          }
          Parts(form, plate)
        }
      } else {
        Text("Left out", Modifier.padding(vertical = 8.dp), style = Type.muted)
      }
    }
  }
}

/** What is printed of a plate (D125). It is nearly always all of it, so the parts are folded up until asked for. */
@Composable
private fun Parts(form: NewJobForm, plate: String) {
  val all = form.partsOn(plate)
  if (all.size < 2) return
  val some = form.partsOf(plate)
  // One that is not all there is stays in sight, whoever made the choice.
  var open by remember(form, plate) { mutableStateOf(false) }
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
    Button(if (open) "Hide parts" else "Choose parts", { open = !open }, Modifier.semantics { contentDescription = "${if (open) "Hide" else "Choose"} the parts of $plate" })
    Text(some?.words ?: "All ${all.size} parts", Modifier.weight(1f, fill = false), style = if (some == null) Type.muted else Type.body.copy(color = Ink.accentText), maxLines = 1)
    if (some != null) Button("All parts", { form.tickAllParts(plate) }, Modifier.semantics { contentDescription = "Print all parts of $plate" })
  }
  if (!open) return
  FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
    val largest = all.maxOf { form.shapeOf(plate, it).across }.coerceAtLeast(0.1)
    for (part in all) PartCard(title(part, all), form.shapeOf(plate, part), largest, form.isPrinted(plate, part), "Print ${title(part, all)} of $plate") { form.tickPart(plate, part, it) }
  }
  Text("The others stay where they are on the plate. This holds for every copy.", style = Type.label)
}

private val PART_WIDE = 128.dp
private val PART_TALL = 64.dp

/** The longer side as it lies on the plate, in mm. */
private val ObjectShape?.across: Double get() = if (this == null) 0.0 else maxOf(high[0] - low[0], high[1] - low[1])

@Composable
private fun PartCard(title: String, shape: ObjectShape?, largest: Double, on: Boolean, description: String, onTick: (Boolean) -> Unit) {
  val card = RoundedCornerShape(8.dp)
  Column(
    Modifier.width(PART_WIDE).clip(card).background(Ink.raised).border(1.dp, if (on) Ink.accent else Ink.border, card).clickable(role = Role.Checkbox) { onTick(!on) }
      .semantics(mergeDescendants = true) { toggleableState = if (on) ToggleableState.On else ToggleableState.Off; contentDescription = description },
  ) {
    val outline = remember(shape, largest) {
      // Small beside what is large, but never too small to know by its shape.
      shape?.let { DrawnOutline(it, PART_WIDE, PART_TALL, 8f, (it.across / largest).toFloat().coerceIn(0.3f, 1f)) }
    }
    if (outline != null) Canvas(Modifier.size(PART_WIDE, PART_TALL).alpha(if (on) 1f else 0.4f)) { with(outline) { draw(Ink.hover, if (on) Ink.accent else Ink.muted) } }
    Row(Modifier.padding(horizontal = Space.s, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      Tick(on)
      Text(title, Modifier.alpha(if (on) 1f else 0.6f), maxLines = 2)
    }
  }
}

/** So many copies on a machine, and how that one has the colors they need. */
@Composable
private fun CopiesRow(services: Services, form: NewJobForm, plate: String, at: Int, row: CopyRow, split: Boolean) {
  val nth = if (split) " ${at + 1}" else ""
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      if (split) {
        Stepper("Copies of $plate$nth", row.count, 1..form.quantity, { form.count(plate, at, it) })
        Text("on", style = Type.muted)
      }
      MachinePick(services.watch, "Machine for $plate$nth", row.target, { form.place(plate, at, it) }, Modifier.weight(1f), fallback = row.target?.let { services.watch.printer(it.printerId)?.name })
      if (split) Button("✕", { form.removeRow(plate, at) }, Modifier.semantics { contentDescription = "Remove machine$nth for $plate" })
    }
    val needed = form.needed(plate, row.target?.machineId).filter { it.fit != null }
    if (needed.isNotEmpty()) LoadLine(needed.map { ToLoad(it.color.hex, it.color.name, it.fit) })
  }
}

/** Where each thing that a plate can lack is chosen. */
internal const val WHERE_TO_SET_UP = "Printer presets are chosen under Presets, filament profiles under Materials, and a recipe and its process preset under the project's Configure."

/** Which slicer each plate is sliced with (D114), and what Printdesk sets on top of the presets (D112). Seldom changed, so it is folded up until asked for. */
@Composable
private fun Slicing(form: NewJobForm, adjustments: List<Adjusting>?) {
  var open by remember(form) { mutableStateOf(false) }
  val on = adjustments.orEmpty().count { it.on && it.isApplicable }
  val slicers = form.ticked.map(form::engineOf).distinct().joinToString(" and ") { it.label }
  Section("Slicing", beside = {
    if (slicers.isNotEmpty()) Text("$slicers ·", style = Type.muted, maxLines = 1)
    Text(if (adjustments == null) "Not known" else if (on == 0) "No adjustments" else "${count(on, "adjustment")} on", style = Type.muted, maxLines = 1)
    Button(if (open) "Hide" else "Show", { open = !open }, Modifier.semantics { contentDescription = if (open) "Hide slicing adjustments" else "Show slicing adjustments" })
  }) {
    if (!open) return@Section
    Text("SLICER", style = Type.label)
    for (plate in form.ticked) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      Text(plate, Modifier.weight(1f), style = Type.heading, maxLines = 1)
      Select(
        "Slicer for $plate", listOf<Pair<SlicerId?, String>>(null to "As the recipe says (${form.recipeEngine(plate).label})") + SlicerId.all.map { it to it.label },
        form.engines[plate], { form.sliceWith(plate, it) }, labelled = false,
      )
    }
    if (adjustments?.isEmpty() == true) return@Section
    Text("ADJUSTMENTS", style = Type.label)
    Text("Set on top of the presets when this job is sliced.", style = Type.muted)
    if (adjustments == null) Text("The server did not say what there is. Each goes by its default.", style = Type.muted)
    for (each in adjustments.orEmpty()) AdjustmentRow(form, each)
  }
}

@Composable
private fun AdjustmentRow(form: NewJobForm, each: Adjusting) {
  val can = each.isApplicable
  val ticked = each.on && can
  Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable(enabled = can, role = Role.Checkbox) { form.adjust(each.about.id, !each.on) }
      .semantics(mergeDescendants = true) { toggleableState = if (ticked) ToggleableState.On else ToggleableState.Off; contentDescription = each.about.label },
    horizontalArrangement = Arrangement.spacedBy(Space.s),
  ) {
    Tick(ticked, Modifier.alpha(if (can) 1f else 0.5f))
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
      Text(each.about.label, Modifier.alpha(if (can) 1f else 0.5f), style = Type.heading)
      if (!can) Text(each.idle.joinToString(" ") { "$it." }, style = Type.body)
      else if (each.plates != null && each.plates.size < form.ticked.size) Text("Changes only ${each.plates.joinToString(", ")}.", style = Type.body)
      Text(each.about.explanation, Modifier.alpha(if (can) 1f else 0.5f), style = Type.muted)
    }
  }
}

/** The right-hand pane: what will come of it. */
@Composable
private fun Outcome(services: Services, form: NewJobForm) {
  val watch = services.watch
  val plates = form.resolution?.jobs.orEmpty().filter { form.isTicked(it.name) }
  var looking by remember(form) { mutableStateOf<String?>(null) }
  val shown = plates.firstOrNull { it.name == looking } ?: plates.firstOrNull()
  Box(Modifier.fillMaxWidth().height(230.dp).background(STAGE)) {
    if (shown != null) {
      val shades = form.resolution?.slots.orEmpty().associate { it.slotId to it.color?.hex }
      PlateModel(services, form.project.id, shown.jobId, shown.name, shades::get, Modifier.fillMaxSize(), form.partsOf(shown.name))
    }
    if (plates.size > 1) Row(Modifier.padding(Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) { for (plate in plates) Chip(plate.name, plate == shown) { looking = plate.name } }
  }
  Section("Will be sliced", beside = { Text("${count(form.files, "file")}, ${count(form.prints, "print")}", style = Type.muted) }) {
    for (plate in form.ticked) {
      for ((printerId, rows) in form.rowsOf(plate).filter { it.target != null }.groupBy { it.target!!.printerId }) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
          Text(plate, Modifier.widthIn(min = 44.dp, max = 110.dp), style = Type.heading, maxLines = 1)
          Text(listOfNotNull(form.partsOf(plate)?.words, "for ${watch.printer(printerId)?.name ?: "the printer"}", form.recipe(plate, printerId)).joinToString(" · "), Modifier.weight(1f), style = Type.muted, maxLines = 1)
          val on = rows.joinToString(", ") { row -> (watch.nameOf(row.target!!) ?: "?") + if (form.quantity > 1) " × ${row.count}" else "" }
          Text(on, Modifier.widthIn(max = 170.dp), maxLines = 1)
        }
      }
    }
    for (each in form.adjustments.orEmpty().filter { it.on && !it.plates.isNullOrEmpty() }) {
      val only = each.plates.orEmpty().takeIf { it.size < form.ticked.size }?.joinToString(", ", " (", ")").orEmpty()
      Text("Adjusted: ${each.about.label.replaceFirstChar { it.lowercase() }}$only", style = Type.muted)
    }
  }
  Divider()
  Section("To load before sending", beside = { ReadAt(watch) }) {
    val placed = form.ticked.flatMap { plate -> form.rowsOf(plate).mapNotNull { row -> row.target?.let { it to plate } } }.distinct().groupBy({ it.first }, { it.second })
    for ((target, prints) in placed) LoadCard(services, form, target, prints)
    watch.machines?.statusUnavailable?.let { Text(it, style = Type.muted) }
    val forecast = form.forecast
    val from = when {
      forecast?.serverSlicedAt == null -> "as sliced before."
      forecast.isPartlyHere -> "as sliced before, here and on the server."
      else -> "as the server sliced it before, ${moment(forecast.serverSlicedAt, services.now())}."
    }
    Text(
      if (forecast == null) "Time and weight are known once it is sliced."
      else "${duration(forecast.numbers.seconds)} · ${grams(forecast.numbers.grams)} in all, $from",
      style = Type.muted,
    )
  }
}

@Composable
private fun LoadCard(services: Services, form: NewJobForm, target: Target, plates: List<String>) {
  Card(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      MachineName(services.watch, target, services.watch.printer(target.printerId)?.name ?: "This printer", Modifier.weight(1f))
      Text("prints ${plates.joinToString(", ") { plateWords(it, form.partsOf(it)) }}", style = Type.muted, maxLines = 1)
    }
    Divider()
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      for (each in plates.flatMap { form.needed(it, target.machineId) }.distinctBy { it.color.id }) {
        Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
          Swatch(each.color.hex)
          Text(listOfNotNull(each.materialName, each.color.name).joinToString(" "), Modifier.weight(1f), maxLines = 1)
          each.fit?.let { FitWords(it) }
        }
      }
    }
  }
}
