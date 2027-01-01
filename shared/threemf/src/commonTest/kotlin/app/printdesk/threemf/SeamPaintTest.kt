package app.printdesk.threemf

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SeamPaintTest {
  private class Mesh(val points: MutableList<Triple<Double, Double, Double>> = mutableListOf(), val faces: MutableList<Triple<Int, Int, Int>> = mutableListOf())

  /** A prism over [ring], given anticlockwise. */
  private fun Mesh.prism(ring: List<Pair<Double, Double>>, height: Double) = apply {
    val base = points.size
    val n = ring.size
    for (z in listOf(0.0, height)) for ((x, y) in ring) points += Triple(x, y, z)
    for (i in 0 until n) {
      val j = (i + 1) % n
      faces += Triple(base + i, base + j, base + n + j)
      faces += Triple(base + i, base + n + j, base + n + i)
    }
    for (i in 1 until n - 1) { faces += Triple(base, base + i + 1, base + i); faces += Triple(base + n, base + n + i, base + n + i + 1) }
  }

  /** A rounded rectangle centred on the origin with [facets] flat faces to a corner. */
  private fun rounded(width: Double, depth: Double, radius: Double, facets: Int) = buildList {
    for ((quarter, sign) in listOf(1 to 1, -1 to 1, -1 to -1, 1 to -1).withIndex()) for (k in 0..facets) {
      val angle = (quarter + k.toDouble() / facets) * PI / 2
      add(sign.first * (width / 2 - radius) + radius * cos(angle) to sign.second * (depth / 2 - radius) + radius * sin(angle))
    }
  }

  /** A case body: 100 by 60 by 20, and on its +y side a block that sticks out, as a hinge does. */
  private fun body(block: Boolean = true, facets: Int = 10) = Mesh().prism(rounded(100.0, 60.0, 10.0, facets), 20.0).apply {
    if (block) prism(listOf(-25.0 to 28.0, 25.0 to 28.0, 25.0 to 40.0, -25.0 to 40.0), 10.0)
  }
  private val inlay = Mesh().prism(rounded(12.0, 8.0, 2.0, 10), 1.0)

  private fun Mesh.text(id: Int, paint: Map<Int, String> = emptyMap()) = buildString {
    append("  <object id=\"$id\" type=\"model\">\n   <mesh>\n    <vertices>\n")
    for ((x, y, z) in points) append("     <vertex x=\"$x\" y=\"$y\" z=\"$z\"/>\n")
    append("    </vertices>\n    <triangles>\n")
    faces.forEachIndexed { i, (a, b, c) -> append("     <triangle v1=\"$a\" v2=\"$b\" v3=\"$c\"${paint[i]?.let { " paint_seam=\"$it\"" } ?: ""}/>\n") }
    append("    </triangles>\n   </mesh>\n  </object>\n")
  }

  private val same = "1 0 0 0 1 0 0 0 1 0 0 0"
  private class Obj(val id: Int, val parts: List<Triple<String, Int, String>>, val placement: String)

  private fun archive(files: Map<String, String>, objects: List<Obj>, modifiers: Set<Int> = emptySet()) = ThreeMfArchive(
    LinkedHashMap<String, ByteArray>().apply {
      put(
        "3D/3dmodel.model",
        ("<model xmlns:p=\"x\"><resources>" + objects.joinToString("") { obj ->
          "<object id=\"${obj.id}\"><components>" + obj.parts.joinToString("") { (path, id, t) -> "<component p:path=\"/$path\" objectid=\"$id\" transform=\"$t\"/>" } + "</components></object>"
        } + "</resources><build>" + objects.joinToString("") { "<item objectid=\"${it.id}\" transform=\"${it.placement}\"/>" } + "</build></model>").encodeToByteArray(),
      )
      for ((path, text) in files) put(path, "<?xml version=\"1.0\"?>\n<!-- a > in a comment, and <triangle/> -->\n<model>\n <resources>\n$text </resources>\n</model>\n".encodeToByteArray())
      put(ThreeMfArchive.MODEL_SETTINGS, ("<config>" + objects.joinToString("") { obj ->
        "<object id=\"${obj.id}\">" + obj.parts.joinToString("") { "<part id=\"${it.second}\" subtype=\"${if (it.second in modifiers) "modifier_part" else "normal_part"}\"/>" } + "</object>"
      } + "</config>").encodeToByteArray())
    },
  )

  /** Object 10 is a body with an inlay; object 20 another body, in a file of its own. */
  private fun twoObjects(paint: Map<Int, String> = emptyMap(), inlayPaint: Map<Int, String> = emptyMap(), otherPaint: Map<Int, String> = emptyMap(), placement: String = same) = archive(
    mapOf("3D/Objects/a.model" to body().text(1, paint) + inlay.text(2, inlayPaint), "3D/Objects/b.model" to body().text(3, otherPaint)),
    listOf(Obj(10, listOf(Triple("3D/Objects/a.model", 1, same), Triple("3D/Objects/a.model", 2, "1 0 0 0 1 0 0 0 1 20 5 20")), placement), Obj(20, listOf(Triple("3D/Objects/b.model", 3, same)), same)),
  )

  private val tag = Regex("""<triangle v1="(\d+)" v2="(\d+)" v3="(\d+)"( paint_seam="([^"]*)")?/>""")
  /** The paint of each painted triangle of mesh [id], by the triangle's number. */
  private fun ThreeMfArchive.paint(path: String, id: Int): Map<Int, String> {
    val mesh = text(path)!!.substringAfter("<object id=\"$id\"").substringBefore("</object>")
    return tag.findAll(mesh).map { it.groupValues[5] }.withIndex().filter { it.value.isNotEmpty() }.associate { it.index to it.value }
  }
  private fun ThreeMfArchive.unpainted(path: String) = text(path)!!.replace(Regex(""" paint_seam="[^"]*""""), "")

  @Test
  fun `each corner paints the faces that look out along its diagonal and no others`() {
    val mesh = body()
    val source = twoObjects()
    for (corner in ObjectCorner.entries) {
      val result = SeamPaint.paint(source, mapOf("10" to corner))
      val painted = result.archive.paint("3D/Objects/a.model", 1)

      // Ten facets to a corner, 9 degrees apart: four of them are within 17 degrees of the diagonal, two triangles each.
      assertEquals(SeamPaint.Outcome.Painted(8), result.outcomes.getValue("10"), "$corner")
      assertEquals(setOf("4"), painted.values.toSet())
      assertEquals(8, painted.size)
      for (i in painted.keys) for (p in mesh.faces[i].toList().map { mesh.points[it] }) {
        assertTrue(p.first * corner.x > 40 && p.second * corner.y > 20, "$corner painted a face at $p")
      }
      assertEquals(emptyMap(), result.archive.paint("3D/Objects/a.model", 2))
    }
  }

  @Test
  fun `only the paint changes, and the other files not at all`() {
    val source = twoObjects(paint = mapOf(0 to "4", 5 to "8"), otherPaint = mapOf(3 to "4"))

    val painted = SeamPaint.paint(source, mapOf("10" to ObjectCorner.HIGH_X_LOW_Y)).archive

    assertEquals(source.unpainted("3D/Objects/a.model"), painted.unpainted("3D/Objects/a.model"))
    for ((path, content) in source.entries) if (path != "3D/Objects/a.model") assertContentEquals(content, painted[path], path)
    assertEquals(source.entries.keys.toList(), painted.entries.keys.toList())
  }

  @Test
  fun `the object's own paint goes, whole or subdivided, and another object's stays`() {
    val cut = "04002002002006040020020060400200604006044AAAAA"
    // 0 is on a flat side; the inlay has some too.
    val source = twoObjects(paint = mapOf(0 to cut, 20 to "8"), inlayPaint = mapOf(1 to cut), otherPaint = mapOf(3 to cut, 9 to "4"))

    val painted = SeamPaint.paint(source, mapOf("10" to ObjectCorner.LOW_X_LOW_Y)).archive

    assertEquals(setOf("4"), painted.paint("3D/Objects/a.model", 1).values.toSet())
    assertEquals(8, painted.paint("3D/Objects/a.model", 1).size)
    assertEquals(emptyMap(), painted.paint("3D/Objects/a.model", 2))
    assertEquals(mapOf(3 to cut, 9 to "4"), painted.paint("3D/Objects/b.model", 3))
  }

  @Test
  fun `paint already on the corner is written over`() {
    val first = SeamPaint.paint(twoObjects(), mapOf("10" to ObjectCorner.LOW_X_LOW_Y)).archive
    val at = first.paint("3D/Objects/a.model", 1).keys
    val source = twoObjects(paint = at.associateWith { "84C" })

    val again = SeamPaint.paint(source, mapOf("10" to ObjectCorner.LOW_X_LOW_Y)).archive

    assertContentEquals(first["3D/Objects/a.model"], again["3D/Objects/a.model"])
    assertContentEquals(first["3D/Objects/a.model"], SeamPaint.paint(again, mapOf("10" to ObjectCorner.LOW_X_LOW_Y)).archive["3D/Objects/a.model"])
  }

  @Test
  fun `the corner is the object's own, however the plate turns it, and a part's own transform counts`() {
    val flipped = twoObjects(placement = "0 1 0 1 0 0 0 0 -1 72 106 20")
    assertContentEquals(
      SeamPaint.paint(twoObjects(), mapOf("10" to ObjectCorner.HIGH_X_HIGH_Y)).archive["3D/Objects/a.model"],
      SeamPaint.paint(flipped, mapOf("10" to ObjectCorner.HIGH_X_HIGH_Y)).archive["3D/Objects/a.model"],
    )

    // Turned half round within its object, and then mirrored: the far corner of the mesh, and the near one in x.
    fun alone(transform: String) = archive(mapOf("m" to body(block = false).text(1)), listOf(Obj(10, listOf(Triple("m", 1, transform)), same)))
    val straight = SeamPaint.paint(alone(same), mapOf("10" to ObjectCorner.LOW_X_LOW_Y)).archive.paint("m", 1)
    assertEquals(straight, SeamPaint.paint(alone("-1 0 0 0 -1 0 0 0 1 0 0 0"), mapOf("10" to ObjectCorner.HIGH_X_HIGH_Y)).archive.paint("m", 1))
    assertEquals(straight, SeamPaint.paint(alone("-1 0 0 0 1 0 0 0 1 0 0 0"), mapOf("10" to ObjectCorner.HIGH_X_LOW_Y)).archive.paint("m", 1))
  }

  @Test
  fun `a corner with nothing facing out of it is reported, and the file left alone`() {
    val sharp = Mesh().prism(listOf(-50.0 to -30.0, 50.0 to -30.0, 50.0 to 30.0, -50.0 to 30.0), 20.0)
    val source = archive(mapOf("m" to sharp.text(1, mapOf(2 to "4"))), listOf(Obj(10, listOf(Triple("m", 1, same)), same)))

    val result = SeamPaint.paint(source, mapOf("10" to ObjectCorner.LOW_X_LOW_Y))

    assertEquals(SeamPaint.Outcome.NothingThere, result.outcomes.getValue("10"))
    assertContentEquals(source["m"], result.archive["m"])
  }

  @Test
  fun `a small object is painted only near its corner`() {
    // 20 by 12 with ends nearly round: 12 mm from a tip would reach the other end.
    val small = Mesh().prism(rounded(20.0, 12.0, 5.0, 10), 4.0)
    val source = archive(mapOf("m" to small.text(1)), listOf(Obj(10, listOf(Triple("m", 1, same)), same)))

    assertEquals(SeamPaint.Outcome.Painted(8), SeamPaint.paint(source, mapOf("10" to ObjectCorner.HIGH_X_HIGH_Y)).outcomes.getValue("10"))
    val none = SeamPaint.paint(source, mapOf("10" to ObjectCorner.HIGH_X_HIGH_Y), reach = SeamPaint.Reach(shareOfSide = 0.001))
    assertEquals(SeamPaint.Outcome.NothingThere, none.outcomes.getValue("10"))
  }

  @Test
  fun `the main part is the largest that prints, unless another is named`() {
    val big = Mesh().prism(rounded(200.0, 200.0, 10.0, 10), 50.0)
    val parts = listOf(Triple("m", 1, same), Triple("m", 2, same), Triple("m", 3, same))
    val source = archive(mapOf("m" to inlay.text(1) + body().text(2) + big.text(3)), listOf(Obj(10, parts, same)), modifiers = setOf(3))

    val usual = SeamPaint.paint(source, mapOf("10" to ObjectCorner.LOW_X_LOW_Y)).archive
    assertEquals(listOf(0, 8, 0), (1..3).map { usual.paint("m", it).size })
    val named = SeamPaint.paint(source, mapOf("10" to ObjectCorner.LOW_X_LOW_Y), shells = mapOf("10" to "1")).archive
    assertEquals(listOf(8, 0, 0), (1..3).map { named.paint("m", it).size })
  }

  @Test
  fun `objects that share a mesh are painted only when they agree`() {
    fun shared(second: String = same) = archive(
      mapOf("m" to body().text(1) + body().text(2)),
      listOf(Obj(10, listOf(Triple("m", 1, same)), same), Obj(20, listOf(Triple("m", 1, second)), same), Obj(30, listOf(Triple("m", 2, same)), same)),
    )
    val low = ObjectCorner.LOW_X_LOW_Y
    val source = shared()

    val alone = SeamPaint.paint(source, mapOf("10" to low))
    assertTrue("shares its mesh" in assertIs<SeamPaint.Outcome.Refused>(alone.outcomes.getValue("10")).why)
    assertContentEquals(source["m"], alone.archive["m"])
    val differ = SeamPaint.paint(source, mapOf("10" to low, "20" to ObjectCorner.HIGH_X_LOW_Y)).outcomes
    assertTrue(differ.values.all { it is SeamPaint.Outcome.Refused })
    // The same corner of the same mesh, but turned within one of the objects, is another corner of it.
    assertTrue(SeamPaint.paint(shared("-1 0 0 0 -1 0 0 0 1 0 0 0"), mapOf("10" to low, "20" to low)).outcomes.values.all { it is SeamPaint.Outcome.Refused })

    val agree = SeamPaint.paint(source, mapOf("10" to low, "20" to low))
    assertTrue(agree.outcomes.values.all { it == SeamPaint.Outcome.Painted(8) })
    assertEquals(8, agree.archive.paint("m", 1).size)
    // One on a plate that is not being sliced does not matter, nor does another mesh in the same file.
    assertEquals(SeamPaint.Outcome.Painted(8), SeamPaint.paint(source, mapOf("10" to low), printed = setOf("10", "30")).outcomes.getValue("10"))
    val third = SeamPaint.paint(source, mapOf("30" to low))
    assertEquals(listOf(0, 8), listOf(third.archive.paint("m", 1).size, third.archive.paint("m", 2).size))
  }

  @Test
  fun `what cannot be painted says why`() {
    fun why(archive: ThreeMfArchive, id: String) = assertIs<SeamPaint.Outcome.Refused>(SeamPaint.paint(archive, mapOf(id to ObjectCorner.LOW_X_LOW_Y)).outcomes.getValue(id)).why

    assertEquals("the file has no such object", why(twoObjects(), "99"))
    assertEquals("it lies on its side on the plate, so its corners do not print upright", why(twoObjects(placement = "1 0 0 0 0 1 0 -1 0 0 0 0"), "10"))
    assertEquals("it has no geometry in the file", why(archive(emptyMap(), listOf(Obj(10, listOf(Triple("gone", 1, same)), same))), "10"))
    assertEquals("the file's geometry could not be read", why(archive(mapOf("m" to "<object id=\"1\"><mesh><vertices/><triangles><triangle v1=\"0\" v2=\"1\" v3=\"2\"/></triangles></mesh></object>"), listOf(Obj(10, listOf(Triple("m", 1, same)), same))), "10"))
  }

  @Test
  fun `a footprint shows the outline with what sticks out, and where each corner is`() {
    val print = assertNotNull(Footprints.read(twoObjects(placement = "0 1 0 1 0 0 0 0 -1 72 106 20"), setOf("10"))["10"])

    assertEquals("1", print.partId)
    assertContentEquals(floatArrayOf(-50f, -30f, 0f), print.low)
    assertContentEquals(floatArrayOf(50f, 40f, 20f), print.high)
    assertTrue(print.upright)
    assertEquals(72f, print.placement[9])
    val points = print.outline.toList().chunked(2)
    assertTrue(points.size in 12..40, "${points.size} points")
    // The block's two outer corners are in it; the box's are not, as the body's corners are round.
    for (x in listOf(-25f, 25f)) assertTrue(points.any { (px, py) -> abs(px - x) < 1.5 && abs(py - 40) < 1.5 }, "$points")
    assertTrue(points.none { (px, py) -> px > 48 && py > 28 })
    val (x, y) = print.tips.getValue(ObjectCorner.HIGH_X_LOW_Y)
    assertEquals(40 + 10 * cos(PI / 4), x.toDouble(), 0.01)
    assertEquals(-20 - 10 * sin(PI / 4), y.toDouble(), 0.01)
  }
}
