package app.printdesk.desktop

import app.printdesk.model.CornerSpot
import app.printdesk.model.FlatPoint
import app.printdesk.model.Job
import app.printdesk.model.JobObject
import app.printdesk.model.JobSeam
import app.printdesk.model.MeshPack
import app.printdesk.model.MeshPart
import app.printdesk.model.ObjectShape
import app.printdesk.model.SeamCorner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SolidTest {
  /** A box from (x0, y0, z0) to (x1, y1, z1). */
  private fun box(slot: String, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float): MeshPart {
    val v = floatArrayOf(x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1)
    val t = intArrayOf(0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7, 0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6, 3, 0, 4, 3, 4, 7)
    return MeshPart(slot, v, t)
  }

  // A red slab with a small green block standing on its top.
  private val parts = listOf(box("body", 0f, 0f, 0f, 40f, 40f, 4f), box("logo", 15f, 15f, 4f, 25f, 25f, 6f))
  private val colors = intArrayOf(0xFF0000, 0x00FF00)
  private fun Int.isRed() = (this shr 16 and 255) > (this shr 8 and 255) + 50 && (this shr 16 and 255) > (this and 255) + 50
  private fun Int.isGreen() = (this shr 8 and 255) > (this shr 16 and 255) + 50 && (this shr 8 and 255) > (this and 255) + 50

  @Test
  fun `a model survives being packed and unpacked, and what is not a model is refused`() {
    val back = MeshPack.decode(MeshPack.encode(parts))
    assertEquals(listOf("body", "logo"), back.map { it.slotId })
    assertTrue(back[1].vertices.contentEquals(parts[1].vertices) && back[1].triangles.contentEquals(parts[1].triangles))
    assertFailsWith<IllegalArgumentException> { MeshPack.decode(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)) }
    assertFailsWith<IllegalArgumentException> { MeshPack.decode(MeshPack.encode(parts).copyOf(40)) }
  }

  @Test
  fun `seen from above the block hides the slab under it, and from below only the slab shows`() {
    val solid = Solid(parts)
    assertEquals(listOf("body", "logo"), solid.slots)
    assertEquals(24, solid.triangles)

    val above = solid.render(200, 200, 0f, (Math.PI / 2).toFloat(), 1f, colors, 0)
    assertTrue(above[100 * 200 + 100].isGreen(), "the middle is the block")
    assertTrue(above[100 * 200 + 60].isRed(), "beside it is the slab")
    assertEquals(0, above[5 * 200 + 5], "the corner is empty")

    val below = solid.render(200, 200, 0f, (-Math.PI / 2).toFloat(), 1f, colors, 0)
    assertTrue(below[100 * 200 + 100].isRed(), "from below the block is hidden")
    assertTrue(below.none { it.isGreen() })
  }

  @Test
  fun `turning and zooming change the picture, and faces are shaded by how they meet the light`() {
    val solid = Solid(parts)
    val one = solid.render(160, 120, 0.6f, 0.5f, 1f, colors, 0)
    assertNotEquals(one.toList(), solid.render(160, 120, 1.4f, 0.5f, 1f, colors, 0).toList())
    assertTrue(solid.render(160, 120, 0.6f, 0.5f, 2f, colors, 0).count { it != 0 } > one.count { it != 0 })
    // A black part is not a hole: its faces still differ.
    assertTrue(solid.render(160, 120, 0.6f, 0.5f, 1f, intArrayOf(0, 0), 0).filter { it != 0 }.distinct().size >= 2)
    // The top and a side of the slab are both red, but not the same red.
    assertTrue(one.filter { it.isRed() }.distinct().size >= 2)
  }

  @Test
  fun `a detailed model is drawn fast enough to turn by hand`() {
    // A grid of small boxes: 60,000 triangles.
    val many = (0 until 5000).map { i -> box("body", (i % 70) * 2f, (i / 70) * 2f, 0f, (i % 70) * 2f + 1.5f, (i / 70) * 2f + 1.5f, 3f) }
    val solid = Solid(many)
    repeat(3) { solid.render(900, 700, 0.6f, 0.5f, 1f, colors, 0) }
    val started = System.nanoTime()
    repeat(5) { solid.render(900, 700, 0.6f + it * 0.1f, 0.5f, 1f, colors, 0) }
    val each = (System.nanoTime() - started) / 5_000_000
    println("SOLID ${solid.triangles} triangles at 900x700: $each ms a frame")
    assertTrue(each < 400, "took $each ms a frame")
  }

  @Test
  fun `a mark is drawn with the model, and does not count as part of it or move it`() {
    val plain = Solid(parts)
    val marked = Solid(parts, listOf(box(SEAM_MARK, 60f, 60f, -30f, 61f, 61f, 30f)))

    assertEquals(listOf("body", "logo", SEAM_MARK), marked.slots)
    assertEquals(plain.triangles to plain.radius, marked.triangles to marked.radius)
    val red = { solid: Solid -> solid.render(200, 200, 0.4f, 0.5f, 0.5f, intArrayOf(0xFF0000, 0xFF0000, 0x00FF00), 0).withIndex().filter { it.value.isRed() }.map { it.index }.toSet() }
    assertEquals(emptySet(), red(marked) - red(plain))
    assertTrue(marked.render(200, 200, 0.4f, 0.5f, 0.5f, intArrayOf(0xFF0000, 0xFF0000, 0x00FF00), 0).any { it.isGreen() })
  }

  @Test
  fun `a seam's post stands at the chosen corner of the object, as the plate turns it`() {
    val spots = SeamCorner.entries.map { CornerSpot(it, FlatPoint(it.x * 30.0, it.y * 20.0)) }
    // A quarter turn, then moved to (100, 50): the object's (30, -20) is at (120, 80).
    val shape = ObjectShape(emptyList(), spots, listOf(-30.0, -20.0, 0.0), listOf(30.0, 20.0, 8.0), listOf(0.0, 1.0, 0.0, -1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 100.0, 50.0, 0.0), true)
    val job = Job("j", 1, "Case", emptyMap(), emptyList(), listOf(JobObject("1", "Clip", 1, shape), JobObject("2", "Clip", 2, shape), JobObject("3", "Flat", 1, shape.copy(upright = false)), JobObject("4", "Bare", 1)))
    val seams = listOf(JobSeam("Case", "Clip", 2, SeamCorner.HIGH_X_LOW_Y), JobSeam("Case", "Flat", 1, SeamCorner.LOW_X_LOW_Y), JobSeam("Case", "Bare", 1, SeamCorner.LOW_X_LOW_Y), JobSeam("Other", "Clip", 1, SeamCorner.LOW_X_LOW_Y))

    val post = seamMarks(job, seams).single()
    val points = post.vertices.toList().chunked(3)
    assertTrue(points.all { (x, y, _) -> x in 119.9f..121.7f && y in 79.9f..81.7f }, "$points")
    assertTrue(points.minOf { it[2] } < 0 && points.maxOf { it[2] } > 8)
  }
}
