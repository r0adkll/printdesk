package app.printdesk.desktop

import app.printdesk.model.MeshPart
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A job's parts as one thing to look at from any side (D84). Drawn here, a pixel at a time, with
 * no graphics card asked for: the model is centred, turned, and each triangle filled in its slot's
 * color, lit from over the viewer's shoulder, nearest surface winning. [marks] are drawn with it
 * but are no part of it: they do not move its middle, its size or its count of triangles.
 */
class Solid(parts: List<MeshPart>, marks: List<MeshPart> = emptyList()) {
  private val drawn = parts + marks
  /** The slots that have geometry, in the order colors are given to [render]. */
  val slots: List<String> = drawn.map { it.slotId }.distinct()
  val triangles: Int = parts.sumOf { it.triangles.size / 3 }

  private val x: FloatArray
  private val y: FloatArray
  private val z: FloatArray
  private val corners: IntArray
  private val slotOf: IntArray
  /** The distance from the middle to the farthest point, in millimetres. */
  val radius: Float

  init {
    val count = drawn.sumOf { it.vertices.size / 3 }
    val own = parts.sumOf { it.vertices.size / 3 }
    val all = drawn.sumOf { it.triangles.size / 3 }
    x = FloatArray(count); y = FloatArray(count); z = FloatArray(count)
    corners = IntArray(all * 3)
    slotOf = IntArray(all)
    var v = 0
    var t = 0
    for (part in drawn) {
      val base = v
      for (i in part.vertices.indices step 3) { x[v] = part.vertices[i]; y[v] = part.vertices[i + 1]; z[v] = part.vertices[i + 2]; v++ }
      val slot = slots.indexOf(part.slotId)
      for (i in part.triangles.indices step 3) {
        corners[t * 3] = base + part.triangles[i]; corners[t * 3 + 1] = base + part.triangles[i + 1]; corners[t * 3 + 2] = base + part.triangles[i + 2]
        slotOf[t++] = slot
      }
    }
    // Centred on the middle of its box, so it turns about itself.
    for (axis in listOf(x, y, z)) {
      if (own == 0) continue
      var low = axis[0]; var high = axis[0]
      for (i in 0 until own) { low = min(low, axis[i]); high = max(high, axis[i]) }
      val middle = (low + high) / 2
      for (i in axis.indices) axis[i] -= middle
    }
    var far = 0f
    for (i in 0 until own) far = max(far, x[i] * x[i] + y[i] * y[i] + z[i] * z[i])
    radius = sqrt(far).coerceAtLeast(1f)
  }

  /**
   * Draws the model [width] by [height] and answers the pixels as ARGB. [yaw] turns it about its
   * upright axis and [pitch] tips its top toward the viewer, in radians; [zoom] 1 fits it in view.
   * [colors] are RGB, one per slot in the order of [slots].
   */
  fun render(width: Int, height: Int, yaw: Float, pitch: Float, zoom: Float, colors: IntArray, background: Int): IntArray {
    val pixels = IntArray(width * height) { background }
    if (width <= 0 || height <= 0) return pixels
    val depth = FloatArray(width * height) { Float.MAX_VALUE }
    val cy = cos(yaw); val sy = sin(yaw); val cp = cos(pitch); val sp = sin(pitch)
    val scale = min(width, height) / (2f * radius) * 0.92f * zoom
    val px = FloatArray(x.size); val py = FloatArray(x.size); val pd = FloatArray(x.size)
    for (i in x.indices) {
      val x1 = x[i] * cy - y[i] * sy
      val y1 = x[i] * sy + y[i] * cy
      px[i] = width / 2f + x1 * scale
      py[i] = height / 2f - (y1 * sp + z[i] * cp) * scale
      pd[i] = (y1 * cp - z[i] * sp) * scale
    }
    // The light comes from over the viewer's left shoulder, in the picture's own directions.
    val lx = -0.35f; val ly = -0.45f; val ld = -0.82f
    for (t in slotOf.indices) {
      val a = corners[t * 3]; val b = corners[t * 3 + 1]; val c = corners[t * 3 + 2]
      val ax = px[a]; val ay = py[a]; val bx = px[b]; val by = py[b]; val cx = px[c]; val cyy = py[c]
      val area = (bx - ax) * (cyy - ay) - (by - ay) * (cx - ax)
      if (area == 0f) continue
      val left = max(0, min(ax, min(bx, cx)).toInt()); val right = min(width - 1, max(ax, max(bx, cx)).toInt() + 1)
      val top = max(0, min(ay, min(by, cyy)).toInt()); val bottom = min(height - 1, max(ay, max(by, cyy)).toInt() + 1)
      if (left > right || top > bottom) continue
      // How squarely the face meets the light; either side of a face counts, as parts are not always wound alike.
      val ux = bx - ax; val uy = by - ay; val ud = pd[b] - pd[a]
      val vx = cx - ax; val vy = cyy - ay; val vd = pd[c] - pd[a]
      val nx = uy * vd - ud * vy; val ny = ud * vx - ux * vd; val nd = ux * vy - uy * vx
      val length = sqrt(nx * nx + ny * ny + nd * nd)
      val lit = 0.32f + 0.68f * if (length == 0f) 0f else abs(nx * lx + ny * ly + nd * ld) / length
      val rgb = colors.getOrElse(slotOf[t]) { 0x8A8F98 }
      // A little light of its own on every face, so that a black part still shows its shape.
      val glow = 30f * lit
      val color = (0xFF shl 24) or
        (min(255f, (rgb shr 16 and 255) * lit + glow).toInt() shl 16) or (min(255f, (rgb shr 8 and 255) * lit + glow).toInt() shl 8) or min(255f, (rgb and 255) * lit + glow).toInt()
      val inverse = 1f / area
      for (row in top..bottom) {
        val yy = row + 0.5f
        for (column in left..right) {
          val xx = column + 0.5f
          val w0 = ((bx - xx) * (cyy - yy) - (by - yy) * (cx - xx)) * inverse
          val w1 = ((cx - xx) * (ay - yy) - (cyy - yy) * (ax - xx)) * inverse
          val w2 = 1f - w0 - w1
          if (w0 < 0f || w1 < 0f || w2 < 0f) continue
          val d = w0 * pd[a] + w1 * pd[b] + w2 * pd[c]
          val at = row * width + column
          if (d < depth[at]) { depth[at] = d; pixels[at] = color }
        }
      }
    }
    return pixels
  }
}
