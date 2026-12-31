package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.printdesk.desktop.SlicedJob
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tick
import app.printdesk.desktop.app.ui.Type

/**
 * The check before a job is handed to the printer app (D23, D90): what has to be loaded, each to be
 * ticked by the person, since nothing here can see the printer. The ticks go with the dialog.
 */
@Composable
internal fun PreflightDialog(job: SlicedJob, driverName: String, onSend: () -> Unit, onClose: () -> Unit) {
  // The grams are in the package's order, so they are paired up before sorting into the printer's.
  val filaments = job.job.filaments.mapIndexed { index, filament -> filament to job.grams.getOrElse(index) { 0.0 } }.sortedBy { it.first.position }
  var loaded by remember(job) { mutableStateOf(emptySet<Int>()) }
  val ready = filaments.all { it.first.position in loaded }

  Dialog(onDismissRequest = onClose) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.width(560.dp).heightIn(max = 560.dp).clip(shape).background(Ink.ground).border(1.dp, Ink.border, shape)) {
      Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
        Text("Before you send ${job.job.jobName}", Modifier.weight(1f), style = Type.heading, maxLines = 1)
        Button("Close", onClose)
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.border))
      // Many filaments or long warnings scroll; the buttons below stay in reach.
      Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Text("Sliced for ${job.job.printer.name} · ${duration(job.printSeconds)} · ${grams(job.grams.sum())}")
        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
          Text("TICK EACH FILAMENT ONCE IT IS LOADED", style = Type.label)
          for ((filament, weight) in filaments) {
            val on = filament.position in loaded
            Row(
              Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).background(if (on) Ink.accent.copy(alpha = 0.07f) else Color.Transparent)
                .clickable(role = Role.Checkbox) { loaded = if (on) loaded - filament.position else loaded + filament.position }
                .semantics(mergeDescendants = true) { selected = on; contentDescription = (if (on) "Loaded: " else "Not loaded: ") + "${filament.position}, ${filament.color.name}" }
                .padding(horizontal = 10.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s),
            ) {
              Tick(on)
              Text("${filament.position}", Modifier.width(18.dp), style = Type.mono.copy(color = Ink.muted), maxLines = 1)
              Swatch(filament.color.hex)
              Text(filament.color.name, maxLines = 1)
              Text("${filament.material} · ${filament.slot}", Modifier.weight(1f), style = Type.muted, maxLines = 1)
              Text(grams(weight), style = Type.mono.copy(color = Ink.muted), maxLines = 1)
            }
          }
        }
        val warnings = job.job.warnings + if (job.rearranged) listOf("Parts were placed again to fit this printer.") else emptyList()
        for (warning in warnings) Text(warning, style = Type.body.copy(color = Ink.warn))
        Text("Which printer it goes to is chosen in $driverName.", style = Type.muted)
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.border))
      Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Button("Tick all", { loaded = filaments.map { it.first.position }.toSet() }, enabled = !ready)
        Box(Modifier.weight(1f))
        Button("Cancel", onClose)
        Button("Open in $driverName", onSend, kind = ButtonKind.Primary, enabled = ready)
      }
    }
  }
}
