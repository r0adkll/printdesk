package app.printdesk.desktop.app.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.MachineWatch
import app.printdesk.desktop.app.Target
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.PickBox
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Type

// How a machine is shown and chosen wherever a job names one (D98, D99, D107).

/** The small mark before a machine. */
internal sealed interface Mark {
  data object Idle : Mark
  /** At work, [percent] of the way when that is known. */
  data class Busy(val percent: Int? = null, val paused: Boolean = false) : Mark
  data object Unread : Mark
  data object NoMachine : Mark
  /** It answered, but not with a state the app knows. */
  data object Unclear : Mark
}

/** Everywhere a print can go: each machine, and each printer that has none. In the server's order. */
internal fun MachineWatch.targets(): List<Target> = printers.flatMap { printer ->
  of(printer.id).orEmpty().map { Target(printer.id, it.id) }.ifEmpty { listOf(Target(printer.id)) }
}

/** What a target is called, or null when it is no longer there. */
internal fun MachineWatch.nameOf(target: Target): String? =
  if (target.machineId == null) printer(target.printerId)?.name else machines?.machines?.firstOrNull { it.id == target.machineId }?.name

private fun MachineWatch.look(target: Target): Pair<Mark?, String?> {
  val machine = machines?.machines?.firstOrNull { it.id == target.machineId }
  return when {
    machine != null -> said(machine).let { said -> said?.first to (state(machine.id)?.words() ?: said?.second) }
    target.machineId == null && machines != null && of(target.printerId).isNullOrEmpty() -> Mark.NoMachine to "no machine set up"
    else -> null to null
  }
}

/** A machine's mark, name and what it is doing. [fallback] names one that is no longer there. */
@Composable
internal fun MachineName(watch: MachineWatch, target: Target, fallback: String, modifier: Modifier = Modifier, words: Boolean = true) {
  val (mark, doing) = watch.look(target)
  Row(modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    mark?.let { MarkShape(it) }
    // Where room is short it is what the machine is doing that gives way, not which one it is.
    Text(watch.nameOf(target) ?: fallback, maxLines = 1)
    if (words && doing != null) Text(doing, Modifier.weight(1f, fill = false), style = if (mark == Mark.Unread) Type.body.copy(color = Ink.warn) else Type.muted, maxLines = 1)
  }
}

/** Chooses a machine among all there are, with what each is doing. A printer without one is there by itself. */
@Composable
internal fun MachinePick(watch: MachineWatch, label: String, chosen: Target?, onChoose: (Target) -> Unit, modifier: Modifier = Modifier, fallback: String? = null, placeholder: String = "Choose a machine", enabled: Boolean = true) {
  PickBox(
    label, watch.targets(), chosen, onChoose, modifier, enabled = enabled,
    item = { target -> MachineName(watch, target, "", Modifier.fillMaxWidth().semantics { stateDescription = watch.look(target).second.orEmpty() }) },
  ) {
    if (chosen == null) Text(placeholder, maxLines = 1) else MachineName(watch, chosen, fallback ?: placeholder)
  }
}

/** When the machines were read, that they are being read, or that what is shown is how they are. */
internal fun MachineWatch.age(): String? = when {
  reading -> "reading machines…"
  isLive -> "machines live"
  else -> readAt?.let { "machines read at ${timeOf(it)}" }
}

@Composable
internal fun ReadAt(watch: MachineWatch) {
  watch.age()?.let { Text(it, style = Type.label, maxLines = 1) }
}

/** A [mark] drawn. */
@Composable
internal fun MarkShape(mark: Mark) {
  val idle = Ink.ok
  val warn = Ink.warn
  val none = Ink.subtle
  val done = if (mark is Mark.Busy && mark.paused) warn else Ink.text
  val rest = Color(0xFF454A54)
  val round = mark is Mark.Idle || mark is Mark.NoMachine || mark is Mark.Unclear
  Canvas(Modifier.size(if (round) 8.dp else 10.dp)) {
    when (mark) {
      Mark.Idle -> drawCircle(idle)
      Mark.Unclear -> drawCircle(none)
      is Mark.Busy -> {
        drawCircle(rest)
        drawArc(done, startAngle = -90f, sweepAngle = 3.6f * (mark.percent ?: 50).coerceIn(0, 100), useCenter = true)
      }
      Mark.Unread -> drawPath(
        Path().apply {
          moveTo(size.width / 2, 0f)
          lineTo(size.width, size.height)
          lineTo(0f, size.height)
          close()
        },
        warn,
      )
      Mark.NoMachine -> {
        val line = 1.5.dp.toPx()
        val radius = (size.minDimension - line) / 2
        // Six dashes around, whatever the screen's scale.
        val dash = (2 * Math.PI * radius / 12).toFloat()
        drawCircle(none, radius, style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))))
      }
    }
  }
}

@Composable
internal fun Dot(color: Color) = Box(Modifier.size(7.dp).clip(CircleShape).background(color))
