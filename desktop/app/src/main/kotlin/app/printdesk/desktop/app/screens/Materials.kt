package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.CatalogLine
import app.printdesk.desktop.CatalogPlan
import app.printdesk.desktop.addFromCatalog
import app.printdesk.desktop.app.Command
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.Toolbar
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Field
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Select
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tick
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.desktop.planCatalog
import app.printdesk.model.Color
import app.printdesk.model.Material
import app.printdesk.model.Preset
import app.printdesk.model.PresetKind
import app.printdesk.model.Printer
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveMaterial
import com.slack.circuit.runtime.CircuitUiEvent
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The materials the shop prints with and the colors each comes in, with Bambu's own colors a few clicks away. */
data object MaterialsScreen : Screen {
  data class State(
    val loading: Boolean,
    val materials: List<Material>,
    val colors: List<Color>,
    val printers: List<Printer>,
    /** The filament presets on the server that fit each printer, by printer id. */
    val profiles: Map<String, List<Preset>>,
    /** Bambu's product lines, from the slicer. Empty with [catalogError] set when there is no slicer. */
    val catalog: List<CatalogLine>,
    val catalogError: String?,
    /** What adding the chosen line would do. */
    val plan: CatalogPlan?,
    /** The material made last, so the screen can turn to it. */
    val created: String?,
    val busy: String?,
    val results: List<String>,
    val error: String?,
    val eventSink: (Event) -> Unit,
  ) : CircuitUiState

  sealed interface Event : CircuitUiEvent {
    data class SaveMaterial(val id: String?, val name: String, val type: String, val presets: Map<String, String>) : Event
    data class DeleteMaterial(val id: String) : Event
    data class SaveColor(val id: String?, val name: String, val hex: String, val materialId: String?) : Event
    data class DeleteColor(val id: String) : Event
    data class Line(val name: String) : Event
    /** Add these colors of the chosen line, by Bambu's names. */
    data class AddFromCatalog(val names: Set<String>) : Event
  }
}

class MaterialsPresenter(private val navigator: Navigator, private val services: Services) : Presenter<MaterialsScreen.State> {
  private class Found(val materials: List<Material>, val colors: List<Color>, val printers: List<Printer>, val presets: List<Preset>)

  @Composable
  override fun present(): MaterialsScreen.State {
    val session = services.session ?: return MaterialsScreen.State(false, emptyList(), emptyList(), emptyList(), emptyMap(), emptyList(), null, null, null, null, emptyList(), "Not connected.") {}
    var found by remember { mutableStateOf<Found?>(null) }
    var catalog by remember { mutableStateOf(emptyList<CatalogLine>()) }
    var catalogError by remember { mutableStateOf<String?>(null) }
    var line by remember { mutableStateOf<String?>(null) }
    var created by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf(emptyList<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var load by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
      try {
        catalog = withContext(services.io) { services.catalog() }
      } catch (e: Exception) {
        catalogError = e.message ?: "Bambu Studio's colors could not be read."
      }
    }

    LaunchedEffect(load) {
      try {
        found = withContext(services.io) {
          val server = session.materials
          Found(server.materials().sortedBy { it.name.lowercase() }, server.colors(), server.printers(), server.presets())
        }
        loadError = null
      } catch (e: Exception) {
        loadError = e.message ?: "The materials could not be read."
      }
    }

    LaunchedEffect(Unit) {
      services.commands.collect { command ->
        when (command) {
          Command.Reload -> load++
          Command.Back -> navigator.resetRoot(ProjectsScreen)
          Command.Primary -> services.chrome.act()
          Command.Presets -> navigator.resetRoot(PresetsScreen)
          Command.Disconnect -> {
            services.store.forget()
            services.session = null
            navigator.resetRoot(ConnectScreen)
          }
        }
      }
    }

    val current = found
    val chosenLine = catalog.firstOrNull { it.name == line } ?: catalog.firstOrNull()
    val plan = remember(current, chosenLine) {
      if (current == null || chosenLine == null) null else planCatalog(chosenLine, current.materials, current.colors, current.printers, current.presets)
    }
    val profiles = remember(current) {
      val machines = current?.presets.orEmpty().filter { it.kind == PresetKind.MACHINE }.associate { it.id to it.name }
      val filaments = current?.presets.orEmpty().filter { it.kind == PresetKind.FILAMENT }.sortedBy { it.name.lowercase() }
      current?.printers.orEmpty().associate { printer ->
        val machine = machines[printer.machinePreset]
        printer.id to filaments.filter { it.compatiblePrinters.isEmpty() || machine in it.compatiblePrinters }
      }
    }

    /** Does one change on the server, says how it went, and looks again. */
    fun change(doing: String, work: () -> List<String>) {
      if (busy != null) return
      busy = doing
      scope.launch {
        error = null
        try {
          results = withContext(services.io) { work() }
        } catch (e: Exception) {
          results = emptyList()
          error = "Not done: ${e.message ?: e::class.simpleName}"
        }
        busy = null
        load++
      }
    }

    return MaterialsScreen.State(
      loading = current == null && loadError == null,
      materials = current?.materials.orEmpty(),
      colors = current?.colors.orEmpty(),
      printers = current?.printers.orEmpty(),
      profiles = profiles,
      catalog = catalog,
      catalogError = catalogError,
      plan = plan,
      created = created,
      busy = busy,
      results = results,
      error = error ?: loadError,
    ) { event ->
      val server = session.materials
      when (event) {
        is MaterialsScreen.Event.Line -> line = event.name
        is MaterialsScreen.Event.SaveMaterial -> change("Saving…") {
          val saved = server.saveMaterial(event.id, SaveMaterial(event.name.trim(), event.type.trim(), event.presets))
          if (event.id == null) created = saved.id
          listOf(if (event.id == null) "Added ${saved.name}." else "Saved ${saved.name}.")
        }
        is MaterialsScreen.Event.DeleteMaterial -> change("Deleting…") {
          server.deleteMaterial(event.id)
          listOf("Deleted ${current?.materials?.firstOrNull { it.id == event.id }?.name ?: "the material"}.")
        }
        is MaterialsScreen.Event.SaveColor -> change("Saving…") {
          val saved = server.saveColor(event.id, SaveColor(event.name.trim(), event.hex.trim(), event.materialId))
          listOf(if (event.id == null) "Added ${saved.name}." else "Saved ${saved.name}.")
        }
        is MaterialsScreen.Event.DeleteColor -> change("Deleting…") {
          server.deleteColor(event.id)
          listOf("Deleted ${current?.colors?.firstOrNull { it.id == event.id }?.name ?: "the color"}.")
        }
        is MaterialsScreen.Event.AddFromCatalog -> plan?.let { planned ->
          change("Adding ${count(event.names.size, "color")}…") {
            val result = addFromCatalog(server, planned, event.names)
            listOf("Added ${count(result.added.size, "color")} to ${result.material.name}.") + result.failures
          }
        }
      }
    }
  }
}

/** What the right-hand pane is showing. */
private sealed interface Showing {
  data class Of(val materialId: String) : Showing
  data object Loose : Showing
  data object New : Showing
  data object Catalog : Showing
}

@Composable
fun MaterialsUi(state: MaterialsScreen.State, modifier: Modifier = Modifier) {
  var picked by remember { mutableStateOf<Showing?>(null) }
  // Per line, the colors the user has unticked; everything else new is added.
  val unticked = remember { mutableStateMapOf<String, Set<String>>() }
  LaunchedEffect(state.created) { state.created?.let { picked = Showing.Of(it) } }
  // Where the screen opens is settled once, so that adding a first material does not pull the view away.
  LaunchedEffect(state.loading) {
    if (!state.loading && picked == null) picked = state.materials.firstOrNull()?.let { Showing.Of(it.id) } ?: Showing.Catalog
  }

  val loose = state.colors.filter { color -> state.materials.none { it.id == color.materialId } }
  val fallback = state.materials.firstOrNull()?.let { Showing.Of(it.id) } ?: Showing.Catalog
  val showing = when (val want = picked) {
    null -> fallback
    is Showing.Of -> if (state.materials.any { it.id == want.materialId }) want else fallback
    Showing.Loose -> if (loose.isEmpty()) fallback else want
    else -> want
  }
  val plan = state.plan
  val toAdd = if (showing == Showing.Catalog && plan != null) {
    plan.entries.filter { it.existing == null && it.color.name !in unticked[plan.line.name].orEmpty() }.map { it.color.name }.toSet()
  } else {
    emptySet()
  }
  Toolbar(
    "Materials",
    note = state.busy,
    action = if (showing != Showing.Catalog || plan == null) null else if (toAdd.isEmpty()) "Nothing to add" else "Add ${count(toAdd.size, "color")}",
    enabled = toAdd.isNotEmpty() && state.busy == null,
    onAction = { state.eventSink(MaterialsScreen.Event.AddFromCatalog(toAdd)) },
  )
  if (state.loading || (state.error != null && state.materials.isEmpty() && state.colors.isEmpty() && state.plan == null)) {
    Column(modifier.fillMaxSize().padding(Space.l)) {
      state.error?.let { Notice(listOf(it), Tone.Bad) } ?: Text("Reading the server's materials and colors…", style = Type.muted)
    }
    return
  }
  Row(modifier.fillMaxSize()) {
    Column(Modifier.width(250.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(Space.m), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text("MATERIALS", Modifier.padding(horizontal = Space.s), style = Type.label)
      if (state.materials.isEmpty()) Text("None yet. Add Bambu's colors, or make a material of your own.", Modifier.padding(horizontal = Space.s), style = Type.muted)
      for (material in state.materials) {
        val colors = state.colors.count { it.materialId == material.id }
        val missing = state.printers.filter { it.id !in material.presets }
        val standing = if (missing.isEmpty()) count(colors, "color") to Ink.muted else "no profile for ${missing.joinToString(", ") { it.name }}" to Ink.warn
        Pick(material.name, material.type, standing, selected = showing == Showing.Of(material.id)) { picked = Showing.Of(material.id) }
      }
      if (loose.isNotEmpty()) Pick("Colors with no material", null, count(loose.size, "color") to Ink.warn, selected = showing == Showing.Loose) { picked = Showing.Loose }
      Button("+ Add Bambu colors…", { picked = Showing.Catalog }, Modifier.fillMaxWidth())
      Button("+ New material", { picked = Showing.New }, Modifier.fillMaxWidth())
    }
    Divider(vertical = true)
    Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
      Box(Modifier.height(Space.xs))
      state.error?.let { Notice(listOf(it), Tone.Bad) }
      if (state.results.isNotEmpty()) Notice(state.results, if (state.results.size > 1) Tone.Warning else Tone.Good)
      when (showing) {
        Showing.Catalog -> CatalogPane(state, unticked)
        Showing.New -> NewMaterial(state)
        Showing.Loose -> {
          Text("Colors with no material", style = Type.title)
          Text("A color needs a material before it can be printed. These were made without one; they can be given one in the web app.", style = Type.muted)
          ColorList(loose, null, state)
        }
        is Showing.Of -> state.materials.firstOrNull { it.id == showing.materialId }?.let { MaterialPane(it, state) }
      }
    }
  }
}

@Composable
private fun NewMaterial(state: MaterialsScreen.State) {
  var name by remember { mutableStateOf("") }
  var type by remember { mutableStateOf("") }
  Text("New material", style = Type.title)
  Text("A material is one kind of filament you buy, such as a maker's PLA. Its colors and the profile each printer prints it with hang off it.", style = Type.muted)
  Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
    Field("Name", name, { name = it }, Modifier.weight(1f), placeholder = "Overture PLA Pro", description = "New material name")
    Field("Type", type, { type = it }, Modifier.width(140.dp), placeholder = "PLA", description = "New material type")
    Button("Create material", { state.eventSink(MaterialsScreen.Event.SaveMaterial(null, name, type, emptyMap())) }, kind = ButtonKind.Primary, enabled = name.isNotBlank() && type.isNotBlank() && state.busy == null)
  }
}

@Composable
private fun ColumnScope.MaterialPane(material: Material, state: MaterialsScreen.State) {
  key(material.id, material.name, material.type) {
    var name by remember { mutableStateOf(material.name) }
    var type by remember { mutableStateOf(material.type) }
    var confirming by remember { mutableStateOf(false) }
    Text(material.name, style = Type.title, maxLines = 1)
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Field("Name", name, { name = it }, Modifier.weight(1f), description = "Material name")
      Field("Type", type, { type = it }, Modifier.width(140.dp), description = "Material type")
      Button("Save", { state.eventSink(MaterialsScreen.Event.SaveMaterial(material.id, name, type, material.presets)) }, enabled = (name.trim() != material.name || type.trim() != material.type) && name.isNotBlank() && type.isNotBlank() && state.busy == null)
      Button(if (confirming) "Really delete?" else "Delete material", { if (confirming) state.eventSink(MaterialsScreen.Event.DeleteMaterial(material.id)) else confirming = true }, enabled = state.busy == null)
    }
  }
  if (state.printers.isEmpty()) {
    Text("No printers yet. Add one under Presets, and each material can then say which profile it prints with there.", style = Type.muted)
  } else {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.l)) {
      for (printer in state.printers) {
        val fits = state.profiles[printer.id].orEmpty()
        val chosen = material.presets[printer.id]
        val options = listOf<Pair<String?, String>>(null to "None") + fits.map { it.id to it.name } + listOfNotNull(chosen?.takeIf { id -> fits.none { it.id == id } }?.let { it to "A preset made for another printer" })
        Select("Profile for ${printer.name}", options, chosen, { picked ->
          val presets = if (picked == null) material.presets - printer.id else material.presets + (printer.id to picked)
          state.eventSink(MaterialsScreen.Event.SaveMaterial(material.id, material.name, material.type, presets))
        })
      }
    }
    if (state.printers.any { it.id !in material.presets }) {
      Text("A printer with no profile here cannot print this material. Profiles come from Presets: send the filament preset, then choose it here.", style = Type.body.copy(color = Ink.warn))
    }
  }
  ColorList(state.colors.filter { it.materialId == material.id }, material.id, state)
}

/** A material's colors: one row to add, then each color with its name and shade to change or delete. */
@Composable
private fun ColumnScope.ColorList(colors: List<Color>, materialId: String?, state: MaterialsScreen.State) {
  var editing by remember { mutableStateOf<String?>(null) }
  var confirming by remember { mutableStateOf<String?>(null) }
  Text("COLORS · ${colors.size}", style = Type.label)
  if (materialId != null) {
    // Emptied when the color has landed; kept when the server refuses it, so nothing typed is lost.
    key(colors.size) {
      var name by remember { mutableStateOf("") }
      var hex by remember { mutableStateOf("") }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Swatch(hex.trim().let { if (it.startsWith("#")) it else "#$it" }, Modifier.size(18.dp))
        Field("", name, { name = it }, Modifier.weight(1f), placeholder = "New color, such as Forest Green", description = "New color name")
        Field("", hex, { hex = it }, Modifier.width(120.dp), placeholder = "#1B1B1D", description = "New color shade")
        Button("Add color", { state.eventSink(MaterialsScreen.Event.SaveColor(null, name, shade(hex), materialId)) }, enabled = name.isNotBlank() && hex.isNotBlank() && state.busy == null)
      }
    }
  }
  LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = Space.l)) {
    items(colors.sortedBy { it.name.lowercase() }, key = { it.id }) { color ->
      Row(Modifier.fillMaxWidth().padding(horizontal = Space.s, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        if (editing == color.id) {
          var name by remember(color.id) { mutableStateOf(color.name) }
          var hex by remember(color.id) { mutableStateOf(color.hex) }
          Swatch(shade(hex), Modifier.size(18.dp))
          Field("", name, { name = it }, Modifier.weight(1f), description = "Name of ${color.name}")
          Field("", hex, { hex = it }, Modifier.width(120.dp), description = "Shade of ${color.name}")
          Button("Save", { editing = null; state.eventSink(MaterialsScreen.Event.SaveColor(color.id, name, shade(hex), color.materialId)) }, Modifier.semantics { contentDescription = "Save ${color.name}" }, kind = ButtonKind.Primary, enabled = name.isNotBlank() && hex.isNotBlank() && state.busy == null)
          Button("Cancel", { editing = null })
        } else {
          Swatch(color.hex, Modifier.size(18.dp))
          Text(color.name, Modifier.weight(1f), maxLines = 1)
          Text(color.hex, style = Type.mono.copy(color = Ink.muted))
          Button("Edit", { editing = color.id; confirming = null }, Modifier.semantics { contentDescription = "Edit ${color.name}" })
          Button(
            if (confirming == color.id) "Really delete?" else "Delete",
            { if (confirming == color.id) { confirming = null; state.eventSink(MaterialsScreen.Event.DeleteColor(color.id)) } else confirming = color.id },
            Modifier.semantics { contentDescription = "Delete ${color.name}" },
            enabled = state.busy == null,
          )
        }
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.hover))
    }
  }
}

/** A shade as the server wants it: with its hash sign. */
private fun shade(typed: String) = typed.trim().let { if (it.isEmpty() || it.startsWith("#")) it else "#$it" }

/** Bambu's colors, a line at a time, with ticks. */
@Composable
private fun ColumnScope.CatalogPane(state: MaterialsScreen.State, unticked: MutableMap<String, Set<String>>) {
  Text("Add Bambu colors", style = Type.title)
  state.catalogError?.let {
    Notice(listOf(it, "Bambu's colors are read from Bambu Studio, so it has to be installed on this Mac."), Tone.Bad)
    return
  }
  val plan = state.plan ?: return
  val line = plan.line
  val off = unticked[line.name].orEmpty()
  val fresh = plan.entries.filter { it.existing == null }
  Text("Every color Bambu Lab sells, with its exact shade, as Bambu Studio lists them. Pick a line, untick what you do not stock, and add the rest in one go.", style = Type.muted)
  Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
    Select("Filament line", state.catalog.map { it.name to "${it.name} · ${it.colors.size}" }, line.name, { state.eventSink(MaterialsScreen.Event.Line(it)) })
    Button("Tick all", { unticked[line.name] = emptySet() }, enabled = off.isNotEmpty())
    Button("Untick all", { unticked[line.name] = fresh.map { it.color.name }.toSet() }, enabled = fresh.any { it.color.name !in off })
  }
  Text(
    plan.material?.let { "These go into your material ${it.name}, which has ${count(plan.entries.count { entry -> entry.existing != null }, "color")} of this line already." }
      ?: "Adding makes a material named ${line.material}, of type ${line.type}.",
    style = Type.muted,
  )
  if (plan.withoutProfile.isNotEmpty()) {
    Text(
      "The server has no ${line.material} profile for ${plan.withoutProfile.joinToString(" or ") { it.name }}. The colors can be added now; to print them there, send that filament from Presets (under All built in) and choose it on the material.",
      style = Type.body.copy(color = Ink.warn),
    )
  }
  if (line.twoTone > 0) Text("${count(line.twoTone, "two-tone spool")} of this line ${if (line.twoTone == 1) "is" else "are"} left out: a color here is one shade.", style = Type.muted)
  LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = Space.l)) {
    items(plan.entries, key = { it.color.name }) { entry ->
      val there = entry.existing != null
      val on = !there && entry.color.name !in off
      Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
          .then(if (there) Modifier else Modifier.clickable(role = Role.Checkbox) { unticked[line.name] = if (on) off + entry.color.name else off - entry.color.name })
          .semantics { contentDescription = (if (there) "Already added: " else if (on) "Ticked: " else "Not ticked: ") + entry.color.name }
          .padding(horizontal = Space.s, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.m),
      ) {
        if (there) Box(Modifier.size(18.dp)) else Tick(on)
        Swatch(entry.color.hex, Modifier.size(18.dp))
        Text(entry.name, Modifier.weight(1f), style = Type.body.copy(color = if (on || there) Ink.text else Ink.muted), maxLines = 1)
        Text(entry.color.hex, style = Type.mono.copy(color = Ink.muted))
        Text(if (there) "Already added" else if (on) "Will be added" else "", Modifier.width(110.dp), style = Type.body.copy(color = if (there) Ink.ok else Ink.accentText), maxLines = 1)
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.hover))
    }
  }
}
