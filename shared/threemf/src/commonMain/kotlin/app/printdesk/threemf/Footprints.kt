package app.printdesk.threemf

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * An object seen from above, for choosing one of its corners without its whole mesh. All of it is
 * in the object's own frame (see [ObjectCorner]) and about its main part; [placement] is the 3mf
 * transform that puts it on the plate.
 */
class Footprint(
  val partId: String,
  val low: FloatArray,
  val high: FloatArray,
  /** The outer edge as x, y pairs, anticlockwise, without the first one again at the end. */
  val outline: FloatArray,
  /** Where each corner's tip is, which is where its seam would be hidden. */
  val tips: Map<ObjectCorner, Pair<Float, Float>>,
  val placement: FloatArray,
  /** False when the object lies on its side on the plate, so that no corner of it prints upright. */
  val upright: Boolean,
)

object Footprints {
  /** How many cells the longer side is cut into to find the outline. */
  private const val CELLS = 256

  /** By object id, for the objects asked for or, when null, every one. Objects without geometry are left out. */
  fun read(archive: ThreeMfArchive, objectIds: Set<String>? = null): Map<String, Footprint> {
    val objects = ObjectParts.objects(archive).filter { objectIds == null || it.id in objectIds }
    val meshes = ObjectParts.meshes(archive, objects)
    return buildMap {
      for (obj in objects) {
        val shell = ObjectParts.shell(obj, meshes) ?: continue
        put(obj.id, Footprint(shell.part.mesh.id, shell.low, shell.high, outline(shell), ObjectCorner.entries.associateWith(shell::tip), obj.placement, obj.upright))
      }
    }
  }

  /** The silhouette from above, found on a grid and then straightened: close enough to recognise, and small. */
  private fun outline(shell: PartShape): FloatArray {
    val x0 = shell.low[0]; val y0 = shell.low[1]
    val box = floatArrayOf(x0, y0, shell.high[0], y0, shell.high[0], shell.high[1], x0, shell.high[1])
    val cell = max(shell.high[0] - x0, shell.high[1] - y0) / CELLS
    if (cell <= 0f) return box
    val columns = ceil((shell.high[0] - x0) / cell).toInt().coerceIn(1, CELLS)
    val rows = ceil((shell.high[1] - y0) / cell).toInt().coerceIn(1, CELLS)
    val filled = BooleanArray(columns * rows)
    val v = shell.vertices
    val t = shell.mesh.triangles
    for (i in t.indices step 3) {
      val a = t[i] * 3; val b = t[i + 1] * 3; val c = t[i + 2] * 3
      val ax = (v[a] - x0) / cell; val ay = (v[a + 1] - y0) / cell
      val bx = (v[b] - x0) / cell; val by = (v[b + 1] - y0) / cell
      val cx = (v[c] - x0) / cell; val cy = (v[c + 1] - y0) / cell
      val area = (bx - ax) * (cy - ay) - (cx - ax) * (by - ay)
      if (abs(area) < 1e-6f) continue
      for (row in max(0, floor(min(ay, min(by, cy))).toInt())..min(rows - 1, max(ay, max(by, cy)).toInt())) {
        for (column in max(0, floor(min(ax, min(bx, cx))).toInt())..min(columns - 1, max(ax, max(bx, cx)).toInt())) {
          val px = column + 0.5f; val py = row + 0.5f
          val w0 = ((bx - px) * (cy - py) - (cx - px) * (by - py)) / area
          val w1 = ((cx - px) * (ay - py) - (ax - px) * (cy - py)) / area
          if (w0 >= -1e-4f && w1 >= -1e-4f && 1 - w0 - w1 >= -1e-4f) filled[row * columns + column] = true
        }
      }
    }
    val start = largestPiece(filled, columns, rows) ?: return box
    val points = straighten(trace(filled, columns, rows, start))
    return FloatArray(points.size * 2) { i -> points[i / 2].let { if (i % 2 == 0) min(x0 + it.first * cell, shell.high[0]) else min(y0 + it.second * cell, shell.high[1]) } }
  }

  /** The lowest, leftmost cell of the piece with the most cells, or null when nothing is filled. */
  private fun largestPiece(filled: BooleanArray, columns: Int, rows: Int): Int? {
    val seen = BooleanArray(filled.size)
    var best: Int? = null
    var most = 0
    val queue = IntArray(filled.size)
    for (first in filled.indices) {
      if (!filled[first] || seen[first]) continue
      var head = 0
      var tail = 0
      queue[tail++] = first
      seen[first] = true
      while (head < tail) {
        val at = queue[head++]
        for (dy in -1..1) for (dx in -1..1) {
          val column = at % columns + dx
          val row = at / columns + dy
          if (column !in 0 until columns || row !in 0 until rows) continue
          val next = row * columns + column
          if (filled[next] && !seen[next]) { seen[next] = true; queue[tail++] = next }
        }
      }
      if (tail > most) { most = tail; best = first }
    }
    return best
  }

  /** Walks the edge of the piece holding [start] with the piece on the left, from cell corner to cell corner. */
  private fun trace(filled: BooleanArray, columns: Int, rows: Int, start: Int): List<Pair<Int, Int>> {
    fun at(column: Int, row: Int) = column in 0 until columns && row in 0 until rows && filled[row * columns + column]
    val dx = intArrayOf(1, 0, -1, 0)
    val dy = intArrayOf(0, 1, 0, -1)
    // The cell ahead on the left and on the right, as offsets from the corner, for each direction.
    val leftX = intArrayOf(0, -1, -1, 0); val leftY = intArrayOf(0, 0, -1, -1)
    val rightX = intArrayOf(0, 0, -1, -1); val rightY = intArrayOf(-1, 0, 0, -1)
    val out = ArrayList<Pair<Int, Int>>()
    val fromX = start % columns
    val fromY = start / columns
    var x = fromX
    var y = fromY
    var direction = 0
    do {
      x += dx[direction]
      y += dy[direction]
      val turned = when {
        at(x + rightX[direction], y + rightY[direction]) -> (direction + 3) % 4
        at(x + leftX[direction], y + leftY[direction]) -> direction
        else -> (direction + 1) % 4
      }
      if (turned != direction) out += x to y
      direction = turned
    } while (x != fromX || y != fromY || direction != 0)
    return out
  }

  /** Drops the points a person would not miss, which are mostly the steps of the grid. */
  private fun straighten(points: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
    if (points.size <= 4) return points
    val far = points.indices.maxBy { hypot((points[it].first - points[0].first).toDouble(), (points[it].second - points[0].second).toDouble()) }
    return (simplify(points.subList(0, far + 1)).dropLast(1) + simplify(points.subList(far, points.size) + points[0]).dropLast(1))
  }

  private fun simplify(points: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
    val (ax, ay) = points.first()
    val (bx, by) = points.last()
    val length = hypot((bx - ax).toDouble(), (by - ay).toDouble())
    var worst = 0.0
    var at = 0
    for (i in 1 until points.size - 1) {
      val (px, py) = points[i]
      val off = if (length == 0.0) hypot((px - ax).toDouble(), (py - ay).toDouble()) else abs((bx - ax) * (py - ay) - (by - ay) * (px - ax)) / length
      if (off > worst) { worst = off; at = i }
    }
    if (worst <= 1.0) return listOf(points.first(), points.last())
    return simplify(points.subList(0, at + 1)).dropLast(1) + simplify(points.subList(at, points.size))
  }
}
