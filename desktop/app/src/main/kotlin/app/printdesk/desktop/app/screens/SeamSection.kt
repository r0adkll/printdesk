package app.printdesk.desktop.app.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Type
import app.printdesk.desktop.cornerOf
import app.printdesk.model.Job
import app.printdesk.model.JobObject
import app.printdesk.model.JobSeam
import app.printdesk.model.ObjectShape
import app.printdesk.model.SaveJobSeam
import app.printdesk.model.SeamCorner
import app.printdesk.model.asPart
import app.printdesk.model.title
import kotlin.math.hypot

private val WIDE = 168.dp
private val TALL = 132.dp
/** Room around the outline for the dots, which stand just outside the corners. */
private const val MARGIN = 22f
private const val OUT = 9f
private val PRESS = 22.dp

/** Where each object of a job has its seam hidden (D103): an outline from above, with a dot to press at each corner. */
@Composable
internal fun SeamSection(job: Job, seams: List<JobSeam>, onSave: (SaveJobSeam) -> Unit) {
  // Nothing to choose from: a server from before seam corners names no objects.
  val lost = seams.filter { seam -> seam.job == job.name && job.objects.none { it.name == seam.objectName && it.occurrence == seam.occurrence } }
  if (job.objects.isEmpty() && lost.isEmpty()) return
  Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
    Text("SEAM", style = Type.label)
    Text("The seam is hidden at the chosen corner. Choosing one replaces any seam painting on that object from Bambu Studio.", style = Type.muted)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)) {
      for (obj in job.objects) {
        ObjectSeam(obj, title(obj, job), seams.cornerOf(job.name, obj)) { onSave(SaveJobSeam(job.name, obj.name, obj.occurrence, it)) }
      }
    }
    if (job.objects.any { it.shape != null }) Text("Each is drawn as it sits on the plate, seen from above with the plate’s front at the bottom.", style = Type.label)
    for (seam in lost) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Text("A corner is chosen for ${seam.objectName}, which this version does not have.", Modifier.weight(1f, fill = false), style = Type.body.copy(color = Ink.warn))
        Button("Clear it", { onSave(SaveJobSeam(seam.job, seam.objectName, seam.occurrence, null)) })
      }
    }
  }
}

/** The object's name, with its number when another of the job has the same. */
private fun title(obj: JobObject, job: Job) = title(obj.asPart, job.objects.map { it.asPart })

@Composable
private fun ObjectSeam(obj: JobObject, title: String, chosen: SeamCorner?, onPick: (SeamCorner?) -> Unit) {
  val card = RoundedCornerShape(8.dp)
  Column(
    Modifier.width(WIDE + Space.m * 2).clip(card).background(Ink.raised).border(1.dp, Ink.border, card).padding(Space.m),
    verticalArrangement = Arrangement.spacedBy(Space.s),
  ) {
    Text(title, style = Type.heading, maxLines = 1)
    val shape = obj.shape
    when {
      shape == null -> Text("The file has no geometry for it, so there is no corner to choose.", style = Type.muted)
      !shape.upright -> Text("It lies on its side on the plate, so none of its corners prints upright.", style = Type.muted)
      else -> Corners(shape, title, chosen, onPick)
    }
    Text(if (chosen == null) "As the file has it" else shape?.words(chosen)?.replaceFirstChar(Char::uppercase) ?: "A corner is chosen", style = if (chosen == null) Type.muted else Type.body, maxLines = 1)
    // Where there is no corner to press, this is only for taking back one chosen before.
    if (chosen == null && shape?.upright != true) return@Column
    val none = chosen == null
    val edge = RoundedCornerShape(7.dp)
    Box(
      Modifier.fillMaxWidth().clip(edge).border(1.dp, if (none) Ink.accent else Ink.border, edge)
        .clickable(role = Role.RadioButton) { if (!none) onPick(null) }
        .semantics { selected = none; contentDescription = "No corner for $title" }
        .padding(horizontal = 10.dp, vertical = 6.dp),
    ) { Text("No corner", style = Type.body.copy(color = if (none) Ink.accentText else Ink.text)) }
  }
}

/** An object's outline as it sits on the plate, to fit a picture of this size, or to take up a [share] of it. */
internal class DrawnOutline private constructor(private val edge: List<List<Double>>, private val wide: Dp, private val tall: Dp, margin: Float, share: Float) {
  private val left = edge.minOf { it[0] }
  private val right = edge.maxOf { it[0] }
  private val front = edge.minOf { it[1] }
  private val back = edge.maxOf { it[1] }
  private val scale = minOf((wide.value - 2 * margin) / (right - left).coerceAtLeast(0.1), (tall.value - 2 * margin) / (back - front).coerceAtLeast(0.1)).toFloat() * share

  // In dp from the picture's top left. The plate's y goes up the picture.
  fun across(x: Double) = wide.value / 2 + (x - (left + right) / 2).toFloat() * scale
  fun down(y: Double) = tall.value / 2 - (y - (front + back) / 2).toFloat() * scale

  fun DrawScope.draw(fill: Color, line: Color) {
    val path = Path()
    edge.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(across(x) * density, down(y) * density) else path.lineTo(across(x) * density, down(y) * density) }
    path.close()
    drawPath(path, fill)
    drawPath(path, line, style = Stroke(1.5f * density))
  }

  companion object {
    /** Null when it has none. */
    operator fun invoke(shape: ObjectShape, wide: Dp, tall: Dp, margin: Float, share: Float = 1f): DrawnOutline? =
      shape.outline.map { shape.onPlate(it.x, it.y, shape.low[2]) }.ifEmpty { null }?.let { DrawnOutline(it, wide, tall, margin, share) }
  }
}

/** The outline with its four dots. Everything is placed by where it is on the plate; only the scale is the picture's. */
@Composable
private fun Corners(shape: ObjectShape, title: String, chosen: SeamCorner?, onPick: (SeamCorner) -> Unit) {
  val drawn = DrawnOutline(shape, WIDE, TALL, MARGIN) ?: return

  Box(Modifier.size(WIDE, TALL)) {
    Canvas(Modifier.matchParentSize()) { with(drawn) { draw(Ink.hover, Ink.muted) } }
    for ((corner, at) in shape.corners) {
      val on = corner == chosen
      val tip = shape.onPlate(at.x, at.y, shape.low[2])
      val beyond = shape.onPlate(at.x + corner.x, at.y + corner.y, shape.low[2])
      val dx = beyond[0] - tip[0]; val dy = beyond[1] - tip[1]
      val length = hypot(dx, dy).coerceAtLeast(1e-6)
      val x = drawn.across(tip[0]) + (dx / length).toFloat() * OUT
      val y = drawn.down(tip[1]) - (dy / length).toFloat() * OUT
      Box(
        Modifier.offset(x.dp - PRESS / 2, y.dp - PRESS / 2).size(PRESS).clip(CircleShape)
          .clickable(role = Role.RadioButton) { if (!on) onPick(corner) }
          .semantics { selected = on; contentDescription = "Seam at ${shape.words(corner)} of $title" },
        contentAlignment = Alignment.Center,
      ) {
        Box(Modifier.size(if (on) 14.dp else 11.dp).clip(CircleShape).background(if (on) Ink.accent else Ink.ground).border(1.5.dp, if (on) Ink.accent else Ink.muted, CircleShape))
      }
    }
  }
}
