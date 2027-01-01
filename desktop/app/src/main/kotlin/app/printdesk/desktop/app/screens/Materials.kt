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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.ServerRefusal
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
import app.printdesk.model.CatalogBrand
import app.printdesk.model.CatalogLine
import app.printdesk.model.CatalogLinePlan
import app.printdesk.model.CatalogStatus
import app.printdesk.model.CatalogType
import app.printdesk.model.Color
import app.printdesk.model.Material
import app.printdesk.model.Preset
import app.printdesk.model.PresetKind
import app.printdesk.model.Printer
import app.printdesk.model.SlicerId
import app.printdesk.model.machinePreset
import app.printdesk.model.presets
import app.printdesk.desktop.fits
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveMaterial
import com.slack.circuit.runtime.CircuitUiEvent
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The materials the shop prints with and the colors each comes in, with Bambu's own colors a few clicks away. */
data object MaterialsScreen : Screen {
  data class State(
    val loading: Boolean,
    val materials: List<Material>,
    val colors: List<Color>,
    val printers: List<Printer>,
    /** Each slicer's filament presets on the server that fit each printer, by printer id. */
    val profiles: Map<SlicerId, Map<String, List<Preset>>>,
    /** What the server has of the filament catalog. Null until it has answered. */
    val catalog: CatalogStatus?,
    val catalogError: String?,
    /** Kinds of plastic to narrow the makers by, most common first, and the one chosen. */
    val types: List<CatalogType>,
    val type: String?,
    val brands: List<CatalogBrand>,
    val brand: String?,
    val lines: List<CatalogLine>,
    /** The chosen line's colors, set against what the server already has. */
    val plan: CatalogLinePlan?,
    /** The material made last, so the screen can turn to it. */
    val created: String?,
    val busy: String?,
    val results: List<String>,
    val error: String?,
    val eventSink: (Event) -> Unit,
  ) : CircuitUiState

  sealed interface Event : CircuitUiEvent {
    data class SaveMaterial(val id: String?, val name: String, val type: String, val presets: Map<String, String>, val enginePresets: Map<SlicerId, Map<String, String>>? = null) : Event
    data class DeleteMaterial(val id: String) : Event
    data class SaveColor(val id: String?, val name: String, val hex: String, val materialId: String?) : Event
    data class DeleteColor(val id: String) : Event
    /** Narrow the makers to one kind of plastic, or to all with null. */
    data class Type(val name: String?) : Event
    data class Brand(val id: String) : Event
    data class Line(val id: String) : Event
    /** Add these colors of a line, by the maker's names. */
    data class AddFromCatalog(val lineId: String, val names: Set<String>) : Event
    /** Have the server fetch the catalog. */
    data object FetchCatalog : Event
  }
}

class MaterialsPresenter(private val navigator: Navigator, private val services: Services) : Presenter<MaterialsScreen.State> {
  private class Found(val materials: List<Material>, val colors: List<Color>, val printers: List<Printer>, val presets: List<Preset>)

  @Composable
  override fun present(): MaterialsScreen.State {
    val session = services.session ?: return MaterialsScreen.State(false, emptyList(), emptyList(), emptyList(), emptyMap(), null, null, emptyList(), null, emptyList(), null, emptyList(), null, null, null, emptyList(), "Not connected.") {}
    var found by remember { mutableStateOf<Found?>(null) }
    val server = session.materials
    var status by remember { mutableStateOf<CatalogStatus?>(null) }
    var catalogError by remember { mutableStateOf<String?>(null) }
    var types by remember { mutableStateOf(emptyList<CatalogType>()) }
    var type by remember { mutableStateOf<String?>(null) }
    var brands by remember { mutableStateOf(emptyList<CatalogBrand>()) }
    var brand by remember { mutableStateOf<String?>(null) }
    var lines by remember { mutableStateOf(emptyList<CatalogLine>()) }
    var line by remember { mutableStateOf<String?>(null) }
    var plan by remember { mutableStateOf<CatalogLinePlan?>(null) }
    var created by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf(emptyList<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var load by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    // The catalog is looked at in three steps, each narrowing the next: makers, a maker's lines, a line's colors.
    LaunchedEffect(load, type) {
      try {
        val looked = withContext(services.io) {
          val has = server.catalogStatus()
          Triple(has, if (has.colors > 0) server.catalogTypes(null) else emptyList(), if (has.colors > 0) server.catalogBrands(type) else emptyList())
        }
        status = looked.first
        types = looked.second
        brands = looked.third
        catalogError = null
        // Most shops start from Bambu's own filament.
        if (brands.none { it.id == brand }) brand = (brands.firstOrNull { it.name == "Bambu Lab" } ?: brands.firstOrNull())?.id
      } catch (e: ServerRefusal) {
        catalogError = if (e.status == 404) "This server is older than the app and has no filament catalog yet. Update the server, then reload." else e.message
      } catch (e: Exception) {
        catalogError = e.message ?: "The filament catalog could not be read."
      }
    }
    LaunchedEffect(load, type, brand) {
      val of = brand
      lines = try {
        if (of == null) emptyList() else withContext(services.io) { server.catalogLines(of, type) }
      } catch (e: Exception) {
        emptyList()
      }
      if (lines.none { it.id == line }) line = (lines.firstOrNull { it.name == "PLA Basic" } ?: lines.firstOrNull())?.id
    }
    LaunchedEffect(load, line) {
      val of = line
      plan = try {
        if (of == null) null else withContext(services.io) { server.catalogLine(of) }
      } catch (e: Exception) {
        null
      }
    }

    LaunchedEffect(load, services.live.settings) {
      try {
        found = withContext(services.io) {
          Found(server.materials().sortedBy { it.name.lowercase() }, server.colors(), server.printers(), server.presets())
        }
        loadError = null
      } catch (e: CancellationException) {
        throw e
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
          Command.Machines -> navigator.resetRoot(MachinesScreen)
          Command.MoveProjectUp, Command.MoveProjectDown -> Unit // The sidebar's.
          Command.Disconnect -> {
            services.disconnect()
            navigator.resetRoot(ConnectScreen)
          }
        }
      }
    }

    val current = found
    val profiles = remember(current) {
      val machines = current?.presets.orEmpty().filter { it.kind == PresetKind.MACHINE }.associateBy { it.id }
      val filaments = current?.presets.orEmpty().filter { it.kind == PresetKind.FILAMENT }.sortedBy { it.name.lowercase() }
      SlicerId.all.associateWith { slicer ->
        current?.printers.orEmpty().associate { printer -> printer.id to filaments.filter { it.flavor == slicer.text && it.fits(machines[printer.machinePreset(slicer)]) } }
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
      catalog = status,
      catalogError = catalogError,
      types = types,
      type = type,
      brands = brands,
      brand = brand,
      lines = lines,
      plan = plan?.takeIf { it.line.id == line },
      created = created,
      busy = busy,
      results = results,
      error = error ?: loadError,
    ) { event ->
      when (event) {
        is MaterialsScreen.Event.Type -> type = event.name
        is MaterialsScreen.Event.Brand -> brand = event.id
        is MaterialsScreen.Event.Line -> line = event.id
        MaterialsScreen.Event.FetchCatalog -> change("Fetching the catalog…") {
          val fetched = server.refreshCatalog()
          listOf("Fetched the catalog: ${count(fetched.brands, "maker")} and ${count(fetched.colors, "color")}.")
        }
        is MaterialsScreen.Event.SaveMaterial -> change("Saving…") {
          val saved = server.saveMaterial(event.id, SaveMaterial(event.name.trim(), event.type.trim(), event.presets, event.enginePresets))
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
        is MaterialsScreen.Event.AddFromCatalog -> change("Adding ${count(event.names.size, "color")}…") {
          val result = server.addCatalogColors(event.lineId, event.names.toList())
          listOf("Added ${count(result.added.size, "color")} to ${result.material.name}.") + result.failures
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
  val fallback = state.materials.firstOrNull()?.let { Showing.Of(it.id) } ?: Showing.New
  val showing = when (val want = picked) {
    null -> state.materials.firstOrNull()?.let { Showing.Of(it.id) } ?: Showing.Catalog
    is Showing.Of -> if (state.materials.any { it.id == want.materialId }) want else fallback
    Showing.Loose -> if (loose.isEmpty()) fallback else want
    else -> want
  }
  val plan = state.plan
  val toAdd = if (showing == Showing.Catalog && plan != null) {
    plan.colors.filter { it.colorId == null && it.name !in unticked[plan.line.id].orEmpty() }.map { it.name }.toSet()
  } else {
    emptySet()
  }
  Toolbar(
    *(if (showing == Showing.Catalog) arrayOf("Materials", "Catalog") else arrayOf("Materials")),
    note = state.busy,
    action = if (showing != Showing.Catalog || plan == null) null else if (toAdd.isEmpty()) "Nothing to add" else "Add ${count(toAdd.size, "color")}",
    enabled = toAdd.isNotEmpty() && state.busy == null,
    onAction = { plan?.let { state.eventSink(MaterialsScreen.Event.AddFromCatalog(it.line.id, toAdd)) } },
  )
  if (state.loading || (state.error != null && state.materials.isEmpty() && state.colors.isEmpty() && state.catalog == null)) {
    Column(modifier.fillMaxSize().padding(Space.l)) {
      state.error?.let { Notice(listOf(it), Tone.Bad) } ?: Text("Reading the server's materials and colors…", style = Type.muted)
    }
    return
  }
  if (showing == Showing.Catalog) {
    // The catalog gets the whole width: makers, a maker's lines, a line's colors.
    CatalogBrowser(state, unticked, modifier) { picked = fallback }
    return
  }
  Row(modifier.fillMaxSize()) {
    Column(Modifier.width(250.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(Space.m), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text("MATERIALS", Modifier.padding(horizontal = Space.s), style = Type.label)
      if (state.materials.isEmpty()) Text("None yet. Add colors from the catalog, or make a material of your own.", Modifier.padding(horizontal = Space.s), style = Type.muted)
      for (material in state.materials) {
        val colors = state.colors.count { it.materialId == material.id }
        val missing = state.printers.filter { printer -> SlicerId.all.none { printer.id in material.presets(it) } }
        val standing = if (missing.isEmpty()) count(colors, "color") to Ink.muted else "no profile for ${missing.joinToString(", ") { it.name }}" to Ink.warn
        Pick(material.name, material.type, standing, selected = showing == Showing.Of(material.id)) { picked = Showing.Of(material.id) }
      }
      if (loose.isNotEmpty()) Pick("Colors with no material", null, count(loose.size, "color") to Ink.warn, selected = showing == Showing.Loose) { picked = Showing.Loose }
      Button("+ Add from the catalog…", { picked = Showing.Catalog }, Modifier.fillMaxWidth())
      Button("+ New material", { picked = Showing.New }, Modifier.fillMaxWidth())
    }
    Divider(vertical = true)
    Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
      Box(Modifier.height(Space.xs))
      state.error?.let { Notice(listOf(it), Tone.Bad) }
      if (state.results.isNotEmpty()) Notice(state.results, if (state.results.size > 1) Tone.Warning else Tone.Good)
      when (showing) {
        Showing.Catalog -> Unit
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
    // Until a printer can be sliced for with another slicer there is nothing to choose between.
    var slicer by remember { mutableStateOf(SlicerId.BAMBU) }
    val profiles = material.presets(slicer)
    if (state.printers.any { it.enginePresets.isNotEmpty() } || material.enginePresets.isNotEmpty()) Row { Segments(SlicerId.all.map { it to "${it.label} profiles" }, slicer) { slicer = it } }
    Row(horizontalArrangement = Arrangement.spacedBy(Space.l)) {
      for (printer in state.printers) {
        val fits = state.profiles[slicer]?.get(printer.id).orEmpty()
        val chosen = profiles[printer.id]
        val options = listOf<Pair<String?, String>>(null to "None") + fits.map { it.id to it.name } + listOfNotNull(chosen?.takeIf { id -> fits.none { it.id == id } }?.let { it to "A preset made for another printer" })
        Select("Profile for ${printer.name}", options, chosen, { picked ->
          val presets = if (picked == null) profiles - printer.id else profiles + (printer.id to picked)
          state.eventSink(
            if (slicer == SlicerId.BAMBU) MaterialsScreen.Event.SaveMaterial(material.id, material.name, material.type, presets)
            else MaterialsScreen.Event.SaveMaterial(material.id, material.name, material.type, material.presets, material.enginePresets + (slicer to presets)),
          )
        })
      }
    }
    if (state.printers.any { it.id !in profiles }) {
      Text("A printer with no profile here cannot print this material${if (slicer == SlicerId.BAMBU) "" else " from ${slicer.label}"}. Profiles come from Presets: send the filament preset, then choose it here.", style = Type.body.copy(color = Ink.warn))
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

/**
 * The filament catalog, browsed left to right: makers, the chosen maker's lines, the chosen line's
 * colors with ticks. The kinds of plastic across the top narrow the makers and their lines.
 */
@Composable
private fun CatalogBrowser(state: MaterialsScreen.State, unticked: MutableMap<String, Set<String>>, modifier: Modifier, onBack: () -> Unit) {
  var find by remember { mutableStateOf("") }
  Column(modifier.fillMaxSize()) {
    Column(Modifier.padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Button("‹ Materials", onBack)
        Text("Add colors from the catalog", style = Type.title)
      }
      state.error?.let { Notice(listOf(it), Tone.Bad) }
      if (state.results.isNotEmpty()) Notice(state.results, if (state.results.size > 1) Tone.Warning else Tone.Good)
      val catalog = state.catalog
      when {
        state.catalogError != null -> Notice(listOf(state.catalogError), Tone.Bad)
        catalog == null -> Text("Asking the server for its catalog…", style = Type.muted)
        catalog.colors == 0 -> {
          Notice(listOf("The server has not fetched the filament catalog yet. It is a public list of makers, their filament lines and each line's colors, downloaded once and refreshed weekly."), Tone.Plain)
          Row { Button("Fetch the catalog", { state.eventSink(MaterialsScreen.Event.FetchCatalog) }, kind = ButtonKind.Primary, enabled = state.busy == null) }
        }
        else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
          Chip("All plastics", state.type == null) { state.eventSink(MaterialsScreen.Event.Type(null)) }
          // The common ones as chips; a chosen rarer one joins them.
          for (type in (state.types.take(7).map { it.name } + listOfNotNull(state.type)).distinct()) {
            Chip(type, state.type == type) { state.eventSink(MaterialsScreen.Event.Type(type)) }
          }
          if (state.types.size > 7) {
            Select("", listOf<Pair<String?, String>>(null to "More") + state.types.drop(7).map { it.name to "${it.name} · ${it.lines}" }, null, { it?.let { name -> state.eventSink(MaterialsScreen.Event.Type(name)) } })
          }
        }
      }
    }
    if (state.catalogError != null || state.catalog == null || state.catalog.colors == 0) return
    Divider()
    Row(Modifier.weight(1f)) {
      Column(Modifier.width(200.dp).fillMaxHeight().background(Ink.sunken)) {
        Field("", find, { find = it }, Modifier.padding(Space.s), placeholder = "Find a maker", description = "Find a maker")
        val words = find.trim().lowercase()
        LazyColumn(contentPadding = PaddingValues(horizontal = Space.s, vertical = 2.dp)) {
          items(state.brands.filter { words.isEmpty() || words in it.name.lowercase() }, key = { it.id }) { brand ->
            BrowseRow(brand.name, count(brand.lines, "line"), selected = brand.id == state.brand, description = "Maker: ${brand.name}") { state.eventSink(MaterialsScreen.Event.Brand(brand.id)) }
          }
        }
      }
      Divider(vertical = true)
      Column(Modifier.width(220.dp).fillMaxHeight()) {
        Text("LINES", Modifier.padding(start = Space.m, top = Space.m, bottom = Space.s), style = Type.label)
        if (state.lines.isEmpty()) Text("Nothing of that plastic from this maker.", Modifier.padding(horizontal = Space.m), style = Type.muted)
        LazyColumn(contentPadding = PaddingValues(horizontal = Space.s, vertical = 2.dp)) {
          items(state.lines, key = { it.id }) { line ->
            BrowseRow(
              line.name, "${line.type} · ${count(line.colors, "color")}" + if (line.discontinued) " · no longer made" else "",
              selected = line.id == state.plan?.line?.id, description = "Line: ${line.name}",
            ) { state.eventSink(MaterialsScreen.Event.Line(line.id)) }
          }
        }
      }
      Divider(vertical = true)
      Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Box(Modifier.height(Space.s))
        state.plan?.let { LineColors(it, state, unticked) } ?: Text("Pick a maker and a line to see its colors.", style = Type.muted)
      }
    }
    Divider()
    Text(state.catalog.attribution + (state.catalog.version?.let { " Release $it." } ?: ""), Modifier.padding(horizontal = Space.l, vertical = 6.dp), style = Type.label, maxLines = 1)
  }
}

/** One maker or one line in the catalog's lists. */
@Composable
private fun BrowseRow(title: String, detail: String, selected: Boolean, description: String, onClick: () -> Unit) {
  Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(if (selected) Ink.accent.copy(alpha = 0.10f) else androidx.compose.ui.graphics.Color.Transparent)
      .clickable(role = Role.Tab, onClick = onClick)
      .semantics { this.selected = selected; contentDescription = description }
      .padding(horizontal = 10.dp, vertical = 6.dp),
  ) {
    Text(title, style = Type.body.copy(color = if (selected) Ink.accentText else Ink.text), maxLines = 1)
    Text(detail, style = Type.muted, maxLines = 1)
  }
}

/** A line's colors with ticks, and what adding them will do. */
@Composable
private fun ColumnScope.LineColors(plan: CatalogLinePlan, state: MaterialsScreen.State, unticked: MutableMap<String, Set<String>>) {
  val line = plan.line
  val off = unticked[line.id].orEmpty()
  val fresh = plan.colors.filter { it.colorId == null }
  val there = plan.colors.size - fresh.size
  Text(plan.materialName, style = Type.heading, maxLines = 1)
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    Button("Tick all", { unticked[line.id] = emptySet() }, enabled = off.isNotEmpty())
    Button("Untick all", { unticked[line.id] = fresh.map { it.name }.toSet() }, enabled = fresh.any { it.name !in off })
  }
  Text(
    if (plan.materialId != null) "These go into your material ${plan.materialName}, which has ${count(there, "color")} of this line already." else "Adding makes a material named ${plan.materialName}, of type ${line.type}.",
    style = Type.muted,
  )
  if (plan.printersWithoutProfile.isNotEmpty()) {
    Text(
      "The server has no ${plan.materialName} profile for ${plan.printersWithoutProfile.joinToString(" or ")}. The colors can be added now; choose a profile on the material before printing them there.",
      style = Type.body.copy(color = Ink.warn),
    )
  }
  if (plan.leftOut > 0) Text("${count(plan.leftOut, "color")} of this line ${if (plan.leftOut == 1) "is" else "are"} left out: the catalog gives no single shade for ${if (plan.leftOut == 1) "it" else "them"}.", style = Type.muted)
  LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = Space.l)) {
    items(plan.colors, key = { it.name }) { color ->
      val has = color.colorId != null
      val on = !has && color.name !in off
      Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
          .then(if (has) Modifier else Modifier.clickable(role = Role.Checkbox) { unticked[line.id] = if (on) off + color.name else off - color.name })
          .semantics { contentDescription = (if (has) "Already added: " else if (on) "Ticked: " else "Not ticked: ") + color.name }
          .padding(horizontal = Space.s, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.m),
      ) {
        // A color the material already has shows a plain check where the others have a box to tick.
        if (has) Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) { Text("✓", style = Type.body.copy(color = Ink.ok)) } else Tick(on)
        Swatch(color.hex, Modifier.size(18.dp))
        Column(Modifier.weight(1f)) {
          Text(color.nameHere, style = Type.body.copy(color = if (on || has) Ink.text else Ink.muted), maxLines = 1)
          if (has) Text("already in the material", style = Type.label) else if (color.discontinued) Text("no longer made", style = Type.label)
        }
        Text(color.hex, style = Type.mono.copy(color = Ink.muted))
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.hover))
    }
  }
}
