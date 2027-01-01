package app.printdesk.desktop.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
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
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.printdesk.desktop.app.screens.JobScreen
import app.printdesk.desktop.app.screens.JobsScreen
import app.printdesk.desktop.app.screens.MachinesScreen
import app.printdesk.desktop.app.screens.MaterialsScreen
import app.printdesk.desktop.app.screens.NotificationsDialog
import app.printdesk.desktop.app.screens.PresetsScreen
import app.printdesk.desktop.app.screens.ProjectScreen
import app.printdesk.desktop.app.screens.ProjectsScreen
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Field
import app.printdesk.desktop.app.ui.IconButton
import app.printdesk.desktop.app.ui.Icons
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Logo
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.model.Project
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.screen.Screen
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Changing the name of what is in front, which is the toolbar's last crumb: a pencil beside it, and
 * while [editing] a field in its place. [refusal] says why the name was not taken.
 */
class Rename(val editing: Boolean, val refusal: String?, val what: String = "Project name", val start: () -> Unit, val cancel: () -> Unit, val save: (String) -> Unit)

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
    // The path has all the room the rest leaves, whether its name fills it or not, which keeps the rest at the right edge.
    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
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
    }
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
    Field("", typed, { typed = it }, Modifier.width(260.dp).focusRequester(focus), description = rename.what)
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
    val scroll = rememberScrollState()
    var viewport by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Column(Modifier.weight(1f).onGloballyPositioned { viewport = it }.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(Space.l)) {
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val waiting = services.jobs.waiting
        Place("Projects", null, current == ProjectsScreen, icon = Icons.projects) { navigator.resetRoot(ProjectsScreen) }
        Place("Jobs", if (waiting > 0) "$waiting waiting" else null, current == JobsScreen || current is JobScreen, icon = Icons.jobs) { navigator.resetRoot(JobsScreen) }
        Place("Materials", null, current == MaterialsScreen, icon = Icons.materials) { navigator.resetRoot(MaterialsScreen) }
        Place("Presets", null, current == PresetsScreen, icon = Icons.presets) { navigator.resetRoot(PresetsScreen) }
        Place("Machines", null, current == MachinesScreen, icon = Icons.machines) { navigator.resetRoot(MachinesScreen) }
      }
      if (services.recent.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text("PROJECTS", Modifier.padding(horizontal = PLACE_INSET, vertical = 4.dp), style = Type.label)
          services.orderProblem?.let { problem ->
            LaunchedEffect(problem) {
              delay(ORDER_PROBLEM_SHOWN)
              services.orderProblem = null
            }
            Notice(listOf(problem), Tone.Bad, Modifier.padding(bottom = Space.s))
          }
          ProjectRows(services, (current as? ProjectScreen)?.projectId, scroll, { viewport }) { project ->
            navigator.resetRoot(ProjectsScreen)
            navigator.goTo(ProjectScreen(project.id))
          }
        }
      }
    }
    services.session?.let { session ->
      // The connection, as a card in the "all is well" color: where the app is talking to, and the way out.
      val (said, tone) = when (services.live.link) {
        Live.Link.None -> "Connected" to Ink.ok
        Live.Link.Up -> "Connected · live" to Ink.ok
        Live.Link.Down -> "Reconnecting…" to Ink.muted
        Live.Link.Refused -> "Token not accepted" to Ink.warn
      }
      var notifications by remember { mutableStateOf(false) }
      if (notifications) NotificationsDialog(services.notifications) { notifications = false }
      val shape = RoundedCornerShape(10.dp)
      Column(
        Modifier.fillMaxWidth().clip(shape).background(Ink.ok.copy(alpha = 0.10f)).border(1.dp, Ink.ok.copy(alpha = 0.35f), shape).padding(Space.m),
        verticalArrangement = Arrangement.spacedBy(Space.s),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
          Box(Modifier.size(7.dp).clip(CircleShape).background(tone))
          Text(said, style = Type.body.copy(color = tone, fontWeight = FontWeight.Medium), maxLines = 1)
        }
        Text(session.connection.server.substringAfter("://"), style = Type.muted, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
          Button("Disconnect", { services.commands.tryEmit(Command.Disconnect) }, Modifier.weight(1f))
          IconButton(Icons.bell, "Notifications", { notifications = true })
        }
      }
    }
  }
}

/** How long a refused order is spoken of in the sidebar. */
private val ORDER_PROBLEM_SHOWN = 10.seconds

/** How far the mouse goes with its button down before a press on a project is a drag and not a click. */
private val DRAG_STARTS = 5.dp

/** Space between two projects in the sidebar. */
private val ROW_GAP = 2.dp

/** The project being dragged: how far the pointer has gone, and how far the list was scrolled at the time. */
private class Dragged(val id: String, scrolled: Int) {
  var moved by mutableFloatStateOf(0f)
  var scrolledAt by mutableIntStateOf(scrolled)
  /** -1 or 1 while the pointer is at the top or bottom of the list, which then scrolls that way. */
  var edge by mutableIntStateOf(0)
}

/**
 * The projects, in the order everyone has them in. A click opens one. Dragged up or down it is
 * lifted, the others make room, and where it is let go is its place from then on (D104).
 */
@Composable
private fun ProjectRows(services: Services, open: String?, scroll: ScrollState, viewport: () -> LayoutCoordinates?, onOpen: (Project) -> Unit) {
  val scope = rememberCoroutineScope()
  val density = LocalDensity.current
  val projects = services.recent
  var dragged by remember { mutableStateOf<Dragged?>(null) }
  var rowHeight by remember { mutableIntStateOf(0) }
  val step = rowHeight + with(density) { ROW_GAP.toPx() }
  val from = dragged?.let { drag -> projects.indexOfFirst { it.id == drag.id } } ?: -1

  /** How far the dragged row is from its own place, within the list. What the list scrolled meanwhile counts too. */
  fun offset(drag: Dragged) = (drag.moved + scroll.value - drag.scrolledAt).coerceIn(-from * step, (projects.lastIndex - from) * step)
  // Derived, so that the rows are only composed again when the place changes, and not for each move of the mouse.
  val to by remember(projects, from, step) { derivedStateOf { dragged?.takeIf { from >= 0 }?.let { from + (offset(it) / step).roundToInt() } ?: -1 } }

  dragged?.let { drag ->
    LaunchedEffect(drag, drag.edge) {
      val speed = with(density) { 6.dp.toPx() } * drag.edge
      while (drag.edge != 0) {
        withFrameNanos {}
        if (scroll.dispatchRawDelta(speed) == 0f) break
      }
    }
  }

  Column(verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
    projects.forEachIndexed { index, project ->
      key(project.id) {
        val lifted = index == from
        val room = when {
          from < 0 || lifted -> 0f
          index in (from + 1)..to -> -step
          index in to..<from -> step
          else -> 0f
        }
        // Once it is let go the rows are in their new places already, so nothing is left to animate.
        val aside by animateFloatAsState(room, if (from < 0) snap() else tween(120))
        var row by remember { mutableStateOf<LayoutCoordinates?>(null) }
        val intoView = remember { BringIntoViewRequester() }
        LaunchedEffect(index) { if (dragged == null && project.id == services.movable) intoView.bringIntoView() }
        Place(
          project.name, null, project.id == open, description = "Open ${project.name}", lifted = lifted,
          modifier = Modifier.zIndex(if (lifted) 1f else 0f)
            .onSizeChanged { rowHeight = it.height }
            .onGloballyPositioned { row = it }
            .bringIntoViewRequester(intoView)
            .onFocusChanged { if (it.hasFocus) services.focusedProject = project.id else if (services.focusedProject == project.id) services.focusedProject = null }
            // Outside the layer that moves the row, so that the pointer is measured from where the row was.
            .dragToMove(
              project.id,
              onStart = { dragged = Dragged(project.id, scroll.value) },
              onMove = { moved, at ->
                dragged?.let { drag ->
                  drag.moved = moved
                  drag.scrolledAt = scroll.value
                  val list = viewport()
                  val y = row?.takeIf { it.isAttached }?.let { list?.localPositionOf(it, at)?.y }
                  val near = with(density) { 20.dp.toPx() }
                  drag.edge = if (list == null || y == null) 0 else if (y < near) -1 else if (y > list.size.height - near) 1 else 0
                }
              },
              onEnd = { kept ->
                val at = to
                // At once and not when the scope gets to it, or the row would be seen back in its old place first.
                if (kept && at >= 0) scope.launch(start = CoroutineStart.UNDISPATCHED) { services.moveProject(project.id, at) }
                dragged = null
              },
            )
            .graphicsLayer {
              val drag = dragged
              if (lifted && drag != null) {
                translationY = offset(drag)
                shadowElevation = 10.dp.toPx()
                shape = RoundedCornerShape(6.dp)
                alpha = 0.92f
              } else if (from >= 0) {
                translationY = aside
              }
            },
        ) { onOpen(project) }
      }
    }
  }
  // The dragged project was deleted elsewhere and the list read again: there is nothing left to drop.
  LaunchedEffect(projects) { if (dragged != null && projects.none { it.id == dragged?.id }) dragged = null }
}

/**
 * Drags with the mouse's main button once it has gone [DRAG_STARTS] up or down; until then, and
 * without that, the press stays the click of what is inside. [onEnd] is told false when the drag
 * was taken away and not let go.
 */
private fun Modifier.dragToMove(key: Any, onStart: () -> Unit, onMove: (Float, Offset) -> Unit, onEnd: (Boolean) -> Unit): Modifier = composed {
  val start by rememberUpdatedState(onStart)
  val move by rememberUpdatedState(onMove)
  val end by rememberUpdatedState(onEnd)
  pointerInput(key) {
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false)
      if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
      var dragging = false
      var kept = false
      try {
        while (true) {
          // Before the row's own click sees it: a move that is used up here is no longer part of a click.
          val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
          val moved = change.position.y - down.position.y
          if (!dragging && change.pressed && abs(moved) > DRAG_STARTS.toPx()) {
            dragging = true
            start()
          }
          if (dragging) {
            change.consume()
            if (change.pressed) move(moved, change.position)
          }
          if (!change.pressed) {
            kept = true
            break
          }
        }
      } finally {
        if (dragging) end(kept)
      }
    }
  }
}

/** How far a place's icon or name is from the edge of its row. */
private val PLACE_INSET = 10.dp

@Composable
private fun Place(label: String, badge: String?, selected: Boolean, description: String = label, icon: ImageVector? = null, modifier: Modifier = Modifier, lifted: Boolean = false, onClick: () -> Unit) {
  val interaction = remember(label) { MutableInteractionSource() }
  val hovered by interaction.collectIsHoveredAsState()
  Row(
    modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
      // A lifted row is over others, so it needs a ground of its own.
      .background(if (lifted) Ink.hover else Color.Transparent)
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
    Text(services.slicerNote, Modifier.weight(1f), style = Type.label, maxLines = 1)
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
