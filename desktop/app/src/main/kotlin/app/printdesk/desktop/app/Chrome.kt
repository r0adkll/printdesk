package app.printdesk.desktop.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.printdesk.desktop.app.screens.MachinesScreen
import app.printdesk.desktop.app.screens.MaterialsScreen
import app.printdesk.desktop.app.screens.PresetsScreen
import app.printdesk.desktop.app.screens.ProjectScreen
import app.printdesk.desktop.app.screens.ProjectsScreen
import app.printdesk.desktop.app.screens.QueueScreen
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Field
import app.printdesk.desktop.app.ui.IconButton
import app.printdesk.desktop.app.ui.Icons
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Logo
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Type
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.screen.Screen

/**
 * Changing the name of what is in front, which is the toolbar's last crumb: a pencil beside it, and
 * while [editing] a field in its place. [refusal] says why the name was not taken.
 */
class Rename(val editing: Boolean, val refusal: String?, val start: () -> Unit, val cancel: () -> Unit, val save: (String) -> Unit)

/**
 * What the window's toolbar shows. The window owns the toolbar; the screen in front says what
 * goes in it: where we are, what is going on, and the one main thing to do here.
 */
class Chrome {
  var crumbs by mutableStateOf(emptyList<String>())
    internal set
  var note by mutableStateOf<String?>(null)
    internal set
  var actionLabel by mutableStateOf<String?>(null)
    internal set
  var actionEnabled by mutableStateOf(false)
    internal set
  internal var onAction: () -> Unit = {}
  var rename by mutableStateOf<Rename?>(null)
    internal set

  /** Does the toolbar's main action, as its button or its shortcut would. */
  fun act() {
    if (actionLabel != null && actionEnabled) onAction()
  }
}

val LocalChrome = staticCompositionLocalOf<Chrome?> { null }

/** Called by a screen to fill in the window's toolbar while it is in front. */
@Composable
fun Toolbar(vararg crumbs: String, note: String? = null, action: String? = null, enabled: Boolean = true, onAction: () -> Unit = {}, rename: Rename? = null) {
  val chrome = LocalChrome.current ?: return
  val path = crumbs.toList()
  SideEffect {
    chrome.crumbs = path
    chrome.note = note
    chrome.actionLabel = action
    chrome.actionEnabled = enabled
    chrome.onAction = onAction
    chrome.rename = rename
  }
}

/** Room left at the toolbar's start for the window's close, minimise and zoom buttons. */
val WINDOW_BUTTONS: Dp = 78.dp

/** The height of the strip the window's own buttons sit in: the system's title bar, which they are centred in. */
val WINDOW_STRIP: Dp = 28.dp

/** The top of the sidebar, where the window's close, minimise and zoom buttons are. Nothing else is on their line. Drag it to move the window. */
@Composable
fun WindowStrip(modifier: Modifier = Modifier) = Spacer(modifier.fillMaxWidth().height(WINDOW_STRIP))

/** The app's mark and name, under the window's buttons and in line with the places below. */
@Composable
fun Brand(modifier: Modifier = Modifier) {
  Row(modifier.fillMaxWidth().padding(start = Space.s + PLACE_INSET, end = Space.s, top = 6.dp, bottom = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Image(Logo, null, Modifier.testTag("logo"))
    Text("Printdesk", style = Type.heading.copy(fontSize = 18.sp), maxLines = 1)
  }
}

/**
 * The top of the content: where we are, what is going on, reload, and the screen's main action.
 * Drag it to move the window. [beside] is true when the sidebar is there to hold the window's own
 * buttons; without it they sit over this bar's start, and it leaves them room.
 */
@Composable
fun TitleBar(services: Services, navigator: Navigator?, modifier: Modifier = Modifier, beside: Boolean = false) {
  val chrome = services.chrome
  Row(
    modifier.fillMaxWidth().height(48.dp).background(Ink.raised).padding(start = if (beside) Space.l else WINDOW_BUTTONS, end = Space.m),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(Space.s),
  ) {
    chrome.crumbs.forEachIndexed { index, crumb ->
      val last = index == chrome.crumbs.lastIndex
      if (index > 0) Text("›", style = Type.toolbar.copy(color = Ink.subtle))
      val rename = chrome.rename.takeIf { last }
      if (rename?.editing == true) {
        NameEditor(crumb, rename)
      } else if (last) {
        Text(crumb, Modifier.weight(1f, fill = false), style = Type.toolbar.copy(color = Ink.text, fontWeight = FontWeight.SemiBold), maxLines = 1)
        rename?.let { IconButton(Icons.pencil, "Rename $crumb", it.start) }
      } else {
        // An earlier part of the path goes back to it.
        Text(crumb, Modifier.clip(RoundedCornerShape(4.dp)).clickable(role = Role.Button, onClickLabel = "Back to $crumb") { navigator?.pop() }, style = Type.toolbar, maxLines = 1)
      }
    }
    Spacer(Modifier.weight(1f))
    chrome.note?.let { Text(it, style = Type.muted, maxLines = 1) }
    // While the name is a field the bar is its, so that Save, Cancel and a refusal have room.
    if (chrome.rename?.editing != true) {
      if (services.session != null) Button("Reload", { services.commands.tryEmit(Command.Reload) })
      chrome.actionLabel?.let { Button(it, { chrome.act() }, kind = ButtonKind.Primary, enabled = chrome.actionEnabled) }
    }
  }
}

/** The name as a field. Return saves it, Escape leaves it as it was. */
@Composable
private fun NameEditor(name: String, rename: Rename) {
  var typed by remember { mutableStateOf(name) }
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  Row(
    // A press in here is for the field: left alone, the title bar behind would take it to drag the window.
    Modifier.pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() } }
      .onPreviewKeyEvent { event ->
        val action = when (event.key) {
          Key.Enter, Key.NumPadEnter -> ({ rename.save(typed) })
          Key.Escape -> rename.cancel
          else -> null
        }
        // Only a plain press: Command with Return is the menu's.
        if (action == null || event.isMetaPressed) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyDown) action()
        true
      },
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(Space.s),
  ) {
    Field("", typed, { typed = it }, Modifier.width(260.dp).focusRequester(focus), description = "Project name")
    Button("Save", { rename.save(typed) }, kind = ButtonKind.Primary)
    Button("Cancel", rename.cancel)
    rename.refusal?.let { Text(it, Modifier.widthIn(max = 320.dp), style = Type.label.copy(color = Ink.danger), maxLines = 2) }
  }
}

/** The app's places, always in view, and the projects last listed. */
@Composable
fun Sidebar(services: Services, navigator: Navigator, current: Screen?, modifier: Modifier = Modifier) {
  Column(modifier.width(216.dp).fillMaxHeight().background(Ink.sunken).padding(start = Space.s, end = Space.s, top = Space.s, bottom = Space.m), verticalArrangement = Arrangement.spacedBy(Space.l)) {
    // In a short window the places scroll, and the connection stays in view.
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.l)) {
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val waiting = services.queue.count { !it.sent }
        Place("Projects", null, current == ProjectsScreen, icon = Icons.projects) { navigator.resetRoot(ProjectsScreen) }
        Place("Queue", if (services.queue.isEmpty()) null else if (waiting > 0) "$waiting waiting" else "all sent", current == QueueScreen, icon = Icons.queue) { navigator.resetRoot(QueueScreen) }
        Place("Materials", null, current == MaterialsScreen, icon = Icons.materials) { navigator.resetRoot(MaterialsScreen) }
        Place("Presets", null, current == PresetsScreen, icon = Icons.presets) { navigator.resetRoot(PresetsScreen) }
        Place("Machines", null, current == MachinesScreen, icon = Icons.machines) { navigator.resetRoot(MachinesScreen) }
      }
      if (services.recent.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text("PROJECTS", Modifier.padding(horizontal = PLACE_INSET, vertical = 4.dp), style = Type.label)
          for (project in services.recent.take(12)) {
            val open = (current as? ProjectScreen)?.projectId == project.id
            Place(project.name, null, open, description = "Open ${project.name}") {
              navigator.resetRoot(ProjectsScreen)
              navigator.goTo(ProjectScreen(project.id))
            }
          }
        }
      }
    }
    services.session?.let { session ->
      // The connection, as a card in the "all is well" color: where the app is talking to, and the way out.
      val shape = RoundedCornerShape(10.dp)
      Column(
        Modifier.fillMaxWidth().clip(shape).background(Ink.ok.copy(alpha = 0.10f)).border(1.dp, Ink.ok.copy(alpha = 0.35f), shape).padding(Space.m),
        verticalArrangement = Arrangement.spacedBy(Space.s),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
          Box(Modifier.size(7.dp).clip(CircleShape).background(Ink.ok))
          Text("Connected", style = Type.body.copy(color = Ink.ok, fontWeight = FontWeight.Medium))
        }
        Text(session.connection.server.substringAfter("://"), style = Type.muted, maxLines = 1)
        Button("Disconnect", { services.commands.tryEmit(Command.Disconnect) }, Modifier.fillMaxWidth())
      }
    }
  }
}

/** How far a place's icon or name is from the edge of its row. */
private val PLACE_INSET = 10.dp

@Composable
private fun Place(label: String, badge: String?, selected: Boolean, description: String = label, icon: ImageVector? = null, onClick: () -> Unit) {
  val interaction = remember(label) { MutableInteractionSource() }
  val hovered by interaction.collectIsHoveredAsState()
  Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
      .background(if (selected) Ink.accent.copy(alpha = 0.10f) else if (hovered) Ink.hover else Color.Transparent)
      .hoverable(interaction)
      .clickable(role = Role.Tab, onClick = onClick)
      .semantics { this.selected = selected; contentDescription = description }
      .padding(horizontal = PLACE_INSET, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    icon?.let { Image(it, null, colorFilter = ColorFilter.tint(if (selected) Ink.accentText else Ink.muted)) }
    Text(label, Modifier.weight(1f), style = Type.body.copy(color = if (selected) Ink.accentText else Ink.text, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal), maxLines = 1)
    badge?.let { Text(it, style = Type.muted) }
  }
}

/** The bottom edge: quiet facts about what the app is talking to. */
@Composable
fun StatusBar(services: Services, modifier: Modifier = Modifier) {
  Row(modifier.fillMaxWidth().height(26.dp).background(Ink.raised).padding(horizontal = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
    Text(services.slicerNote, style = Type.label)
    Spacer(Modifier.weight(1f))
    Text("Sends through ${services.driver.name}", style = Type.label)
  }
}

/** A one-pixel line between panes. */
@Composable
fun Divider(vertical: Boolean = false) {
  Box(if (vertical) Modifier.width(1.dp).fillMaxHeight().background(Ink.border) else Modifier.height(1.dp).fillMaxWidth().background(Ink.border))
}

@Composable
internal fun Fill(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize()) { content() }
