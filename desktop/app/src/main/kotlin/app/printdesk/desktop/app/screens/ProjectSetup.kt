package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.screens.ProjectScreen.Event
import app.printdesk.desktop.app.screens.ProjectScreen.Part
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Field
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.PictureBox
import app.printdesk.desktop.app.ui.Select
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.desktop.colorOf
import app.printdesk.desktop.deciding
import app.printdesk.desktop.matches
import app.printdesk.model.Colorway
import app.printdesk.model.OptionKind
import app.printdesk.model.Project
import app.printdesk.model.PresetKind
import app.printdesk.model.Recipe
import app.printdesk.model.SlicerId
import app.printdesk.model.machinePreset
import app.printdesk.model.presets
import app.printdesk.desktop.fits
import app.printdesk.model.ProjectOption
import app.printdesk.model.ProjectVersion
import app.printdesk.model.ShapeChoice
import app.printdesk.desktop.app.ui.Tick
import androidx.compose.foundation.horizontalScroll
import app.printdesk.model.offered

/**
 * The project's editor (D77), in three columns: everything the project is made of, each entry
 * saying what it still needs; the one in hand; and its picture with what is missing before it can print.
 */
@Composable
internal fun SetupUi(state: ProjectScreen.State, project: Project, modifier: Modifier = Modifier) {
  val setup = state.setup
  if (setup == null) {
    Column(modifier.fillMaxSize().padding(Space.l)) { state.error?.let { Notice(listOf(it), Tone.Bad) } ?: Text("Loading…", style = Type.muted) }
    return
  }
  val version = project.versions.last()
  val sink = state.eventSink
  val first = version.slots.firstOrNull()?.let { Part.Slot(it.name) } ?: version.jobs.firstOrNull()?.let { Part.Job(it.name) }
  val part = state.part?.takeIf { it.isIn(project, version) } ?: first
  val hex = { id: String? -> setup.colors.firstOrNull { it.id == id }?.hex ?: "" }

  Row(modifier.fillMaxSize()) {
    Column(Modifier.width(248.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
      Text("SLOTS", Modifier.padding(start = Space.s, bottom = 2.dp), style = Type.label)
      for (slot in version.slots) {
        val option = project.options.colorOf(slot.name)
        val offered = option?.offered(setup.colors).orEmpty()
        val names = option?.materials.orEmpty().mapNotNull { id -> setup.materials.firstOrNull { it.id == id }?.name }
        Entry(
          "Slot ${slot.name}", slot.name,
          detail = when { names.isNotEmpty() -> names.joinToString(", "); offered.isNotEmpty() -> "colors picked one by one"; else -> "no material yet" },
          note = if (offered.isEmpty()) "needs a material" else count(offered.size, "color"), warn = offered.isEmpty(),
          selected = part == Part.Slot(slot.name),
        ) { sink(Event.Pick(Part.Slot(slot.name))) }
      }
      Text("PLATES", Modifier.padding(start = Space.s, top = Space.m, bottom = 2.dp), style = Type.label)
      for (job in version.jobs) {
        val recipe = setup.recipes.firstOrNull { it.id == project.jobRecipes[job.name] }
        Entry(
          "Plate ${job.name}", job.name,
          detail = "Plate ${job.plateIndex}" + if (project.options.deciding(job.name) != null) " · not always printed" else "",
          note = recipe?.name ?: "needs a recipe", warn = recipe == null,
          selected = part == Part.Job(job.name),
        ) { sink(Event.Pick(Part.Job(job.name))) }
      }
      Text("CHOICES BETWEEN PLATES", Modifier.padding(start = Space.s, top = Space.m, bottom = 2.dp), style = Type.label)
      for (choice in project.options.filter { it.kind == OptionKind.SHAPE }) {
        Entry("Choice ${choice.name}", choice.name, detail = choice.choices.joinToString(" or ") { it.name }, note = null, warn = false, selected = part == Part.Choice(choice.name)) { sink(Event.Pick(Part.Choice(choice.name))) }
      }
      Button("New choice", { sink(Event.Pick(Part.NewChoice)) }, Modifier.padding(top = Space.xs), enabled = part != Part.NewChoice)
      Text("COLORWAYS", Modifier.padding(start = Space.s, top = Space.m, bottom = 2.dp), style = Type.label)
      for (colorway in project.colorways) {
        Entry(
          "Colorway ${colorway.name}", colorway.name, detail = null, note = null, warn = false, selected = part == Part.Colorway(colorway.id),
          swatches = project.options.filter { it.kind == OptionKind.COLOR }.map { hex(colorway.choices[it.name] ?: it.defaultColor) },
        ) { sink(Event.Pick(Part.Colorway(colorway.id))) }
      }
      Button("New colorway", { sink(Event.Pick(Part.NewColorway)) }, Modifier.padding(top = Space.xs), enabled = project.options.isNotEmpty() && part != Part.NewColorway)
    }
    Divider(vertical = true)
    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.l)) {
      state.refusal?.let { Notice(listOf(it), Tone.Bad) }
      when (part) {
        is Part.Slot -> SlotPane(part.name, project, setup, sink)
        is Part.Job -> JobPane(part.name, project, version, state, setup, sink)
        is Part.Colorway -> key(part.id) { ColorwayPane(project.colorways.first { it.id == part.id }, project, state, setup, sink) }
        Part.NewColorway -> key("new") { ColorwayPane(null, project, state, setup, sink) }
        is Part.Choice -> key(part.name) { ChoicePane(project.options.first { it.name == part.name }, project, version, state, sink) }
        Part.NewChoice -> key("new choice") { ChoicePane(null, project, version, state, sink) }
        null -> Text("This project has no slots or plates.", style = Type.muted)
      }
    }
    // The grid of a choice needs the room, and the picture says nothing about it.
    if (part is Part.Choice || part == Part.NewChoice) return@Row
    Divider(vertical = true)
    Column(Modifier.width(280.dp).fillMaxHeight().background(Ink.sunken).verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.l)) {
      PictureBox(state.picture, "${project.name} in the colors being checked", Modifier.fillMaxWidth().height(220.dp))
      val resolution = state.resolution
      if (resolution != null) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
          Text("COLORS", style = Type.label)
          for (slot in resolution.slots) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
              Swatch(slot.color?.hex ?: "")
              Text(slot.color?.name ?: "no color yet", Modifier.weight(1f), style = if (slot.color == null) Type.body.copy(color = Ink.warn) else Type.body, maxLines = 1)
              Text(slot.name, style = Type.muted, maxLines = 1)
            }
          }
        }
        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
          Text("BEFORE IT CAN PRINT", style = Type.label)
          if (resolution.ready) {
            Notice(listOf("Nothing: it is ready to print", "Every plate has a printer, a recipe and a material for each color."), Tone.Good)
          } else {
            Notice((resolution.problems + resolution.settingsProblems).map { "• $it" }, Tone.Warning)
          }
        }
      }
    }
  }
}

private fun Part.isIn(project: Project, version: ProjectVersion) = when (this) {
  is Part.Slot -> version.slots.any { it.name == name }
  is Part.Job -> version.jobs.any { it.name == name }
  is Part.Colorway -> project.colorways.any { it.id == id }
  Part.NewColorway, Part.NewChoice -> true
  is Part.Choice -> project.options.any { it.kind == OptionKind.SHAPE && it.name == name }
}


/** One part of the project in the left-hand list, with what it still needs. */
@Composable
private fun Entry(description: String, title: String, detail: String?, note: String?, warn: Boolean, selected: Boolean, swatches: List<String> = emptyList(), onClick: () -> Unit) {
  val shape = RoundedCornerShape(8.dp)
  Column(
    Modifier.fillMaxWidth().clip(shape).background(if (selected) Ink.accent.copy(alpha = 0.07f) else Color.Transparent)
      .border(1.dp, if (selected) Ink.accent else Color.Transparent, shape)
      .clickable(role = Role.Tab, onClick = onClick)
      .semantics { this.selected = selected; contentDescription = description }
      .padding(horizontal = 10.dp, vertical = 7.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      Text(title, Modifier.weight(1f), style = Type.heading, maxLines = 1)
      if (note != null) Text(note, style = Type.label.copy(color = if (warn) Ink.warn else Ink.muted), maxLines = 1)
      for (each in swatches) Swatch(each)
    }
    if (detail != null) Text(detail, style = Type.muted, maxLines = 1)
  }
}

/** A slot is printed in materials; it offers their colors, less the ones this project leaves out (D76). */
@Composable
private fun SlotPane(slot: String, project: Project, setup: ProjectScreen.Setup, sink: (Event) -> Unit) {
  val option = project.options.colorOf(slot)
  val offered = option?.offered(setup.colors).orEmpty().sortedBy { it.name.lowercase() }
  // Everything that could be offered: the materials' colors, left out or not, and any picked one by one.
  val shown = setup.colors.filter { option != null && ((it.materialId != null && it.materialId in option.materials) || it.id in option.allowedColors) }.sortedBy { it.name.lowercase() }
  var finding by remember { mutableStateOf(false) }
  var search by remember { mutableStateOf("") }
  if (finding) {
    MaterialPickerDialog("Materials for $slot", setup.materials, setup.colors, option?.materials.orEmpty(), onToggle = { sink(Event.ToggleMaterial(slot, it.id)) }, onClose = { finding = false })
  }
  Column {
    Text("SLOT", style = Type.label)
    Text(slot, style = Type.title)
  }
  Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
    Text("PRINTED IN", style = Type.label)
    if (setup.materials.isEmpty()) Text("There are no materials yet. Add some under Materials, with their colors, then choose which this slot is printed in.", style = Type.muted)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
      // With many materials only the chosen ones are listed; the rest are found in the picker.
      for (material in setup.materials.sortedBy { it.name.lowercase() }.filter { setup.materials.size <= MANY || (option != null && it.id in option.materials) }) {
        Chip("${material.name} · ${setup.colors.count { it.materialId == material.id }}", on = option != null && material.id in option.materials) { sink(Event.ToggleMaterial(slot, material.id)) }
      }
      Button("Find a material…", { finding = true })
    }
    Text(
      if (option == null) "Choose at least one material. The slot then offers every color of it."
      else "Offers ${count(offered.size, "color")}" + (if (shown.size > offered.size) ", with ${shown.size - offered.size} left out" else "") + ". Colors you add to these materials later are offered here too.",
      style = Type.muted,
    )
  }
  if (option == null) return
  Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
      Text("DEFAULT COLOR", style = Type.label)
      ColorPick("Default color", offered, setup.materials, option.defaultColor) { sink(Event.Default(slot, it)) }
    }
    Text("used when a colorway does not say", Modifier.padding(bottom = 7.dp), style = Type.muted)
  }
  Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Text("COLORS OFFERED", style = Type.label)
      Text("click one to leave it out of this project", style = Type.label)
    }
    if (shown.size > MANY) Field("", search, { search = it }, Modifier.width(260.dp), placeholder = "Search…", description = "Search the colors offered")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
      for (color in shown.filter { color -> color.matches(setup.materials.firstOrNull { it.id == color.materialId }, search) }) {
        val on = offered.any { it.id == color.id }
        val byHand = color.id in option.allowedColors && color.materialId !in option.materials
        val shape = RoundedCornerShape(8.dp)
        Column(
          Modifier.width(132.dp).alpha(if (on) 1f else 0.4f).clip(shape).border(1.dp, Ink.border, shape)
            .clickable(role = Role.Checkbox) { sink(Event.ToggleColor(slot, color.id)) }
            .semantics { contentDescription = (if (on) "Offered: " else "Left out: ") + color.name },
        ) {
          Box(Modifier.fillMaxWidth().height(26.dp).background(paint(color.hex)))
          Column(Modifier.fillMaxWidth().background(Ink.raised).padding(horizontal = 8.dp, vertical = 5.dp)) {
            Text(color.name, maxLines = 1)
            Text(if (!on) "left out" else if (byHand) "picked by hand" else setup.materials.firstOrNull { it.id == color.materialId }?.name ?: "", style = Type.label, maxLines = 1)
          }
        }
      }
    }
  }
}

/** A job: the recipe it prints with, and whether it prints every time. */
@Composable
private fun JobPane(name: String, project: Project, version: ProjectVersion, state: ProjectScreen.State, setup: ProjectScreen.Setup, sink: (Event) -> Unit) {
  val job = version.jobs.first { it.name == name }
  val deciding = project.options.deciding(name)
  Column {
    Text("PLATE", style = Type.label)
    Text(job.name, style = Type.title)
    Text("Plate ${job.plateIndex}", style = Type.muted)
  }
  if (job.parts.isNotEmpty()) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text("PARTS", style = Type.label)
      for (piece in job.parts) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
          Text(piece.name, style = Type.muted, maxLines = 1)
          Text(version.slots.firstOrNull { it.id == piece.slotId }?.name ?: "", style = Type.mono, maxLines = 1)
        }
      }
    }
  }
  Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
    Select("RECIPE", listOf<Pair<String?, String>>(null to "None") + setup.recipes.map { it.id to it.name }, project.jobRecipes[name], { sink(Event.Recipe(name, it)) })
    Text(if (setup.recipes.isEmpty()) "There are no recipes yet. Make one in the web app, under Recipes." else "its print settings on each printer", Modifier.padding(bottom = 7.dp), style = Type.muted)
  }
  setup.recipes.firstOrNull { it.id == project.jobRecipes[name] }?.let { RecipeSlicer(it, setup, sink) }
  SeamSection(job, project.seams) { sink(Event.Seam(it)) }
  Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    Text("PRINTED", style = Type.label)
    if (deciding != null) {
      Text("Only for ${deciding.choices.filter { name in it.jobs }.joinToString(" or ") { it.name }}, of the choice “${deciding.name}”.", style = Type.muted)
      Button("Open ${deciding.name}", { sink(Event.Pick(Part.Choice(deciding.name))) })
    } else {
      Text("In every run. To print it only for some variants, add a choice between plates.", style = Type.muted)
    }
  }
  Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    Text("WOULD PRINT ON", style = Type.label)
    val would = state.resolution?.jobs?.firstOrNull { it.name == name }
    when {
      would == null -> Text("Not printed with the choices being checked.", style = Type.muted)
      would.printer == null -> Text("No printer has everything it needs yet.", style = Type.body.copy(color = Ink.warn))
      else -> Text(would.printer!!.name)
    }
  }
}

/** Which slicer a recipe is for, and its print settings there for each printer (D114). Both are the recipe's, not this project's. */
@Composable
private fun RecipeSlicer(recipe: Recipe, setup: ProjectScreen.Setup, sink: (Event) -> Unit) {
  Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
    Select("SLICER", SlicerId.all.map { it to it.label }, recipe.engine, { if (it != recipe.engine) sink(Event.RecipeSlicer(recipe.id, it)) })
    Text("for every plate that prints with ${recipe.name}, in any project", Modifier.padding(bottom = 7.dp), style = Type.muted)
  }
  val byId = setup.presets.associateBy { it.id }
  val (ready, without) = setup.printers.partition { it.machinePreset(recipe.engine) != null }
  if (ready.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)) {
    for (printer in ready) {
      val chosen = recipe.presets(recipe.engine)[printer.id]
      val fitting = setup.presets.filter { it.kind == PresetKind.PROCESS && it.flavor == recipe.engine.text && (it.id == chosen || it.fits(byId[printer.machinePreset(recipe.engine)])) }.sortedBy { it.name.lowercase() }
      Select("Print setting for ${printer.name}", listOf<Pair<String?, String>>(null to "None") + fitting.map { it.id to it.name }, chosen, { if (it != chosen) sink(Event.RecipePreset(recipe.id, printer.id, it)) })
    }
  }
  if (without.isNotEmpty()) Text("${without.joinToString(", ") { it.name }} ${if (without.size == 1) "has" else "have"} no ${recipe.engine.label} preset yet. Choose one under Presets.", style = Type.body.copy(color = Ink.warn))
}

/** A colorway: one answer for every option, picked from what each offers. The picture follows as colors are picked. */
@Composable
private fun ColorwayPane(colorway: Colorway?, project: Project, state: ProjectScreen.State, setup: ProjectScreen.Setup, sink: (Event) -> Unit) {
  val defaults = project.options.associate { it.name to ((if (it.kind == OptionKind.COLOR) it.defaultColor else it.defaultChoice) ?: "") }
  val saved = (defaults + colorway?.choices.orEmpty()).filterKeys { it in defaults }
  var name by remember { mutableStateOf(colorway?.name ?: "") }
  var choices by remember { mutableStateOf(saved) }
  var confirming by remember { mutableStateOf(false) }
  LaunchedEffect(choices) { sink(Event.Try(choices)) }

  Column {
    Text("COLORWAY", style = Type.label)
    Text(colorway?.name ?: "New colorway", style = Type.title)
    Text("One color for each slot, from what the slot offers. The picture follows as you pick.", style = Type.muted)
  }
  Field("NAME", name, { name = it }, Modifier.width(320.dp), placeholder = "Such as Volt", description = "Colorway name")
  for (option in project.options) {
    if (option.kind == OptionKind.COLOR) {
      val offered = option.offered(setup.colors).sortedBy { it.name.lowercase() }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Text(option.slot ?: option.name, Modifier.width(120.dp), style = Type.heading, maxLines = 1)
        ColorPick(option.name, offered, setup.materials, choices[option.name]) { choices = choices + (option.name to it) }
        Text(if (offered.size == 1) "the only color it offers" else "one of ${offered.size}", style = Type.muted)
      }
    } else {
      Select(option.name.uppercase(), option.choices.map { it.name to it.name }, choices[option.name] ?: "", { choices = choices + (option.name to it) })
    }
  }
  Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    Button(
      if (colorway == null) "Add colorway" else "Save colorway", { sink(Event.SaveColorway(colorway?.id, name, choices)) },
      kind = ButtonKind.Primary, enabled = name.isNotBlank() && !state.saving && (colorway == null || name != colorway.name || choices != saved),
    )
    if (colorway != null) {
      Button(if (confirming) "Really delete ${colorway.name}?" else "Delete colorway", { if (confirming) sink(Event.DeleteColorway(colorway.id)) else confirming = true }, enabled = !state.saving)
    }
  }
}

private val ALTERNATIVE = 172.dp
private val GRID_HEAD = 78.dp
private val GRID_ROW = 46.dp

/**
 * A choice between jobs, such as a variant, as a grid: a row a job, a column an alternative, a tick
 * where the job prints. A job ticked nowhere is no part of the choice and prints every time.
 */
@Composable
private fun ChoicePane(choice: ProjectOption?, project: Project, version: ProjectVersion, state: ProjectScreen.State, sink: (Event) -> Unit) {
  val start = choice ?: ProjectOption("", OptionKind.SHAPE, choices = listOf(ShapeChoice("", emptyList()), ShapeChoice("", emptyList())))
  var draft by remember { mutableStateOf(start) }
  var confirming by remember { mutableStateOf(false) }
  val alter = { index: Int, next: ShapeChoice ->
    draft = draft.copy(choices = draft.choices.mapIndexed { i, each -> if (i == index) next else each }, defaultChoice = if (draft.defaultChoice == draft.choices[index].name) next.name else draft.defaultChoice)
  }
  // The default is the first alternative unless one was picked.
  val default = draft.defaultChoice?.takeIf { name -> draft.choices.any { it.name == name } } ?: draft.choices.firstOrNull()?.name
  val named = draft.name.isNotBlank() && draft.choices.all { it.name.isNotBlank() }
  // A job answers to one choice only; one that another choice decides cannot be ticked here.
  val others = project.options.filter { it.kind == OptionKind.SHAPE && it.name != choice?.name }

  Column {
    Text("CHOICE BETWEEN PLATES", style = Type.label)
    Text(choice?.name ?: "New choice", style = Type.title)
    Text("For variants of the project that print different plates. Name each alternative, then tick the plates it prints. A plate ticked nowhere prints every time; an alternative with nothing ticked prints none of them.", style = Type.muted)
  }
  Field("NAME", draft.name, { draft = draft.copy(name = it) }, Modifier.width(320.dp), placeholder = "What is being chosen, such as Variant", description = "Name of the choice")
  // The jobs stay put at the left; only the alternatives scroll sideways when there are many.
  Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
    Column(Modifier.width(200.dp)) {
      Box(Modifier.height(GRID_HEAD), contentAlignment = Alignment.BottomStart) { Text("PLATE", Modifier.padding(bottom = Space.s), style = Type.label) }
      for (job in version.jobs) {
        val other = others.deciding(job.name)
        val ticks = draft.choices.count { job.name in it.jobs }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.hover))
        Column(Modifier.height(GRID_ROW), verticalArrangement = Arrangement.Center) {
          Text(job.name, style = if (other != null) Type.muted else Type.body, maxLines = 1)
          Text(
            when { other != null -> "decided by the choice ${other.name}"; ticks == 0 -> "prints every time"; ticks == draft.choices.size -> "prints for every alternative"; else -> "" },
            style = Type.label, maxLines = 1,
          )
        }
      }
    }
    Column(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
      Row(Modifier.height(GRID_HEAD), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        draft.choices.forEachIndexed { index, each ->
          Column(Modifier.width(ALTERNATIVE), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Field("", each.name, { alter(index, each.copy(name = it)) }, placeholder = "Such as Slim", description = "Alternative ${index + 1}")
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
              Chip("Default", on = each.name.isNotBlank() && each.name == default) { draft = draft.copy(defaultChoice = each.name) }
              if (draft.choices.size > 1) Button("Remove", { draft = draft.copy(choices = draft.choices.filterIndexed { i, _ -> i != index }) }, Modifier.semantics { contentDescription = "Remove alternative ${index + 1}" })
            }
          }
        }
      }
      for (job in version.jobs) {
        val other = others.deciding(job.name)
        Box(Modifier.width((ALTERNATIVE + Space.m) * draft.choices.size).height(1.dp).background(Ink.hover))
        Row(Modifier.height(GRID_ROW), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
          draft.choices.forEachIndexed { index, each ->
            val on = job.name in each.jobs
            Box(Modifier.width(ALTERNATIVE)) {
              Box(
                Modifier.alpha(if (other != null) 0.3f else 1f).clip(RoundedCornerShape(6.dp))
                  .then(if (other != null) Modifier else Modifier.clickable(role = Role.Checkbox) { alter(index, each.copy(jobs = if (on) each.jobs - job.name else each.jobs + job.name)) })
                  .semantics { contentDescription = (if (on) "Ticked: " else "Not ticked: ") + "${job.name} for alternative ${index + 1}" }
                  .padding(8.dp),
              ) { Tick(on) }
            }
          }
        }
      }
    }
  }
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    Button(if (choice == null) "Add choice" else "Save choice", { sink(Event.SaveChoice(choice?.name, draft.copy(name = draft.name.trim(), defaultChoice = default))) }, kind = ButtonKind.Primary, enabled = named && !state.saving && draft != start)
    Button("Add an alternative", { draft = draft.copy(choices = draft.choices + ShapeChoice("", emptyList())) })
    if (choice != null) {
      Button(if (confirming) "Really delete ${choice.name}?" else "Delete choice", { if (confirming) sink(Event.DeleteChoice(choice.name)) else confirming = true }, enabled = !state.saving)
    }
    if (!named) Text("Name the choice and each alternative first.", style = Type.muted)
  }
}

/** More than this many, and a list gets a search instead of showing everything. */
private const val MANY = 8
