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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.Card
import app.printdesk.desktop.app.ui.Icons
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.desktop.code
import app.printdesk.desktop.isBusy
import app.printdesk.model.PrintStatus
import app.printdesk.status.Machine
import app.printdesk.status.MachineStatus
import app.printdesk.status.PrinterState
import app.printdesk.status.Tray

// The machines as they are now (D117): one card each, side by side. Addresses, serials and codes are under Setup.

/** How many machines stand at each thing, those that want someone last. */
internal fun MachinesScreen.State.inShort(): String {
  val stands = machines.map { standOf(readings[it.id]?.status, readings[it.id]?.failure != null) }
  fun of(vararg which: Stand) = stands.count { it in which }
  return listOf(
    of(Stand.Printing, Stand.Preparing) to "printing", of(Stand.Idle) to "idle", of(Stand.Finished) to "finished", of(Stand.Offline) to "offline",
  ).filter { it.first > 0 }.map { (count, words) -> "$count $words" }
    .plus(of(Stand.Paused, Stand.Attention, Stand.Setup).let { if (it == 0) emptyList() else listOf(if (it == 1) "1 needs you" else "$it need you") })
    .joinToString(" · ")
}

@Composable
internal fun MachineCards(state: MachinesScreen.State) {
  val now = ticking(System::currentTimeMillis)
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val columns = ((maxWidth + Space.m) / (CARD_MIN + Space.m)).toInt().coerceIn(1, 3)
    Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
      for (row in state.machines.chunked(columns)) {
        Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
          for (machine in row) key(machine.id) { MachineCard(machine, state, now, Modifier.weight(1f).fillMaxHeight()) }
          repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
      }
    }
  }
}

private val CARD_MIN = 290.dp

@Composable
private fun MachineCard(machine: Machine, state: MachinesScreen.State, now: Long, modifier: Modifier) {
  val reading = state.readings[machine.id]
  val status = reading?.status
  val said = status?.state
  val stand = standOf(status, reading?.failure != null)
  val work = state.work[machine.id] ?: MachinesScreen.Work()
  Card(modifier) {
    Row(Modifier.fillMaxWidth().padding(start = Space.l, end = Space.m, top = Space.m, bottom = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(machine.name, style = Type.heading, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
          Text(state.printers.firstOrNull { it.id == machine.printerId }?.name.orEmpty(), style = Type.label, maxLines = 1)
          if (machine.lanSend) SendsBadge()
        }
      }
      StandPill(stand, said?.progressPercent)
    }
    if (machine.camera && state.services != null) CameraStill(state.services, machine, status) { state.eventSink(MachinesScreen.Event.OpenJob(it)) }
    Divider()
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
      if (said == null || status.problem != null) Unread(machine, stand, status, reading, state, now)
      else {
        if (said.isBusy) Running(status, said, work.running, state.workKnown, state.live, now) { state.eventSink(MachinesScreen.Event.OpenJob(it)) }
        else Text(
          when (stand) {
            Stand.Finished -> "Its last print is finished. Clear the plate before the next one, if nobody has yet."
            Stand.Attention -> "Nothing printing. Look at the printer before the next print."
            Stand.Unknown -> said.activityName?.let { "It says it is at “$it”, which Printdesk does not know." } ?: "It doesn't say what it is doing."
            else -> "Nothing printing."
          },
          style = Type.muted,
        )
        said.errorWords()?.let { Notice(listOf(it), Tone.Warning) }
          ?: if (stand == Stand.Attention) Notice(listOf("Its last print failed or was stopped."), Tone.Warning) else Unit
      }
    }
    if (said != null) Loaded(said)
    Spacer(Modifier.weight(1f))
    if (state.workKnown) Next(work, state)
    if (work.ended.isNotEmpty()) Ended(work.ended, state, now)
    Spacer(Modifier.height(Space.s))
  }
}

@Composable
private fun Unread(machine: Machine, stand: Stand, status: MachineStatus?, reading: MachinesScreen.Reading?, state: MachinesScreen.State, now: Long) {
  val problem = status?.problem
  Text(problem?.kind?.words() ?: if (reading?.failure != null) "The server could not be asked how it is." else "Asking how it is…", style = Type.muted)
  status?.lastHeardAtEpochMillis?.takeIf { problem != null }?.let { Text("Last heard from ${moment(it, now)}", style = Type.label) }
  if (stand == Stand.Reading) return
  Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    if (stand != Stand.Setup) {
      val busy = reading?.reading == true
      Button(if (busy) "Trying…" else "Try again", { state.eventSink(MachinesScreen.Event.Refresh(machine.id)) }, Modifier.semantics { contentDescription = "Try ${machine.name} again" }, enabled = !busy)
    }
    Button("Open setup", { state.eventSink(MachinesScreen.Event.Show(MachinesScreen.View.Setup)) }, Modifier.semantics { contentDescription = "Open setup for ${machine.name}" })
  }
}

/** What is being printed, how far it is and when it ends. */
@Composable
internal fun Running(status: MachineStatus, said: PrinterState, running: MachinesScreen.Print?, workKnown: Boolean, live: Boolean, now: Long, onOpenJob: (String) -> Unit) {
  if (running != null) {
    JobLink(running.jobName, "Open job ${running.jobName}", { onOpenJob(running.jobId) })
    Text("${running.projectName} · ${running.printName}", style = Type.muted, maxLines = 2)
    Text(running.print.code, style = Type.mono.copy(color = Ink.muted), maxLines = 1)
  } else {
    Text(said.jobName?.ifBlank { null } ?: said.fileName?.ifBlank { null } ?: "A file without a name", style = Type.heading, maxLines = 2)
    Text(
      when {
        status.code == null -> "Not from Printdesk: there is no print code in its name."
        workKnown -> "Its job is no longer in Printdesk."
        else -> "Looking for its job…"
      },
      style = Type.muted,
    )
  }
  val percent = said.progressPercent
  if (percent != null) {
    val shape = RoundedCornerShape(3.dp)
    Box(Modifier.padding(top = Space.xs).fillMaxWidth().height(6.dp).clip(shape).background(Ink.border)) {
      Box(Modifier.fillMaxWidth(percent.coerceIn(0, 100) / 100f).fillMaxHeight().background(if (standOf(status, false) == Stand.Paused) Ink.warn else Ink.text))
    }
  }
  Text(status.endWords(now, live, running?.print?.slice?.seconds) ?: "The printer doesn't say when it ends", maxLines = 2)
  if (said.layer != null && (said.totalLayers ?: 0) > 0) Text("Layer ${said.layer} of ${said.totalLayers}", style = Type.label, maxLines = 1)
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
  Divider()
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
    Text(title, style = Type.label)
    content()
  }
}

@Composable
private fun Loaded(said: PrinterState) = Section("LOADED") {
  for (unit in said.amsUnits) Trays(amsName(unit.id).takeIf { said.amsUnits.size > 1 || unit.trays.size == 1 }, unit.trays)
  // An external spool beside an AMS is most often none at all.
  val outside = said.externalSpools.filter { !it.isEmpty && (said.amsUnits.isEmpty() || it.materialType != null) }
  if (outside.isNotEmpty()) Trays("External spool", outside)
  if (said.amsUnits.isEmpty() && outside.isEmpty()) Text("No spools reported.", style = Type.muted)
  said.heatWords()?.let { Text(it, style = Type.label, maxLines = 1) }
}

@Composable
private fun Trays(name: String?, trays: List<Tray>) {
  if (name != null) Text(name, style = Type.label.copy(color = Ink.subtle), maxLines = 1)
  for (row in trays.chunked(4)) Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
    for (tray in row) {
      Column(
        Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = "${tray.place()}: ${tray.saidAloud()}" },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs),
      ) {
        if (tray.isEmpty) Box(Modifier.size(18.dp).border(1.dp, Ink.border, CircleShape)) else Swatch(tray.colorHex.orEmpty(), Modifier.size(18.dp))
        Text(tray.material(), style = Type.label.copy(color = if (tray.isEmpty) Ink.subtle else Ink.text, textAlign = TextAlign.Center), maxLines = 2)
      }
    }
    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
  }
}

@Composable
private fun Next(work: MachinesScreen.Work, state: MachinesScreen.State) = Section("UP NEXT") {
  if (work.next.isEmpty()) Text("No prints waiting for it.", style = Type.muted)
  for (each in work.next.take(SHOWN)) PrintLine(each, state) { StatusPill(each.print.status, null, "", sending = each.print.lanSend != null) }
  if (work.next.size > SHOWN) Text("and ${work.next.size - SHOWN} more", style = Type.label)
}

@Composable
private fun Ended(ended: List<MachinesScreen.Print>, state: MachinesScreen.State, now: Long) = Section("LAST PRINTS") {
  for (each in ended) PrintLine(each, state) {
    val done = each.print.status == PrintStatus.DONE
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      Glyph(if (done) Icons.check else Icons.alert, if (done) Ink.ok else Ink.warn)
      Text((if (done) "" else "Stopped ") + each.print.finishedAtEpochMillis?.let { ago(it, now) }.orEmpty(), style = Type.label, maxLines = 1)
    }
  }
}

private const val SHOWN = 3

@Composable
private fun PrintLine(each: MachinesScreen.Print, state: MachinesScreen.State, end: @Composable () -> Unit) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
      JobLink(each.jobName, "Open job ${each.jobName}, ${each.printName}", { state.eventSink(MachinesScreen.Event.OpenJob(each.jobId)) }, small = true)
      Text(each.printName, style = Type.label, maxLines = 1)
    }
    end()
  }
}

@Composable
private fun JobLink(name: String, description: String, onClick: () -> Unit, small: Boolean = false) {
  val interaction = remember { MutableInteractionSource() }
  val hovered by interaction.collectIsHoveredAsState()
  Text(
    name, Modifier.hoverable(interaction).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
    style = (if (small) Type.body else Type.heading).copy(textDecoration = if (hovered) TextDecoration.Underline else null), maxLines = 1,
  )
}
