package app.printdesk.desktop.app.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.Cameras
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.Icons
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tick
import app.printdesk.desktop.app.ui.Type
import app.printdesk.desktop.isBusy
import app.printdesk.status.Camera
import app.printdesk.status.CameraKind
import app.printdesk.status.CameraState
import app.printdesk.status.Machine
import app.printdesk.status.MachineStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

// A machine's camera (D121): a still on its card, the live view that opens from it, and its switch under Setup.
// `web/src/components/camera.tsx` says the same.

/** Each state in a few words. The server's own sentence goes with them. */
private fun CameraState.words() = when (this) {
  CameraState.OFF -> "Switched off in Printdesk"
  CameraState.READY -> "Not being watched"
  CameraState.CONNECTING -> "Connecting…"
  CameraState.LIVE -> "Live"
  CameraState.OFF_ON_PRINTER -> "Camera off on the printer"
  CameraState.REFUSED -> "Access code refused"
  CameraState.NOT_TRUSTED -> "Not the printer that was added"
  CameraState.BUSY -> "The printer turned the camera's connection away"
  CameraState.UNREACHABLE -> "Camera can't be reached"
  CameraState.INTERRUPTED -> "Interrupted"
  CameraState.NOT_SUPPORTED -> "Not supported for this model"
  CameraState.TOO_MANY -> "Too many are watching"
  CameraState.PAUSED -> "Paused"
}

private val CameraState.isTrouble get() = this !in setOf(CameraState.OFF, CameraState.READY, CameraState.CONNECTING, CameraState.LIVE, CameraState.PAUSED)

private val OVER = Color.Black.copy(alpha = 0.6f)
private val SAID = Color.White.copy(alpha = 0.8f)

/** The newest still on a machine's card. Pressing it opens the live view. */
@Composable
internal fun CameraStill(services: Services, machine: Machine, status: MachineStatus?, onOpenJob: (String) -> Unit) {
  var open by remember { mutableStateOf(false) }
  var shown by remember { mutableStateOf(false) }
  val still = services.cameras.still(machine.id)
  // The first comes at once, and newer ones only while someone is at this window.
  if (shown && !open && (still == null || LocalWindowInfo.current.isWindowFocused)) LaunchedEffect(machine.id) { services.cameras.keepStill(machine.id) }
  if (open) CameraDialog(services, machine, status, onOpenJob) { open = false }
  Divider()
  Box(
    Modifier.fillMaxWidth().aspectRatio(16f / 9).background(Color.Black).onGloballyPositioned { shown = !it.boundsInWindow().isEmpty }
      .clickable(role = Role.Button) { open = true }.semantics { contentDescription = "Watch ${machine.name}" },
  ) {
    val picture = still?.picture
    if (picture != null) {
      Image(picture, "What the camera of ${machine.name} saw", Modifier.fillMaxSize())
      Box(Modifier.align(Alignment.Center).size(44.dp).clip(CircleShape).background(OVER), contentAlignment = Alignment.Center) { Image(Icons.play, null, Modifier.size(20.dp), colorFilter = ColorFilter.tint(Color.White)) }
    } else {
      Text(still?.why ?: "Getting a picture…", Modifier.align(Alignment.Center).padding(start = Space.l, end = Space.l, bottom = Space.l), style = Type.label.copy(color = SAID, textAlign = TextAlign.Center), maxLines = 5)
    }
    Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(OVER).padding(horizontal = Space.m, vertical = 3.dp)) {
      Text(still?.takenAt?.let { "Picture taken ${moment(it, services.now())}" }.orEmpty(), Modifier.weight(1f), style = Type.label.copy(color = Color.White), maxLines = 1)
      Text("Watch", style = Type.label.copy(color = Color.White), maxLines = 1)
    }
  }
}

/** The live view, with what the machine is at below it. */
@Composable
internal fun CameraDialog(services: Services, machine: Machine, status: MachineStatus?, onOpenJob: (String) -> Unit, onClose: () -> Unit) {
  val state = status?.state?.takeIf { status.problem == null }
  Panel(machine.name, 860, onClose, tallest = 760, buttons = { Box(Modifier.weight(1f)); Button("Close", onClose) }) {
    LiveView(services, machine)
    Row(horizontalArrangement = Arrangement.spacedBy(Space.l)) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        if (state?.isBusy == true) Running(status, state, services.runningOn(machine, status), services.jobs.loaded, services.live.isUp, ticking(services.now)) { onClose(); onOpenJob(it) }
        else Text(status?.problem?.kind?.words() ?: if (state != null) "Nothing printing." else "Asking how it is…", style = Type.muted)
      }
      StandPill(standOf(status, false), state?.progressPercent)
    }
  }
}

@Composable
private fun LiveView(services: Services, machine: Machine) {
  val scope = rememberCoroutineScope()
  var round by remember { mutableIntStateOf(0) }
  var camera by remember { mutableStateOf<Camera?>(null) }
  var picture by remember { mutableStateOf<ImageBitmap?>(null) }
  var cut by remember { mutableStateOf(false) }
  var asking by remember { mutableStateOf(false) }
  var unplayable by remember { mutableStateOf(false) }
  LaunchedEffect(machine.id, round) {
    camera = null
    unplayable = false
    cut = false
    services.cameras.watch(machine.id).collect { seen ->
      cut = seen is Cameras.Seen.Cut
      when (seen) {
        is Cameras.Seen.Said -> camera = seen.camera
        is Cameras.Seen.Picture -> {
          picture = seen.image
          unplayable = false
        }
        Cameras.Seen.Cut -> Unit
        Cameras.Seen.Unplayable -> unplayable = true
      }
    }
  }
  fun again() {
    val session = services.session ?: return
    asking = true
    scope.launch {
      try {
        // This alone has the server try what the printer had refused.
        if (camera?.state?.isTrouble == true) runInterruptible(services.io) { session.machines.testCamera(machine.id) }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // The connection says what is wrong.
      }
      asking = false
      round++
    }
  }
  val now = camera
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(Space.radius)).background(Color.Black)) {
      (picture ?: services.cameras.still(machine.id)?.picture)?.let { Image(it, "What the camera of ${machine.name} sees", Modifier.fillMaxSize()) }
      when {
        cut -> Over("Lost the connection to the server", "Trying again…")
        asking || now == null || now.state == CameraState.CONNECTING -> Over("Connecting to the camera…")
        unplayable && now.state == CameraState.LIVE -> Over("This computer cannot play the camera's video", "It can be watched in the web app.")
        now.state != CameraState.LIVE -> Over(now.state.words(), now.message, now.needs.takeIf { now.state == CameraState.OFF_ON_PRINTER }) {
          if (now.state == CameraState.PAUSED) Button("Keep watching", ::again)
          else if (now.state.isTrouble && now.state != CameraState.NOT_SUPPORTED) Button("Try again", ::again)
        }
      }
    }
    Text(if (now?.state != CameraState.LIVE || cut || unplayable) "" else if (now.kind == CameraKind.FRAMES) "Slow feed, about 1 frame a second" else "Live", style = Type.label, maxLines = 1)
  }
}

/** Words over the picture, or in place of one. */
@Composable
private fun Over(title: String, vararg more: String?, action: @Composable () -> Unit = {}) {
  Column(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)).padding(Space.l), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s, Alignment.CenterVertically)) {
    Text(title, style = Type.heading.copy(color = Color.White, textAlign = TextAlign.Center))
    for (each in more) if (each != null) Text(each, style = Type.body.copy(color = SAID, textAlign = TextAlign.Center))
    action()
  }
}

/** Whether a machine's camera can be looked through, what that takes, and how the last try went. */
@Composable
internal fun CameraSwitch(machine: Machine, camera: Camera, busy: Boolean, trying: Boolean, now: Long, onSwitch: (Boolean) -> Unit, onTry: () -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    Row(
      Modifier.fillMaxWidth().alpha(if (busy) 0.45f else 1f).clip(RoundedCornerShape(7.dp))
        .toggleable(camera.enabled, enabled = !busy, role = Role.Switch, onValueChange = onSwitch)
        .semantics { contentDescription = "Camera of ${machine.name}" }.padding(vertical = Space.xs),
      horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
      Tick(camera.enabled)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Camera")
        when {
          camera.enabled -> {
            if (trying) Text("Connecting to the camera…", style = Type.muted) else LastTry(camera, now)
            Text(camera.needs, style = Type.muted)
          }
          camera.offSinceMachineChanged -> Text(CAMERA_SWITCHED_OFF, style = Type.body.copy(color = Ink.warn))
          else -> Text("Off. Switched on, everyone who can sign in to Printdesk can watch this printer. The server connects to the camera only while someone looks, and records nothing. ${camera.needs}", style = Type.muted)
        }
      }
    }
    if (camera.enabled) Button("Try it now", onTry, Modifier.padding(start = 26.dp).semantics { contentDescription = "Try the camera of ${machine.name}" }, enabled = !busy)
  }
}

private const val CAMERA_SWITCHED_OFF = "The server switched this off, because the machine's serial number or certificate changed. Switch it on again if this is still the printer you want to watch."

@Composable
private fun LastTry(camera: Camera, now: Long) {
  val works = camera.state == CameraState.LIVE || (camera.state == CameraState.READY && camera.pictureAtEpochMillis != null)
  val color = if (works) Ink.ok else if (camera.state.isTrouble) Ink.warn else Ink.muted
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    if (works) Glyph(Icons.check, color) else if (camera.state.isTrouble) Glyph(Icons.alert, color) else Ring(color)
    val words = if (works) "Works" else if (camera.state != CameraState.READY) camera.state.words() else if (camera.lastTriedAtEpochMillis == null) "Not tried yet" else "Nobody is watching"
    Text(words, style = Type.body.copy(color = color), maxLines = 1)
    camera.lastTriedAtEpochMillis?.let { Text("· last tried ${moment(it, now)}", style = Type.muted, maxLines = 1) }
  }
  if (camera.state.isTrouble) Text(camera.message, style = Type.muted)
}
