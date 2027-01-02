package app.printdesk.server

import app.printdesk.model.Job
import app.printdesk.model.MeshPack
import app.printdesk.model.MeshPart
import app.printdesk.model.Project
import app.printdesk.model.ResolveRequest
import app.printdesk.threemf.PartMesh
import app.printdesk.threemf.ThreeMfMeshes
import app.printdesk.threemf.ZipIo
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Which way a plate is looked at: from above, or from underneath, where face-down parts show their front. */
enum class Face { TOP, BOTTOM }

/**
 * A plate drawn once, without colour: for every pixel, which slot is in front and how brightly
 * lit. Colouring it for a colorway is then a quick pass over the pixels.
 */
class PlateDrawing(val size: Int, val slot: ByteArray, val shade: ByteArray, val slotIds: List<String>) {
  /** How many slots can actually be seen: more than a speck each. */
  val visibleSlots: Int by lazy {
    val counts = IntArray(slotIds.size + 1)
    for (s in slot) counts[s.toInt()]++
    (1..slotIds.size).count { counts[it] > size * size / 2000 }
  }
}

/**
 * Draws jobs from their geometry, coloured by slot (D35, D56): a flat, straight-on view lit from
 * one side, not a 3D scene. Drawings are kept in memory per template, plate and face.
 */
class Previews(private val files: FileStore, private val options: Options) {
  private val cache = object : LinkedHashMap<String, PlateDrawing>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PlateDrawing>?) = size > 64
  }

  /** A PNG of [jobId] in the colours the request resolves to. Null when there is no such job or it has no geometry. */
  fun render(project: Project, jobId: String, face: Face?, request: ResolveRequest): ByteArray? {
    val version = project.versions.last()
    val job = version.jobs.firstOrNull { it.id == jobId } ?: return null
    val drawing = (face?.let { drawing(version.templateFile, job, it) } ?: bestFace(version.templateFile, job)) ?: return null
    val colors = options.resolve(project, request).slots.associate { it.slotId to it.color?.hex }
    return png(drawing, drawing.slotIds.map { parse(colors[it] ?: UNSET) })
  }

  /**
   * The geometry of [jobId], a part at a time with the slot it fills, packed for a client to draw (D84).
   * Null when there is none. It may be a plate of any version, as a job can be for an earlier one (D107).
   * [only] keeps to the objects with these ids.
   */
  fun mesh(project: Project, jobId: String, only: Set<String>? = null): ByteArray? {
    val version = project.versions.firstOrNull { version -> version.jobs.any { it.id == jobId } } ?: return null
    val job = version.jobs.firstOrNull { it.id == jobId } ?: return null
    val archive = ZipIo.read(files.get(version.templateFile) ?: return null)
    val wanted = job.parts.filter { only == null || it.objectId in only }
    val slotOfPart = wanted.associate { (it.objectId to it.partId) to it.slotId }
    val parts = ThreeMfMeshes.read(archive, wanted.map { it.objectId }.toSet()).mapNotNull { mesh -> slotOfPart[mesh.objectId to mesh.partId]?.let { MeshPart(it, mesh.vertices, mesh.triangles) } }
    return if (parts.isEmpty()) null else MeshPack.encode(parts)
  }

  /** The job and face that show the most slots: the picture that best stands for the project. */
  fun renderProject(project: Project, request: ResolveRequest): ByteArray? {
    val version = project.versions.last()
    val best = version.jobs.mapNotNull { job -> bestFace(version.templateFile, job)?.let { job to it } }
      .maxByOrNull { it.second.visibleSlots } ?: return null
    val colors = options.resolve(project, request.copy(printers = emptyMap())).slots.associate { it.slotId to it.color?.hex }
    // A slot the chosen jobs do not print is still drawn, in its default colour, so the picture is whole.
    val defaults by lazy { options.resolve(project, ResolveRequest()).slots.associate { it.slotId to it.color?.hex } }
    return png(best.second, best.second.slotIds.map { parse(colors[it] ?: defaults[it] ?: UNSET) })
  }

  private fun bestFace(template: String, job: Job): PlateDrawing? {
    val top = drawing(template, job, Face.TOP) ?: return null
    val bottom = drawing(template, job, Face.BOTTOM) ?: return top
    return if (bottom.visibleSlots > top.visibleSlots) bottom else top
  }

  @Synchronized
  private fun drawing(template: String, job: Job, face: Face): PlateDrawing? {
    val key = "$template/${job.plateIndex}/$face"
    cache[key]?.let { return it }
    val archive = ZipIo.read(files.get(template) ?: return null)
    val slotOfPart = job.parts.associate { (it.objectId to it.partId) to it.slotId }
    val meshes = ThreeMfMeshes.read(archive, job.parts.map { it.objectId }.toSet()).filter { (it.objectId to it.partId) in slotOfPart }
    if (meshes.isEmpty()) return null
    val slotIds = job.parts.map { it.slotId }.distinct()
    return rasterize(meshes, face) { mesh -> slotIds.indexOf(slotOfPart.getValue(mesh.objectId to mesh.partId)) + 1 }
      .let { (slot, shade) -> PlateDrawing(SIZE, slot, shade, slotIds) }
      .also { cache[key] = it }
  }

  private fun rasterize(meshes: List<PartMesh>, face: Face, slotOf: (PartMesh) -> Int): Pair<ByteArray, ByteArray> {
    var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
    val areas = HashMap<PartMesh, Float>()
    for (mesh in meshes) {
      var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
      for (i in mesh.vertices.indices step 3) {
        x0 = min(x0, mesh.vertices[i]); x1 = max(x1, mesh.vertices[i]); y0 = min(y0, mesh.vertices[i + 1]); y1 = max(y1, mesh.vertices[i + 1])
      }
      areas[mesh] = (x1 - x0) * (y1 - y0)
      minX = min(minX, x0); maxX = max(maxX, x1); minY = min(minY, y0); maxY = max(maxY, y1)
    }
    val span = max(maxX - minX, maxY - minY).coerceAtLeast(1f)
    val scale = SIZE * (1 - 2 * MARGIN) / span
    val offsetX = (SIZE - (maxX - minX) * scale) / 2
    val offsetY = (SIZE - (maxY - minY) * scale) / 2
    // Seen from underneath, left and right swap; flipping x keeps the picture the way the part looks in the hand.
    val towards = if (face == Face.TOP) 1f else -1f
    fun px(x: Float) = if (face == Face.TOP) (x - minX) * scale + offsetX else (maxX - x) * scale + offsetX
    fun py(y: Float) = (maxY - y) * scale + offsetY

    val depth = FloatArray(SIZE * SIZE) { -Float.MAX_VALUE }
    val slot = ByteArray(SIZE * SIZE)
    val shade = ByteArray(SIZE * SIZE)

    // Largest parts first: where a small part sits flush in a big one (a logo inlaid in a lid), the
    // small one is drawn later and wins the tie.
    for (mesh in meshes.sortedByDescending { areas.getValue(it) }) {
      val slotIndex = slotOf(mesh).toByte()
      val v = mesh.vertices
      for (t in mesh.triangles.indices step 3) {
        val a = mesh.triangles[t] * 3; val b = mesh.triangles[t + 1] * 3; val c = mesh.triangles[t + 2] * 3
        val ax = px(v[a]); val ay = py(v[a + 1]); val az = v[a + 2] * towards
        val bx = px(v[b]); val by = py(v[b + 1]); val bz = v[b + 2] * towards
        val cx = px(v[c]); val cy = py(v[c + 1]); val cz = v[c + 2] * towards
        val area = (bx - ax) * (cy - ay) - (cx - ax) * (by - ay)
        if (abs(area) < 1e-6f) continue

        // Brightness from how the face leans toward a light up and to the left; faces are lit from either side.
        val ux = v[b] - v[a]; val uy = v[b + 1] - v[a + 1]; val uz = v[b + 2] - v[a + 2]
        val wx = v[c] - v[a]; val wy = v[c + 1] - v[a + 1]; val wz = v[c + 2] - v[a + 2]
        var nx = uy * wz - uz * wy; var ny = uz * wx - ux * wz; var nz = (ux * wy - uy * wx) * towards
        val length = sqrt(nx * nx + ny * ny + nz * nz)
        if (length == 0f) continue
        if (nz < 0) { nx = -nx; ny = -ny; nz = -nz }
        if (face == Face.BOTTOM) nx = -nx
        val lit = ((nx * LIGHT_X + ny * LIGHT_Y + nz * LIGHT_Z) / length).coerceIn(0f, 1f)
        val brightness = (255 * (0.55f + 0.45f * lit)).toInt().toByte()

        val x0 = max(0, floor(min(ax, min(bx, cx))).toInt()); val x1 = min(SIZE - 1, ceil(max(ax, max(bx, cx))).toInt())
        val y0 = max(0, floor(min(ay, min(by, cy))).toInt()); val y1 = min(SIZE - 1, ceil(max(ay, max(by, cy))).toInt())
        for (y in y0..y1) {
          for (x in x0..x1) {
            val sx = x + 0.5f; val sy = y + 0.5f
            val w0 = ((bx - sx) * (cy - sy) - (cx - sx) * (by - sy)) / area
            val w1 = ((cx - sx) * (ay - sy) - (ax - sx) * (cy - sy)) / area
            val w2 = 1 - w0 - w1
            // A pixel exactly on an edge two triangles share must not fall between them through rounding.
            if (w0 < -EDGE || w1 < -EDGE || w2 < -EDGE) continue
            val z = w0 * az + w1 * bz + w2 * cz
            val at = y * SIZE + x
            if (z >= depth[at] - FLUSH_MM) {
              if (z > depth[at]) depth[at] = z
              slot[at] = slotIndex
              shade[at] = brightness
            }
          }
        }
      }
    }
    return slot to shade
  }

  private fun png(drawing: PlateDrawing, colors: List<Int>): ByteArray {
    val image = BufferedImage(drawing.size, drawing.size, BufferedImage.TYPE_INT_ARGB)
    val pixels = IntArray(drawing.size * drawing.size)
    for (i in pixels.indices) {
      val index = drawing.slot[i].toInt()
      if (index == 0) continue
      val color = colors[index - 1]
      val k = drawing.shade[i].toInt() and 0xFF
      val r = ((color shr 16 and 0xFF) * k) / 255; val g = ((color shr 8 and 0xFF) * k) / 255; val b = ((color and 0xFF) * k) / 255
      pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
    image.setRGB(0, 0, drawing.size, drawing.size, pixels, 0, drawing.size)
    return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
  }

  private fun parse(hex: String): Int = hex.removePrefix("#").toIntOrNull(16) ?: 0x8A8F98

  private companion object {
    const val SIZE = 640
    const val MARGIN = 0.06f
    /** Surfaces closer together than this count as flush, and the later, smaller part shows. */
    const val FLUSH_MM = 0.05f
    /** Shown for a slot that has no colour yet. */
    const val UNSET = "#8A8F98"
    const val EDGE = 1e-4f
    const val LIGHT_X = -0.30f
    const val LIGHT_Y = 0.40f
    const val LIGHT_Z = 0.866f
  }
}
