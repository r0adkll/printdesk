package app.printdesk.threemf

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Hides an object's seam in one of its upright corners, by painting that corner the way a person
 * would with the slicer's seam tool (D103). On each layer the slicer puts the seam in the middle of
 * the longest painted stretch, so paint elsewhere on the object is taken off.
 */
object SeamPaint {
  /**
   * Which triangles belong to a corner. They are near its tip, the vertex farthest out along the
   * diagonal, and face along the diagonal.
   */
  data class Reach(
    /** How far from the tip a triangle's middle may be, in x and in y. */
    val distanceMm: Double = 12.0,
    /** On a small object the distance is at most this share of its shorter side. */
    val shareOfSide: Double = 0.25,
    /** How far a triangle may be turned from the diagonal, seen from above. */
    val angleDegrees: Double = 17.0,
    /** How much of a triangle's facing must be sideways; less is a floor or a ceiling. */
    val sideways: Double = 0.3,
  )

  sealed interface Outcome {
    data class Painted(val triangles: Int) : Outcome
    /** Nothing at that corner faces outward along it, as on a perfectly sharp one. The object was left as it was. */
    data object NothingThere : Outcome
    /** It could not be painted; [why] is for a person. The object was left as it was. */
    data class Refused(val why: String) : Outcome
  }

  class Result(val archive: ThreeMfArchive, /** By object id, for every corner asked for. */ val outcomes: Map<String, Outcome>)

  private const val ATTRIBUTE = "paint_seam"
  /** What the slicer writes for a triangle that is wholly a seam enforcer. */
  private const val ENFORCER = "4"

  /**
   * Paints each object in [corners], by object id. Only the seam paint of those objects changes;
   * every other byte of the archive's files stays.
   *
   * Objects copied in the slicer can share one mesh, and with it its paint. Such an object is
   * refused unless every other object of [printed] with that mesh asks for the same corner.
   * [printed] are the objects that matter, all of them when null: the ones on plates that are not
   * being sliced do not. [shells] names an object's main part, in place of its largest.
   */
  fun paint(
    archive: ThreeMfArchive,
    corners: Map<String, ObjectCorner>,
    printed: Set<String>? = null,
    shells: Map<String, String> = emptyMap(),
    reach: Reach = Reach(),
  ): Result {
    if (corners.isEmpty()) return Result(archive, emptyMap())
    val all = try { ObjectParts.objects(archive) } catch (e: XmlParseException) { emptyList() }
    val chosen = all.filter { it.id in corners }
    val meshes = try {
      ObjectParts.meshes(archive, chosen)
    } catch (e: XmlParseException) {
      return Result(archive, corners.mapValues { Outcome.Refused("the file's geometry could not be read") })
    }
    val users = all.filter { printed == null || it.id in printed || it.id in corners }
    val edits = HashMap<String, HashMap<Int, String?>>()

    val outcomes = corners.mapValues { (id, corner) ->
      val obj = chosen.firstOrNull { it.id == id } ?: return@mapValues Outcome.Refused("the file has no such object")
      val shell = ObjectParts.shell(obj, meshes, shells[id]) ?: return@mapValues Outcome.Refused("it has no geometry in the file")
      if (!obj.upright) return@mapValues Outcome.Refused("it lies on its side on the plate, so its corners do not print upright")
      if (users.any { it !== obj && it.shares(obj) && !(corners[it.id] == corner && it.sameAs(obj) && shells[it.id] == shells[id]) }) {
        return@mapValues Outcome.Refused("it shares its mesh with another object on the plate, so painting one would paint both")
      }
      val painted = facing(shell, corner, reach)
      if (painted.isEmpty()) return@mapValues Outcome.NothingThere
      for (part in obj.parts) {
        val bytes = archive[part.mesh.path] ?: continue
        val changes = edits.getOrPut(part.mesh.path) { HashMap() }
        meshes[part.mesh]?.tags?.forEach { if (ModelText.has(bytes, it, ATTRIBUTE)) changes[it] = null }
      }
      val changes = edits.getValue(shell.part.mesh.path)
      for (t in painted) changes[shell.mesh.tags[t]] = ENFORCER
      Outcome.Painted(painted.size)
    }
    var out = archive
    for ((path, changes) in edits) out = out.with(path, ModelText.withAttribute(archive[path]!!, ATTRIBUTE, changes))
    return Result(out, outcomes)
  }

  private fun ObjectPlace.shares(other: ObjectPlace): Boolean = parts.any { mine -> other.parts.any { it.mesh == mine.mesh } }

  /** True when both are put together from the same meshes in the same way, so the same corner means the same triangles. */
  private fun ObjectPlace.sameAs(other: ObjectPlace): Boolean =
    upright == other.upright && parts.size == other.parts.size &&
      parts.indices.all { parts[it].mesh == other.parts[it].mesh && parts[it].transform.contentEquals(other.parts[it].transform) }

  /** The triangles of [shell] at [corner], by number. */
  private fun facing(shell: PartShape, corner: ObjectCorner, reach: Reach): List<Int> {
    val v = shell.vertices
    val t = shell.mesh.triangles
    val (tipX, tipY) = shell.tip(corner)
    val near = min(reach.distanceMm, reach.shareOfSide * min(shell.high[0] - shell.low[0], shell.high[1] - shell.low[1]))
    val straight = cos(reach.angleDegrees * PI / 180)
    // A mirrored part has its triangles wound the other way round.
    val m = shell.part.transform
    val mirrored = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6]) < 0
    val outward = if (mirrored) -1 else 1
    return (0 until t.size / 3).filter { i ->
      val a = t[i * 3] * 3; val b = t[i * 3 + 1] * 3; val c = t[i * 3 + 2] * 3
      if (abs((v[a] + v[b] + v[c]) / 3.0 - tipX) >= near || abs((v[a + 1] + v[b + 1] + v[c + 1]) / 3.0 - tipY) >= near) return@filter false
      val ux = v[b].toDouble() - v[a]; val uy = v[b + 1].toDouble() - v[a + 1]; val uz = v[b + 2].toDouble() - v[a + 2]
      val wx = v[c].toDouble() - v[a]; val wy = v[c + 1].toDouble() - v[a + 1]; val wz = v[c + 2].toDouble() - v[a + 2]
      val nx = (uy * wz - uz * wy) * outward; val ny = (uz * wx - ux * wz) * outward; val nz = ux * wy - uy * wx
      val flat = sqrt(nx * nx + ny * ny)
      val length = sqrt(flat * flat + nz * nz)
      length > 1e-9 && flat / length > reach.sideways && (nx * corner.x + ny * corner.y) / (sqrt(2.0) * flat) > straight
    }
  }
}
