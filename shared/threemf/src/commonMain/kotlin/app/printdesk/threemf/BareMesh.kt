package app.printdesk.threemf

import kotlin.math.max
import kotlin.math.min

/** A triangle mesh with a name. [vertices] holds x, y, z in millimetres; [triangles] three vertex numbers each. */
class NamedMesh(val name: String, val vertices: FloatArray, val triangles: IntArray)

/** Several meshes that belong together, such as the bodies of one model. They become the parts of one object. */
class MeshGroup(val name: String, val meshes: List<NamedMesh>)

class NotAMeshException(message: String) : Exception(message)

/** Reads STL files, both the binary and the text kind. */
object Stl {
  fun read(bytes: ByteArray, name: String): NamedMesh {
    val triangleCount = if (bytes.size >= 84) int(bytes, 80).toLong() and 0xFFFFFFFFL else -1
    val corners = if (triangleCount >= 0 && bytes.size.toLong() == 84 + 50 * triangleCount) binary(bytes, triangleCount.toInt()) else text(bytes)
    if (corners.size < 9) throw NotAMeshException("the STL file has no triangles")
    return weld(name, corners)
  }

  private fun int(b: ByteArray, at: Int) =
    (b[at].toInt() and 0xFF) or (b[at + 1].toInt() and 0xFF shl 8) or (b[at + 2].toInt() and 0xFF shl 16) or (b[at + 3].toInt() and 0xFF shl 24)

  private fun binary(bytes: ByteArray, count: Int): FloatArray {
    val out = FloatArray(count * 9)
    for (t in 0 until count) {
      val at = 84 + t * 50 + 12 // past the normal
      for (i in 0 until 9) out[t * 9 + i] = Float.fromBits(int(bytes, at + i * 4))
    }
    return out
  }

  private fun text(bytes: ByteArray): FloatArray {
    val source = bytes.decodeToString()
    if (!source.trimStart().startsWith("solid")) throw NotAMeshException("the file is neither a 3mf nor an STL")
    val numbers = ArrayList<Float>()
    var at = source.indexOf("vertex")
    while (at >= 0) {
      val end = source.indexOf('\n', at).let { if (it < 0) source.length else it }
      val parts = source.substring(at + 6, end).trim().split(Regex("\\s+"))
      if (parts.size < 3) throw NotAMeshException("the STL file has a vertex without three numbers")
      for (i in 0 until 3) numbers += parts[i].toFloatOrNull() ?: throw NotAMeshException("the STL file has a vertex that is not a number")
      at = source.indexOf("vertex", end)
    }
    if (numbers.size % 9 != 0) throw NotAMeshException("the STL file ends in the middle of a triangle")
    return numbers.toFloatArray()
  }

  /** An STL repeats each corner for every triangle that uses it; a 3mf wants each one once. */
  private fun weld(name: String, corners: FloatArray): NamedMesh {
    data class Key(val x: Int, val y: Int, val z: Int)
    val seen = HashMap<Key, Int>()
    val vertices = ArrayList<Float>()
    val triangles = IntArray(corners.size / 3)
    for (i in triangles.indices) {
      val x = corners[i * 3]; val y = corners[i * 3 + 1]; val z = corners[i * 3 + 2]
      if (x.isNaN() || y.isNaN() || z.isNaN() || x.isInfinite() || y.isInfinite() || z.isInfinite()) throw NotAMeshException("the STL file has a vertex that is not a number")
      triangles[i] = seen.getOrPut(Key(x.toRawBits(), y.toRawBits(), z.toRawBits())) {
        vertices += x; vertices += y; vertices += z
        vertices.size / 3 - 1
      }
    }
    return NamedMesh(name, vertices.toFloatArray(), triangles)
  }
}

/** Reads the geometry of a 3mf that carries no slicer project: what CAD programs export. */
object PlainThreeMf {
  private val UNIT_MM = mapOf("micron" to 0.001f, "millimeter" to 1f, "centimeter" to 10f, "inch" to 25.4f, "foot" to 304.8f, "meter" to 1000f)
  private val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f)

  /** One group per item the file places on the bed, with every mesh moved to where the file puts it. */
  fun read(archive: ThreeMfArchive, fallbackName: String): List<MeshGroup> {
    val rootPath = "3D/3dmodel.model"
    val files = HashMap<String, XmlElement?>()
    fun file(path: String) = files.getOrPut(path) { archive.text(path)?.let { try { Xml.parse(it) } catch (e: XmlParseException) { null } } }
    val root = file(rootPath) ?: throw NotAMeshException("the 3mf has no model in it")
    val scale = UNIT_MM[root.attributes["unit"] ?: "millimeter"] ?: 1f

    fun objectIn(path: String, id: String) = file(path)?.elements("resources")?.flatMap { it.elements("object") }?.firstOrNull { it.attributes["id"] == id }

    fun collect(path: String, id: String, transform: FloatArray, into: MutableList<NamedMesh>, depth: Int) {
      if (depth > 16) throw NotAMeshException("the 3mf's objects refer to each other in a loop")
      val obj = objectIn(path, id) ?: return
      obj.elements("mesh").firstOrNull()?.let { mesh ->
        val vertexElements = mesh.elements("vertices").flatMap { it.elements("vertex") }
        val vertices = FloatArray(vertexElements.size * 3)
        vertexElements.forEachIndexed { i, v ->
          val x = v.number("x"); val y = v.number("y"); val z = v.number("z")
          vertices[i * 3] = (x * transform[0] + y * transform[3] + z * transform[6] + transform[9]) * scale
          vertices[i * 3 + 1] = (x * transform[1] + y * transform[4] + z * transform[7] + transform[10]) * scale
          vertices[i * 3 + 2] = (x * transform[2] + y * transform[5] + z * transform[8] + transform[11]) * scale
        }
        val triangleElements = mesh.elements("triangles").flatMap { it.elements("triangle") }
        val triangles = IntArray(triangleElements.size * 3)
        triangleElements.forEachIndexed { i, t ->
          for ((k, key) in listOf("v1", "v2", "v3").withIndex()) {
            val n = t.attributes[key]?.toIntOrNull()
            if (n == null || n < 0 || n >= vertexElements.size) throw NotAMeshException("the 3mf has a triangle that points at a vertex that is not there")
            triangles[i * 3 + k] = n
          }
        }
        if (triangles.isNotEmpty()) into += NamedMesh(obj.attributes["name"]?.takeIf { it.isNotBlank() } ?: "", vertices, triangles)
      }
      for (component in obj.elements("components").flatMap { it.elements("component") }) {
        val childPath = component.attributes["p:path"]?.trimStart('/') ?: path
        val childId = component.attributes["objectid"] ?: continue
        collect(childPath, childId, multiply(transformOf(component.attributes["transform"]), transform), into, depth + 1)
      }
    }

    val items = root.elements("build").flatMap { it.elements("item") }
    val groups = items.mapIndexedNotNull { index, item ->
      val id = item.attributes["objectid"] ?: return@mapIndexedNotNull null
      val meshes = mutableListOf<NamedMesh>()
      collect(rootPath, id, transformOf(item.attributes["transform"]), meshes, 0)
      if (meshes.isEmpty()) return@mapIndexedNotNull null
      val own = objectIn(rootPath, id)?.attributes?.get("name")?.takeIf { it.isNotBlank() }
      val name = own ?: if (items.size == 1) fallbackName else "$fallbackName ${index + 1}"
      MeshGroup(name, meshes.mapIndexed { i, m -> NamedMesh(m.name.ifEmpty { if (meshes.size == 1) name else "$name part ${i + 1}" }, m.vertices, m.triangles) })
    }
    if (groups.isEmpty()) throw NotAMeshException("the 3mf has no geometry in it")
    return groups
  }

  private fun XmlElement.number(key: String) = attributes[key]?.toFloatOrNull() ?: throw NotAMeshException("the 3mf has a vertex that is not a number")

  private fun transformOf(text: String?): FloatArray {
    val numbers = text?.trim()?.split(Regex("\\s+"))?.mapNotNull { it.toFloatOrNull() } ?: return IDENTITY
    return if (numbers.size == 12) numbers.toFloatArray() else IDENTITY
  }

  /** The transform that applies [first] and then [second]. */
  private fun multiply(first: FloatArray, second: FloatArray): FloatArray {
    val out = FloatArray(12)
    for (row in 0 until 4) {
      for (col in 0 until 3) {
        var sum = 0f
        for (k in 0 until 3) sum += first[row * 3 + k] * second[k * 3 + col]
        out[row * 3 + col] = sum + if (row == 3) second[9 + col] else 0f
      }
    }
    return out
  }
}

/**
 * Wraps bare geometry in the slicer-project form the rest of Printdesk works with: one plate, one
 * object per group, one part per mesh, everything printed with filament 1 until slots are named.
 */
object BareMesh {
  /** Where the middle of the geometry is put: the middle of a 256 mm bed. A slice for another bed arranges again. */
  const val BED_CENTRE_MM = 128f

  /** The plate recorded for a file that says nothing about plates: the one the owner's printers carry. */
  const val DEFAULT_BED = "Textured PEI Plate"
  const val DEFAULT_COLOUR = "#8A8F98"

  fun toSlicerFile(groups: List<MeshGroup>): ThreeMfArchive {
    require(groups.isNotEmpty() && groups.all { it.meshes.isNotEmpty() }) { "there is no geometry" }
    var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
    for (group in groups) for (mesh in group.meshes) for (i in mesh.vertices.indices step 3) {
      minX = min(minX, mesh.vertices[i]); maxX = max(maxX, mesh.vertices[i]); minY = min(minY, mesh.vertices[i + 1]); maxY = max(maxY, mesh.vertices[i + 1])
    }
    val shiftX = BED_CENTRE_MM - (minX + maxX) / 2
    val shiftY = BED_CENTRE_MM - (minY + maxY) / 2

    val parts = StringBuilder()
    val objects = StringBuilder()
    val items = StringBuilder()
    val settings = StringBuilder()
    val instances = StringBuilder()
    var nextId = 1
    for (group in groups) {
      // Each object's geometry is stored around its own origin, resting on z = 0, and the build
      // item puts it in place: that is how the slicer writes objects, and what it moves to arrange.
      var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var y1 = -Float.MAX_VALUE; var z0 = Float.MAX_VALUE
      for (mesh in group.meshes) for (i in mesh.vertices.indices step 3) {
        x0 = min(x0, mesh.vertices[i]); x1 = max(x1, mesh.vertices[i]); y0 = min(y0, mesh.vertices[i + 1]); y1 = max(y1, mesh.vertices[i + 1]); z0 = min(z0, mesh.vertices[i + 2])
      }
      val cx = (x0 + x1) / 2; val cy = (y0 + y1) / 2
      val partIds = group.meshes.map { mesh ->
        val id = nextId++
        parts.append("<object id=\"$id\" type=\"model\"><mesh><vertices>")
        for (i in mesh.vertices.indices step 3) {
          parts.append("<vertex x=\"${mesh.vertices[i] - cx}\" y=\"${mesh.vertices[i + 1] - cy}\" z=\"${mesh.vertices[i + 2] - z0}\"/>")
        }
        parts.append("</vertices><triangles>")
        for (i in mesh.triangles.indices step 3) {
          parts.append("<triangle v1=\"${mesh.triangles[i]}\" v2=\"${mesh.triangles[i + 1]}\" v3=\"${mesh.triangles[i + 2]}\"/>")
        }
        parts.append("</triangles></mesh></object>")
        id
      }
      val objectId = nextId++
      objects.append("<object id=\"$objectId\" type=\"model\"><components>")
      partIds.forEach { objects.append("<component p:path=\"/$OBJECTS\" objectid=\"$it\" transform=\"1 0 0 0 1 0 0 0 1 0 0 0\"/>") }
      objects.append("</components></object>")
      items.append("<item objectid=\"$objectId\" transform=\"1 0 0 0 1 0 0 0 1 ${cx + shiftX} ${cy + shiftY} 0\" printable=\"1\"/>")

      settings.append("<object id=\"$objectId\"><metadata key=\"name\" value=\"${Xml.escape(group.name)}\"/><metadata key=\"extruder\" value=\"1\"/>")
      group.meshes.forEachIndexed { i, mesh ->
        settings.append("<part id=\"${partIds[i]}\" subtype=\"normal_part\"><metadata key=\"name\" value=\"${Xml.escape(mesh.name)}\"/>")
        settings.append("<metadata key=\"matrix\" value=\"1 0 0 0 0 1 0 0 0 0 1 0 0 0 0 1\"/></part>")
      }
      settings.append("</object>")
      instances.append("<model_instance><metadata key=\"object_id\" value=\"$objectId\"/><metadata key=\"instance_id\" value=\"0\"/><metadata key=\"identify_id\" value=\"${100 + objectId}\"/></model_instance>")
    }

    val entries = linkedMapOf(
      "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/><Default Extension="png" ContentType="image/png"/><Default Extension="gcode" ContentType="text/x.gcode"/></Types>""",
      "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Target="/3D/3dmodel.model" Id="rel-1" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/></Relationships>""",
      "3D/3dmodel.model" to """<?xml version="1.0" encoding="UTF-8"?>
<model unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02" xmlns:BambuStudio="http://schemas.bambulab.com/package/2021" xmlns:p="http://schemas.microsoft.com/3dmanufacturing/production/2015/06" requiredextensions="p"><metadata name="Application">BambuStudio-02.09.02.65</metadata><metadata name="BambuStudio:3mfVersion">1</metadata><resources>$objects</resources><build>$items</build></model>""",
      "3D/_rels/3dmodel.model.rels" to """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Target="/$OBJECTS" Id="rel-1" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/></Relationships>""",
      OBJECTS to """<?xml version="1.0" encoding="UTF-8"?>
<model unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02" xmlns:BambuStudio="http://schemas.bambulab.com/package/2021" xmlns:p="http://schemas.microsoft.com/3dmanufacturing/production/2015/06" requiredextensions="p"><metadata name="BambuStudio:3mfVersion">1</metadata><resources>$parts</resources><build/></model>""",
      ThreeMfArchive.MODEL_SETTINGS to """<?xml version="1.0" encoding="UTF-8"?>
<config>$settings<plate><metadata key="plater_id" value="1"/><metadata key="plater_name" value=""/><metadata key="locked" value="false"/><metadata key="filament_map_mode" value="Auto For Flush"/><metadata key="filament_maps" value="1"/>$instances</plate></config>""",
      ThreeMfArchive.PROJECT_SETTINGS to """{"filament_settings_id":[""],"filament_colour":["$DEFAULT_COLOUR"],"curr_bed_type":"$DEFAULT_BED"}""",
    )
    return ThreeMfArchive(LinkedHashMap(entries.mapValues { it.value.encodeToByteArray() }))
  }

  private const val OBJECTS = "3D/Objects/object_1.model"
}
