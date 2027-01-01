package app.printdesk.model

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.floor
import kotlinx.serialization.Serializable

/**
 * An upright corner of an object, by the object's own axes as it was designed and not as the plate
 * turns it: choosing one survives the object being moved, turned or flipped there. [x] and [y]
 * point along the corner's diagonal.
 */
@Serializable
enum class SeamCorner(val x: Int, val y: Int) {
  LOW_X_LOW_Y(-1, -1),
  HIGH_X_LOW_Y(1, -1),
  LOW_X_HIGH_Y(-1, 1),
  HIGH_X_HIGH_Y(1, 1),
}

/**
 * Where one object's seam is hidden. By names, as recipes are, so that it outlives a version (D30).
 * Objects of one job can share a name; [occurrence] then says which, counting those of that name
 * from 1 in the file's order.
 */
@Serializable
data class JobSeam(val job: String, val objectName: String, val occurrence: Int = 1, val corner: SeamCorner)

/** Chooses the corner for one object of the latest version, or with none goes back to the seam the file has. */
@Serializable
data class SaveJobSeam(val job: String, val objectName: String, val occurrence: Int = 1, val corner: SeamCorner? = null)

/** One object of a job: the parts that are moved and printed as one thing. */
@Serializable
data class JobObject(
  val objectId: String,
  val name: String,
  /** Which of the job's objects of this name it is, from 1. */
  val occurrence: Int,
  /** Given for a project's latest version only, which is the one that prints. Null when the file has no geometry for it. */
  val shape: ObjectShape? = null,
)

/** A point seen from above, in millimetres. */
@Serializable
data class FlatPoint(val x: Double, val y: Double)

/** A corner and where on the object it is. */
@Serializable
data class CornerSpot(val corner: SeamCorner, val at: FlatPoint)

/** An object seen from above, in its own frame, by its largest part. Enough to draw it and choose a corner. */
@Serializable
data class ObjectShape(
  /** The silhouette's outer edge, in order; the last point joins the first. */
  val outline: List<FlatPoint>,
  val corners: List<CornerSpot>,
  /** The box around it: x, y and z. */
  val low: List<Double>,
  val high: List<Double>,
  /** How the plate places it, as a 3mf transform: three rows of three, then the move. */
  val placement: List<Double>,
  /** False when it lies on its side on the plate. No corner of it then prints upright, so there is none to choose. */
  val upright: Boolean,
) {
  /** Where a point of the object is on the plate, as x, y and z. */
  fun onPlate(x: Double, y: Double, z: Double): List<Double> = List(3) { x * placement[it] + y * placement[3 + it] + z * placement[6 + it] + placement[9 + it] }

  /**
   * Which corner this is to someone looking down at the plate from its front: "back left", or
   * "left" when the object is turned so that its corners point straight to the sides.
   */
  fun words(corner: SeamCorner): String {
    val x = corner.x * placement[0] + corner.y * placement[3]
    val y = corner.x * placement[1] + corner.y * placement[4]
    return DIRECTIONS[floor((atan2(y, x) + 2 * PI) / (PI / 4) + 0.5).toInt() % 8]
  }
}

/** Anticlockwise from the plate's right-hand side. */
private val DIRECTIONS = listOf("right", "back right", "back", "back left", "left", "front left", "front", "front right")
