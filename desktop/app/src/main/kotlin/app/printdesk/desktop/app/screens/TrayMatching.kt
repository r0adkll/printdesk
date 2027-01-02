package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.status.LanSendPlan
import app.printdesk.status.LoadedSlot
import app.printdesk.status.LoadedUnit
import app.printdesk.status.PlannedFilament
import app.printdesk.status.TrayOption
import app.printdesk.status.TrayPlace

// Which tray each filament of a print comes from (D123): a card for each, and the machine's AMS drawn
// once below, which becomes the picker. `web/src/components/trayMatching.tsx` is the same.
// What can be used for what is the server's to say; nothing here works it out.

internal val PlannedFilament.name get() = colorName ?: colorHex

internal val PlannedFilament.chosen: TrayOption? get() = options.firstOrNull { it.tray == tray }

private val TrayOption.canPick get() = canUse || swapWith != null

/** A known material in another color, and not a spool nothing is known of. */
private val TrayOption.isOtherColor get() = canUse && warning != null && material != null

/** Closed by hand, where no filament is being chosen for. */
private const val NOBODY = 0

/** [byHand] are the filaments whose tray a person picked. A swap picks two at once. */
@Composable
internal fun TrayMatching(plan: LanSendPlan, machine: String, byHand: Set<Int>, lost: String?, enabled: Boolean, onPick: (Map<Int, TrayPlace>) -> Unit, onReset: () -> Unit) {
  val filaments = plan.filaments
  // Until someone says otherwise it is the first that has no tray yet and could have one.
  var asked by remember { mutableStateOf<Int?>(null) }
  val open = filaments.firstOrNull { if (asked == null) it.tray == null && it.options.any(TrayOption::canPick) else it.number == asked }?.takeIf { enabled }
  val cards = remember { mutableMapOf<Int, FocusRequester>() }
  val first = remember { FocusRequester() }
  LaunchedEffect(asked) { if (asked != null && asked != NOBODY) runCatching { first.requestFocus() } }
  fun close() {
    open?.let { runCatching { cards[it.number]?.requestFocus() } }
    asked = NOBODY
  }

  Column(
    Modifier.onKeyEvent { event -> (open != null && event.key == Key.Escape && event.type == KeyEventType.KeyDown).also { if (it) close() } },
    verticalArrangement = Arrangement.spacedBy(Space.m),
  ) {
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("FILAMENTS AND THEIR TRAYS", Modifier.weight(1f), style = Type.label)
      if (byHand.isNotEmpty()) Button("Reset to automatic", { asked = null; onReset() }, enabled = enabled)
    }
    toLoad(filaments, machine)?.let { Notice(it, Tone.Warning) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)) {
      for (filament in filaments) {
        FilamentCard(filament, plan.slot(filament.tray), filament.number in byHand, isOpen = filament == open, enabled, cards.getOrPut(filament.number) { FocusRequester() }) {
          asked = if (filament == open) NOBODY else filament.number
        }
      }
    }
    for (filament in filaments) (filament.problem.takeIf { !filament.needsLoading } ?: filament.chosen?.warning)?.let { Text(it, style = Type.body.copy(color = Ink.warn)) }
    lost?.let { Text(it, style = Type.body.copy(color = Ink.warn)) }

    var pointed by remember(open?.number) { mutableStateOf<TrayPlace?>(null) }
    if (plan.loaded.isNotEmpty()) {
      Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
        if (open == null) {
          Text("LOADED IN ${machine.uppercase()}", Modifier.weight(1f), style = Type.label, maxLines = 1)
        } else {
          Text("Choose the tray for ${open.name} (filament ${open.number}, ${open.materialType})", Modifier.weight(1f), style = Type.heading, maxLines = 1)
          Button("Close trays", ::close)
        }
      }
      AmsPicture(
        plan.loaded, usedBy = { place -> filaments.filter { it.tray == place }.map { it.number } },
        picking = open?.let { filament ->
          Picking(filament, first, onPoint = { pointed = it }) { option ->
            cards[filament.number]?.let { runCatching { it.requestFocus() } }
            asked = null
            val other = option.swapWith
            val mine = filament.tray
            onPick(if (other != null && mine != null) mapOf(filament.number to option.tray, other to mine) else mapOf(filament.number to option.tray))
          }
        },
      )
    }
    if (open != null) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      for (option in open.options) option.why()?.let { Text(it, style = if (option.tray == pointed) Type.body else Type.muted) }
    }
  }
}

private fun LanSendPlan.slot(place: TrayPlace?) = place?.let { loaded.flatMap(LoadedUnit::slots).firstOrNull { it.tray == place } }

/** What has to be put in the machine, if anything. */
private fun toLoad(filaments: List<PlannedFilament>, machine: String): List<String>? {
  val missing = filaments.filter { it.needsLoading }.ifEmpty { return null }
  val has = filaments.size - missing.size
  return listOfNotNull(
    "The print needs ${filaments.size} filaments, and $machine has trays for ${if (has == 0) "none" else "$has"} of them.".takeIf { filaments.size > 1 },
    "Load ${missing.map { "${it.materialType} in ${it.name}" }.inWords()}, then Check again.",
  )
}

private fun List<String>.inWords() = if (size < 2) joinToString() else dropLast(1).joinToString() + " and " + last()

/** Why it cannot be used, or what choosing it does to another. */
private fun TrayOption.why(): String? = reason?.let { if (swapWith != null) "$it Choosing it swaps the two." else it }

/** A filament above the tray it comes from. */
@Composable
private fun FilamentCard(filament: PlannedFilament, slot: LoadedSlot?, byHand: Boolean, isOpen: Boolean, enabled: Boolean, focus: FocusRequester, onClick: () -> Unit) {
  val option = filament.chosen
  val shape = RoundedCornerShape(10.dp)
  val interaction = remember { MutableInteractionSource() }
  val hovered by interaction.collectIsHoveredAsState()
  val focused by interaction.collectIsFocusedAsState()
  val canOpen = enabled && filament.options.isNotEmpty()
  Column(
    Modifier.width(CARD).focusRequester(focus).clip(shape).background(if (isOpen) Ink.accent.copy(alpha = 0.07f) else if (hovered && canOpen) Ink.hover else Ink.raised)
      .border(1.dp, if (isOpen) Ink.accent else if (focused) Ink.muted else Ink.border, shape)
      .clickable(interaction, null, enabled = canOpen, role = Role.Button, onClick = onClick)
      .semantics { contentDescription = "Tray for ${filament.name}"; stateDescription = if (isOpen) "Choosing" else if (byHand) "Chosen by you" else "Matched automatically" }.padding(Space.s),
    verticalArrangement = Arrangement.spacedBy(3.dp),
  ) {
    Band(filament.colorHex, "${filament.number}", 40)
    Text(filament.name, style = Type.heading, maxLines = 1)
    Text(listOfNotNull(filament.materialType, filament.grams?.let(::grams)).joinToString(" · "), style = Type.label, maxLines = 1)
    Text("↓", Modifier.fillMaxWidth(), style = Type.heading.copy(color = if (option == null) Ink.warn else Ink.muted, textAlign = TextAlign.Center))
    if (option == null) {
      Band(null, if (filament.options.isEmpty()) "No trays known" else if (filament.needsLoading) "Load ${filament.materialType}" else "Choose a tray", 40, dashed = true)
      Text(if (filament.options.isEmpty()) "" else if (filament.needsLoading) "No tray for it" else "Not matched", style = Type.label.copy(color = Ink.warn), maxLines = 1)
      return@Column
    }
    Band(option.colorHex, if (option.tray.unit == null) "External" else option.name, 40)
    Text(listOfNotNull(option.material ?: "Unknown spool", slot?.left()).joinToString(" · "), style = Type.label.copy(color = Ink.text), maxLines = 1)
    if (option.isOtherColor) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.clip(RoundedCornerShape(3.dp)).border(1.dp, Ink.subtle, RoundedCornerShape(3.dp))) {
          for (hex in listOf(filament.colorHex, option.colorHex)) Box(Modifier.size(13.dp).background(colorOf(hex) ?: Ink.hover))
        }
        Text("Another color", style = Type.label.copy(color = Ink.warn), maxLines = 1)
      }
    } else {
      Text(if (byHand) "Chosen by you" else "Matched automatically", style = Type.label, maxLines = 1)
    }
  }
}

private val CARD = 181.dp

private fun colorOf(hex: String?): Color? = hex?.removePrefix("#")?.take(6)?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }

private fun Color?.ink() = if (this != null && luminance() > 0.35f) Ink.onAccent else Ink.text

/** A bar in a filament's color with its number or tray on it. */
@Composable
private fun Band(hex: String?, words: String, height: Int, dashed: Boolean = false) {
  val color = colorOf(hex)
  val shape = RoundedCornerShape(6.dp)
  Box(
    Modifier.fillMaxWidth().height(height.dp).clip(shape).background(color ?: Ink.ground).then(if (dashed) Modifier.dashes(Ink.warn) else Modifier.border(1.dp, Ink.subtle.copy(alpha = 0.6f), shape)),
    contentAlignment = Alignment.Center,
  ) { Text(words, style = Type.heading.copy(color = if (dashed) Ink.warn else color.ink()), maxLines = 1) }
}

private fun Modifier.dashes(color: Color) = drawBehind {
  drawRoundRect(color, cornerRadius = CornerRadius(6.dp.toPx()), style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
}

private fun LoadedSlot.left() = remainingPercent?.takeIf { !isEmpty }?.let { "$it% left" }

/** Choosing a tray for [filament]. [first] is given the focus. */
internal class Picking(val filament: PlannedFilament, val first: FocusRequester, val onPoint: (TrayPlace?) -> Unit, val onPick: (TrayOption) -> Unit)

/** The machine's AMS units side by side, each with its slots in a row, and the external spool. [usedBy] numbers the filaments that come from a tray. */
@Composable
internal fun AmsPicture(units: List<LoadedUnit>, usedBy: (TrayPlace) -> List<Int>, picking: Picking? = null) {
  val options = picking?.filament?.options.orEmpty()
  val start = (picking?.filament?.chosen ?: options.firstOrNull(TrayOption::canPick))?.tray
  FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)) {
    for (unit in units) {
      val shape = RoundedCornerShape(10.dp)
      Column(Modifier.clip(shape).background(Ink.sunken).border(1.dp, Ink.border, shape).padding(Space.s), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(unit.name, style = Type.label, maxLines = 1)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          for (slot in unit.slots) Slot(slot, usedBy(slot.tray), picking, options.firstOrNull { it.tray == slot.tray }, isStart = slot.tray == start)
        }
      }
    }
  }
}

private val SLOT = 72.dp

@Composable
private fun Slot(slot: LoadedSlot, usedBy: List<Int>, picking: Picking?, option: TrayOption?, isStart: Boolean) {
  val interaction = remember { MutableInteractionSource() }
  val hovered by interaction.collectIsHoveredAsState()
  val focused by interaction.collectIsFocusedAsState()
  val isMine = picking != null && picking.filament.tray == slot.tray
  val canPick = option?.canPick == true
  val shape = RoundedCornerShape(8.dp)
  LaunchedEffect(hovered, focused) { if (hovered || focused) picking?.onPoint?.invoke(slot.tray) }
  val name = if (slot.tray.unit == null) "External spool" else slot.name
  val said = listOfNotNull(
    if (slot.isEmpty) "Empty" else slot.material ?: "Unknown", (slot.colorName ?: slot.colorHex)?.takeIf { !slot.isEmpty }, slot.left(),
    usedBy.ifEmpty { null }?.let { "used by filament ${it.joinToString(" and ")}" },
    option?.let { if (it.isOtherColor) "another color" else it.why() },
  ).joinToString(", ")
  Column(
    Modifier.width(SLOT)
      .then(if (isStart && picking != null) Modifier.focusRequester(picking.first) else Modifier)
      .clip(shape).background(if (isMine) Ink.accent.copy(alpha = 0.12f) else if (hovered && canPick) Ink.hover else Color.Transparent)
      .border(1.dp, if (isMine) Ink.accent else if (picking != null && canPick) (if (hovered || focused) Ink.text else Ink.subtle) else Color.Transparent, shape)
      .hoverable(interaction)
      .then(if (picking != null) Modifier.clickable(interaction, null, enabled = canPick, role = Role.Button) { option?.let(picking.onPick) } else Modifier)
      .semantics(mergeDescendants = true) { contentDescription = "$name: $said"; if (picking != null) selected = isMine }
      .alpha(if (picking != null && !canPick) 0.35f else 1f).padding(horizontal = 2.dp, vertical = Space.xs),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp),
  ) {
    val color = colorOf(slot.colorHex).takeIf { !slot.isEmpty }
    val body = RoundedCornerShape(6.dp)
    Box(
      Modifier.fillMaxWidth().height(54.dp).clip(body).background(if (slot.isEmpty) Color.Transparent else color ?: Ink.hover)
        .then(if (slot.isEmpty) Modifier.dashes(Ink.subtle) else Modifier.border(1.dp, Ink.subtle.copy(alpha = 0.6f), body)),
    ) {
      Text(if (slot.tray.unit == null) "Ext" else slot.name, Modifier.align(Alignment.TopStart).padding(start = 6.dp, top = 3.dp), style = Type.label.copy(color = if (slot.isEmpty) Ink.muted else color.ink(), fontWeight = FontWeight.SemiBold))
      Row(Modifier.align(Alignment.BottomEnd).padding(end = 4.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) { usedBy.forEach { Number(it) } }
      val left = slot.remainingPercent
      if (left != null && !slot.isEmpty) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Ink.ground.copy(alpha = 0.55f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(left.coerceIn(0, 100) / 100f).background(Ink.text))
      }
    }
    Text(if (slot.isEmpty) "Empty" else slot.material ?: "Unknown", style = Type.label.copy(color = if (slot.isEmpty) Ink.subtle else Ink.text, textAlign = TextAlign.Center), maxLines = 2)
    val note = when {
      picking == null || option == null -> null
      option.swapWith != null -> "Swap with ${option.swapWith}"
      option.isOtherColor -> "Another color"
      else -> null
    }
    if (note != null) Text(note, style = Type.label.copy(color = if (option?.swapWith != null) Ink.accentText else Ink.warn, textAlign = TextAlign.Center), maxLines = 2)
    else slot.left()?.let { Text(it, style = Type.label, maxLines = 1) }
  }
}

/** A filament's number, on the tray it comes from. */
@Composable
private fun Number(number: Int) = Box(Modifier.size(18.dp).clip(CircleShape).background(Ink.accent).border(1.dp, Ink.onAccent, CircleShape), contentAlignment = Alignment.Center) {
  Text("$number", style = Type.label.copy(color = Ink.onAccent, fontWeight = FontWeight.Bold), maxLines = 1)
}
