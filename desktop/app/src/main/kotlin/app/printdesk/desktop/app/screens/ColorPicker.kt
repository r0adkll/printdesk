package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.Field
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Type
import app.printdesk.desktop.matches
import app.printdesk.desktop.shadeOrder
import app.printdesk.model.Material
import app.printdesk.model.Color as Shade

internal fun paint(hex: String): Color = hex.removePrefix("#").takeIf { it.length == 6 }?.toLongOrNull(16)?.let { Color(0xFF000000 or it) } ?: Ink.hover

/**
 * One way to pick a color wherever one is picked (D81): a button showing the color in hand, which
 * opens a dialog with search, material chips and a grid of swatches over [colors].
 */
@Composable
internal fun ColorPick(label: String, colors: List<Shade>, materials: List<Material>, chosen: String?, modifier: Modifier = Modifier, onPick: (String) -> Unit) {
  var open by remember { mutableStateOf(false) }
  val color = colors.firstOrNull { it.id == chosen }
  val shape = RoundedCornerShape(8.dp)
  Row(
    modifier.clip(shape).background(Ink.raised).border(1.dp, Ink.border, shape)
      .clickable(role = Role.Button) { open = true }.semantics(mergeDescendants = true) { contentDescription = label }
      .padding(horizontal = 10.dp, vertical = 7.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s),
  ) {
    Box(Modifier.size(14.dp).clip(CircleShape).background(color?.let { paint(it.hex) } ?: Color.Transparent).border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape))
    Text(color?.name ?: "Choose a color", Modifier.weight(1f, fill = false), maxLines = 1)
    Text("▾", style = Type.muted)
  }
  if (open) ColorPickerDialog(label, colors, materials, chosen, onPick = { open = false; onPick(it) }, onClose = { open = false })
}

@Composable
internal fun ColorPickerDialog(title: String, colors: List<Shade>, materials: List<Material>, chosen: String?, onPick: (String) -> Unit, onClose: () -> Unit) {
  var query by remember { mutableStateOf("") }
  var material by remember { mutableStateOf<String?>(null) }
  var byShade by remember { mutableStateOf(false) }
  val among = materials.filter { each -> colors.any { it.materialId == each.id } }.sortedBy { it.name.lowercase() }
  val shown = colors
    .filter { color -> (material == null || color.materialId == material) && color.matches(materials.firstOrNull { it.id == color.materialId }, query) }
    .sortedWith(if (byShade) compareBy<Shade> { shadeOrder(it.hex) }.thenBy { it.name.lowercase() } else compareBy { it.name.lowercase() })
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

  Dialog(onDismissRequest = onClose) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.width(660.dp).height(560.dp).clip(shape).background(Ink.ground).border(1.dp, Ink.border, shape)) {
      Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = Type.heading, maxLines = 1)
        Button("Close", onClose)
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.border))
      Column(Modifier.padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
          Field(
            "", query, { query = it },
            // Enter takes the first of what is shown, so a few letters and a key is a pick.
            Modifier.weight(1f).focusRequester(focus).onPreviewKeyEvent { event ->
              if (event.type == KeyEventType.KeyDown && event.key == Key.Enter && shown.isNotEmpty()) { onPick(shown.first().id); true } else false
            },
            placeholder = "Search: name, material, shade…", description = "Search colors",
          )
          Segments(listOf(false to "By name", true to "By shade"), byShade) { byShade = it }
        }
        if (among.size > 1) {
          FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("All", on = material == null) { material = null }
            for (each in among) Chip(each.name, on = material == each.id) { material = if (material == each.id) null else each.id }
          }
        }
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.border))
      Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(Space.m)) {
        if (shown.isEmpty()) Text("Nothing matches.", Modifier.padding(Space.l), style = Type.muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
          shown.forEachIndexed { index, color ->
            val on = color.id == chosen
            val tile = RoundedCornerShape(8.dp)
            Column(
              Modifier.width(150.dp).clip(tile).border(1.dp, if (on) Ink.accent else if (index == 0 && query.isNotBlank()) Ink.subtle else Ink.border, tile)
                .clickable(role = Role.RadioButton) { onPick(color.id) }
                .semantics(mergeDescendants = true) { selected = on; contentDescription = "Pick ${color.name}" },
            ) {
              Box(Modifier.fillMaxWidth().height(30.dp).background(paint(color.hex)))
              Column(Modifier.fillMaxWidth().background(Ink.raised).padding(horizontal = 8.dp, vertical = 5.dp)) {
                Text(color.name, maxLines = 1)
                Text(materials.firstOrNull { it.id == color.materialId }?.name ?: "no material", style = Type.label, maxLines = 1)
              }
            }
          }
        }
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.border))
      Text("${shown.size} of ${count(colors.size, "color")} · Enter picks the first", Modifier.padding(horizontal = Space.l, vertical = Space.s), style = Type.label)
    }
  }
}

/**
 * Picks several materials: the same dialog, with a row a material and a tick on the ones chosen.
 * It stays open while materials are ticked and unticked.
 */
@Composable
internal fun MaterialPickerDialog(title: String, materials: List<Material>, colors: List<Shade>, chosen: List<String>, onToggle: (Material) -> Unit, onClose: () -> Unit) {
  var query by remember { mutableStateOf("") }
  var type by remember { mutableStateOf<String?>(null) }
  val types = materials.map { it.type }.distinct().sorted()
  val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
  val shown = materials.filter { each -> (type == null || each.type == type) && words.all { it in "${each.name} ${each.type}".lowercase() } }.sortedBy { it.name.lowercase() }
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

  Dialog(onDismissRequest = onClose) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.width(560.dp).height(520.dp).clip(shape).background(Ink.ground).border(1.dp, Ink.border, shape)) {
      Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = Type.heading, maxLines = 1)
        Button("Done", onClose)
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.border))
      Column(Modifier.padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Field("", query, { query = it }, Modifier.fillMaxWidth().focusRequester(focus), placeholder = "Search: name, type…", description = "Search materials")
        if (types.size > 1) {
          FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("All", on = type == null) { type = null }
            for (each in types) Chip(each, on = type == each) { type = if (type == each) null else each }
          }
        }
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.border))
      Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(Space.s)) {
        if (shown.isEmpty()) Text("Nothing matches.", Modifier.padding(Space.l), style = Type.muted)
        for (each in shown) {
          val on = each.id in chosen
          val has = colors.filter { it.materialId == each.id }
          Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).background(if (on) Ink.accent.copy(alpha = 0.07f) else Color.Transparent)
              .clickable(role = Role.Checkbox) { onToggle(each) }
              .semantics(mergeDescendants = true) { selected = on; contentDescription = (if (on) "Chosen: " else "Not chosen: ") + each.name }
              .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m),
          ) {
            app.printdesk.desktop.app.ui.Tick(on)
            Text(each.name, Modifier.weight(1f), maxLines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) { for (color in has.take(8)) Box(Modifier.size(11.dp).clip(CircleShape).background(paint(color.hex))) }
            Text(count(has.size, "color"), Modifier.width(72.dp), style = Type.label, maxLines = 1)
            Text(each.type, Modifier.width(44.dp), style = Type.muted, maxLines = 1)
          }
        }
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.border))
      Text("${chosen.size} chosen · ${shown.size} of ${count(materials.size, "material")}", Modifier.padding(horizontal = Space.l, vertical = Space.s), style = Type.label)
    }
  }
}
