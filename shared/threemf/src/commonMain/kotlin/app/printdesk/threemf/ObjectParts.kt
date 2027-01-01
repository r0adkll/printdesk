package app.printdesk.threemf

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The four upright corners of an object, by its own axes: the frame its parts are put together in,
 * before the plate places it. Turning or flipping the object on the plate does not change which
 * corner is which. [x] and [y] point along the corner's diagonal.
 */
enum class ObjectCorner(val x: Int, val y: Int) {
  LOW_X_LOW_Y(-1, -1),
  HIGH_X_LOW_Y(1, -1),
  LOW_X_HIGH_Y(-1, 1),
  HIGH_X_HIGH_Y(1, 1),
}

/** A mesh in a model file, which several parts may be made from. */
internal data class MeshRef(val path: String, val id: String)

/** One part of an object: the mesh it is made from and how the object places it. */
internal class PartPlace(val mesh: MeshRef, val transform: FloatArray, val ordinary: Boolean)

/** An object, its parts, and where the plate puts it. */
internal class ObjectPlace(val id: String, val parts: List<PartPlace>, val placement: FloatArray) {
  /** False when it lies on its side, so that its own up is not the printer's. */
  val upright: Boolean get() {
    val length = sqrt(placement[6] * placement[6] + placement[7] * placement[7] + placement[8] * placement[8])
    return length > 0 && abs(placement[8]) / length > 0.999f
  }
}

/** A part's mesh moved into its object's frame, with the box around it. */
internal class PartShape(val part: PartPlace, val mesh: MeshText, val vertices: FloatArray) {
  val low = FloatArray(3) { Float.MAX_VALUE }
  val high = FloatArray(3) { -Float.MAX_VALUE }
  init {
    for (i in vertices.indices) { low[i % 3] = min(low[i % 3], vertices[i]); high[i % 3] = max(high[i % 3], vertices[i]) }
  }
  val volume: Float get() = (high[0] - low[0]) * (high[1] - low[1]) * (high[2] - low[2])

  /** The vertex farthest out along [corner]'s diagonal, as x and y. Blocks that stick out of a side do not move it, as they would the box's corner. */
  fun tip(corner: ObjectCorner): Pair<Float, Float> {
    var best = 0
    var far = -Float.MAX_VALUE
    for (i in vertices.indices step 3) {
      val along = vertices[i] * corner.x + vertices[i + 1] * corner.y
      if (along > far) { far = along; best = i }
    }
    return vertices[best] to vertices[best + 1]
  }
}

internal object ObjectParts {
  /** Every object of the file that is made of parts in other model files, which is how slicers write them. */
  fun objects(archive: ThreeMfArchive): List<ObjectPlace> {
    val root = Xml.parse(archive.text(ThreeMfMeshes.ROOT_MODEL) ?: return emptyList())
    val placements = HashMap<String, FloatArray>()
    for (item in root.elements("build").flatMap { it.elements("item") }) {
      val id = item.attributes["objectid"] ?: continue
      if (id !in placements) placements[id] = ThreeMfMeshes.transformOf(item.attributes["transform"])
    }
    // Modifiers, cutters and support shapes are parts too, but nothing of theirs is printed.
    val extras = archive.text(ThreeMfArchive.MODEL_SETTINGS)?.let(Xml::parse)?.elements("object").orEmpty().flatMap { obj ->
      obj.elements("part").filter { it.attributes["subtype"] !in setOf(null, "", "normal_part") }.map { PartRef(obj.attributes["id"].orEmpty(), it.attributes["id"].orEmpty()) }
    }.toSet()
    return root.elements("resources").flatMap { it.elements("object") }.mapNotNull { obj ->
      val id = obj.attributes["id"] ?: return@mapNotNull null
      val parts = obj.elements("components").flatMap { it.elements("component") }.mapNotNull { component ->
        val partId = component.attributes["objectid"]
        val path = component.attributes["p:path"]?.trimStart('/')
        if (partId == null || path == null) null else PartPlace(MeshRef(path, partId), ThreeMfMeshes.transformOf(component.attributes["transform"]), PartRef(id, partId) !in extras)
      }
      ObjectPlace(id, parts, placements[id] ?: ThreeMfMeshes.IDENTITY)
    }
  }

  /** The meshes the given objects are made from, each file read once. */
  fun meshes(archive: ThreeMfArchive, objects: List<ObjectPlace>): Map<MeshRef, MeshText> = buildMap {
    for ((path, refs) in objects.flatMap { it.parts }.map { it.mesh }.distinct().groupBy { it.path }) {
      val bytes = archive[path] ?: continue
      for ((id, mesh) in ModelText.meshes(bytes, refs.map { it.id }.toSet())) put(MeshRef(path, id), mesh)
    }
  }

  /** The part that is the object's shell: [partId] when given, otherwise the one with the largest box. Null when it has no geometry. */
  fun shell(obj: ObjectPlace, meshes: Map<MeshRef, MeshText>, partId: String? = null): PartShape? =
    obj.parts.filter { if (partId == null) it.ordinary else it.mesh.id == partId }.mapNotNull { part ->
      val mesh = meshes[part.mesh]?.takeIf { it.triangles.isNotEmpty() } ?: return@mapNotNull null
      val vertices = FloatArray(mesh.vertices.size)
      for (i in vertices.indices step 3) ThreeMfMeshes.apply(part.transform, floatArrayOf(mesh.vertices[i], mesh.vertices[i + 1], mesh.vertices[i + 2])).copyInto(vertices, i)
      PartShape(part, mesh, vertices)
    }.maxByOrNull { it.volume }
}
