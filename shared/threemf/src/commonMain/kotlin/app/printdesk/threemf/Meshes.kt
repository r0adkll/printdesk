package app.printdesk.threemf

/**
 * The triangles of one part, already moved to where the part sits on its plate.
 * [vertices] holds x, y, z in millimetres, three numbers per vertex; [triangles] holds three
 * vertex numbers per triangle.
 */
class PartMesh(val objectId: String, val partId: String, val vertices: FloatArray, val triangles: IntArray)

/**
 * Reads part geometry from a Bambu-flavoured 3mf. The top-level model lists each object as a set
 * of components that live in other files of the archive, and places each object with a build
 * item; a component's id is the part id the model settings use.
 */
object ThreeMfMeshes {
  internal const val ROOT_MODEL = "3D/3dmodel.model"

  /** Meshes of every part of the given objects. Objects and parts without geometry are left out. */
  fun read(archive: ThreeMfArchive, objectIds: Set<String>): List<PartMesh> {
    val root = Xml.parse(archive.text(ROOT_MODEL) ?: return emptyList())
    val placements = root.elements("build").flatMap { it.elements("item") }
      .associate { it.attributes["objectid"].orEmpty() to transformOf(it.attributes["transform"]) }
    val files = HashMap<String, XmlElement>()
    val out = mutableListOf<PartMesh>()

    for (obj in root.elements("resources").flatMap { it.elements("object") }) {
      val objectId = obj.attributes["id"] ?: continue
      if (objectId !in objectIds) continue
      val placement = placements[objectId] ?: IDENTITY
      for (component in obj.elements("components").flatMap { it.elements("component") }) {
        val partId = component.attributes["objectid"] ?: continue
        val path = (component.attributes["p:path"] ?: continue).trimStart('/')
        val file = files.getOrPut(path) { Xml.parse(archive.text(path) ?: continue) }
        val mesh = file.elements("resources").flatMap { it.elements("object") }
          .firstOrNull { it.attributes["id"] == partId }?.elements("mesh")?.firstOrNull() ?: continue
        val local = transformOf(component.attributes["transform"])

        val vertexElements = mesh.elements("vertices").flatMap { it.elements("vertex") }
        val vertices = FloatArray(vertexElements.size * 3)
        vertexElements.forEachIndexed { i, v ->
          val p = apply(placement, apply(local, floatArrayOf(v.float("x"), v.float("y"), v.float("z"))))
          p.copyInto(vertices, i * 3)
        }
        val triangleElements = mesh.elements("triangles").flatMap { it.elements("triangle") }
        val triangles = IntArray(triangleElements.size * 3)
        triangleElements.forEachIndexed { i, t ->
          triangles[i * 3] = t.int("v1"); triangles[i * 3 + 1] = t.int("v2"); triangles[i * 3 + 2] = t.int("v3")
        }
        if (triangles.isNotEmpty()) out += PartMesh(objectId, partId, vertices, triangles)
      }
    }
    return out
  }

  internal val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f)

  /** A 3mf transform: three rows of rotation and scale, then the translation. */
  internal fun transformOf(text: String?): FloatArray {
    val numbers = text?.trim()?.split(Regex("\\s+"))?.mapNotNull { it.toFloatOrNull() } ?: return IDENTITY
    return if (numbers.size == 12) numbers.toFloatArray() else IDENTITY
  }

  internal fun apply(t: FloatArray, p: FloatArray) = floatArrayOf(
    p[0] * t[0] + p[1] * t[3] + p[2] * t[6] + t[9],
    p[0] * t[1] + p[1] * t[4] + p[2] * t[7] + t[10],
    p[0] * t[2] + p[1] * t[5] + p[2] * t[8] + t[11],
  )

  private fun XmlElement.float(name: String) = attributes[name]?.toFloatOrNull() ?: 0f
  private fun XmlElement.int(name: String) = attributes[name]?.toIntOrNull() ?: 0
}
