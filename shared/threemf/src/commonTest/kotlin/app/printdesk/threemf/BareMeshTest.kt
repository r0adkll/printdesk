package app.printdesk.threemf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BareMeshTest {
  private fun le(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value shr 24).toByte())

  /** A binary STL of triangles given as nine numbers each. */
  private fun binaryStl(vararg triangles: List<Float>): ByteArray {
    var out = ByteArray(80) + le(triangles.size)
    for (t in triangles) {
      out += ByteArray(12)
      for (n in t) out += le(n.toRawBits())
      out += ByteArray(2)
    }
    return out
  }

  private val twoTriangles = arrayOf(listOf(0f, 0f, 0f, 10f, 0f, 0f, 0f, 10f, 0f), listOf(10f, 0f, 0f, 10f, 10f, 0f, 0f, 10f, 0f))

  @Test
  fun aBinaryStlIsReadAndItsSharedCornersJoined() {
    val mesh = Stl.read(binaryStl(*twoTriangles), "Plate")

    assertEquals("Plate", mesh.name)
    assertEquals(4, mesh.vertices.size / 3)
    assertEquals(listOf(0, 1, 2, 1, 3, 2), mesh.triangles.toList())
  }

  @Test
  fun aTextStlGivesTheSameMesh() {
    val text = "solid x\n" + twoTriangles.joinToString("") { t ->
      "facet normal 0 0 1\n outer loop\n" + t.chunked(3).joinToString("") { (x, y, z) -> "  vertex $x $y\t$z\r\n" } + " endloop\nendfacet\n"
    } + "endsolid x\n"

    val mesh = Stl.read(text.encodeToByteArray(), "Plate")

    assertEquals(Stl.read(binaryStl(*twoTriangles), "Plate").vertices.toList(), mesh.vertices.toList())
    assertEquals(listOf(0, 1, 2, 1, 3, 2), mesh.triangles.toList())
  }

  @Test
  fun aBinaryStlWhoseHeaderStartsWithSolidIsStillReadAsBinary() {
    val bytes = binaryStl(*twoTriangles)
    "solid made by a CAD program".encodeToByteArray().copyInto(bytes)

    assertEquals(2, Stl.read(bytes, "x").triangles.size / 3)
  }

  @Test
  fun filesThatAreNotMeshesAreRefusedWithAReason() {
    assertEquals("the file is neither a 3mf nor an STL", assertFailsWith<NotAMeshException> { Stl.read("hello".encodeToByteArray(), "x") }.message)
    assertEquals("the STL file has no triangles", assertFailsWith<NotAMeshException> { Stl.read("solid x\nendsolid x".encodeToByteArray(), "x") }.message)
    assertEquals("the STL file has no triangles", assertFailsWith<NotAMeshException> { Stl.read(binaryStl(), "x") }.message)
    assertEquals("the STL file has a vertex that is not a number", assertFailsWith<NotAMeshException> { Stl.read(binaryStl(listOf(Float.NaN, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f)), "x") }.message)
  }

  private fun plain(root: String, vararg others: Pair<String, String>) =
    ThreeMfArchive(linkedMapOf("3D/3dmodel.model" to root.encodeToByteArray(), *others.map { it.first to it.second.encodeToByteArray() }.toTypedArray()))

  private val triangle = """<mesh><vertices><vertex x="0" y="0" z="0"/><vertex x="1" y="0" z="0"/><vertex x="0" y="2" z="0"/></vertices><triangles><triangle v1="0" v2="1" v3="2"/></triangles></mesh>"""

  @Test
  fun aPlainThreeMfIsReadInMillimetresWithEachItemPlacedWhereTheFilePutsIt() {
    val groups = PlainThreeMf.read(
      plain(
        """<model unit="inch"><resources><object id="1" name="Tab">$triangle</object></resources>
           <build><item objectid="1"/><item objectid="1" transform="0 1 0 -1 0 0 0 0 1 10 0 0"/></build></model>""",
      ),
      "export",
    )

    assertEquals(listOf("Tab", "Tab"), groups.map { it.name })
    assertEquals(listOf(0f, 0f, 0f, 25.4f, 0f, 0f, 0f, 50.8f, 0f), groups[0].meshes.single().vertices.toList())
    // Turned a quarter turn and moved ten inches along x.
    assertEquals(listOf(254f, 0f, 0f, 254f, 25.4f, 0f, 203.2f, 0f, 0f), groups[1].meshes.single().vertices.toList())
  }

  @Test
  fun anAssemblyBecomesOneGroupWithAPartPerMeshIncludingMeshesKeptInOtherFiles() {
    val groups = PlainThreeMf.read(
      plain(
        """<model xmlns:p="x"><resources>
             <object id="1" name="Shell">$triangle</object>
             <object id="5"><components>
               <component objectid="1" transform="1 0 0 0 1 0 0 0 1 0 0 5"/>
               <component p:path="/3D/other.model" objectid="9" transform="1 0 0 0 1 0 0 0 1 100 0 0"/>
             </components></object>
           </resources><build><item objectid="5" transform="1 0 0 0 1 0 0 0 1 1 1 1"/></build></model>""",
        "3D/other.model" to """<model><resources><object id="9">$triangle</object></resources></model>""",
      ),
      "Case",
    )

    val group = groups.single()
    assertEquals("Case", group.name)
    assertEquals(listOf("Shell", "Case part 2"), group.meshes.map { it.name })
    assertEquals(listOf(1f, 1f, 6f), group.meshes[0].vertices.take(3))
    assertEquals(listOf(101f, 1f, 1f), group.meshes[1].vertices.take(3))
  }

  @Test
  fun aThreeMfWithoutGeometryOrWithBrokenTrianglesIsRefused() {
    assertEquals("the 3mf has no model in it", assertFailsWith<NotAMeshException> { PlainThreeMf.read(ThreeMfArchive(emptyMap()), "x") }.message)
    assertEquals("the 3mf has no geometry in it", assertFailsWith<NotAMeshException> { PlainThreeMf.read(plain("<model/>"), "x") }.message)
    val broken = triangle.replace("v3=\"2\"", "v3=\"7\"")
    assertEquals(
      "the 3mf has a triangle that points at a vertex that is not there",
      assertFailsWith<NotAMeshException> { PlainThreeMf.read(plain("""<model><resources><object id="1">$broken</object></resources><build><item objectid="1"/></build></model>"""), "x") }.message,
    )
    val loop = """<model><resources><object id="1"><components><component objectid="1"/></components></object></resources><build><item objectid="1"/></build></model>"""
    assertEquals("the 3mf's objects refer to each other in a loop", assertFailsWith<NotAMeshException> { PlainThreeMf.read(plain(loop), "x") }.message)
  }

  @Test
  fun wrappedGeometryReadsBackAsOnePlateOfObjectsAndPartsOnFilamentOne() {
    val a = NamedMesh("Body & <base>", floatArrayOf(10f, 10f, 5f, 30f, 10f, 5f, 10f, 30f, 5f), intArrayOf(0, 1, 2))
    val b = NamedMesh("Logo", floatArrayOf(10f, 10f, 9f, 12f, 10f, 9f, 10f, 12f, 9f), intArrayOf(0, 1, 2))
    val c = NamedMesh("Clip", floatArrayOf(50f, 10f, 0f, 70f, 10f, 0f, 50f, 30f, 0f), intArrayOf(0, 1, 2))

    val archive = BareMesh.toSlicerFile(listOf(MeshGroup("Lid", listOf(a, b)), MeshGroup("Clip", listOf(c))))
    val project = ThreeMfReader.read(archive)

    val plate = project.plates.single()
    assertEquals(1, plate.index)
    assertEquals(listOf("Lid", "Clip"), project.objects.map { it.name })
    assertEquals(project.objects.map { it.id }, plate.objectIds)
    assertEquals(listOf("Body & <base>", "Logo"), project.objects[0].parts.map { it.name })
    assertEquals(listOf(1, 1), project.objects.map { it.slot })
    assertEquals(1, project.filaments.size)
    assertEquals("Textured PEI Plate", project.bedType)

    // Geometry keeps its arrangement, with the whole lot centred on the bed and each object resting on it.
    val meshes = ThreeMfMeshes.read(archive, project.objects.map { it.id }.toSet())
    assertEquals(3, meshes.size)
    val xs = meshes.flatMap { m -> m.vertices.filterIndexed { i, _ -> i % 3 == 0 } }
    assertEquals(128f, (xs.min() + xs.max()) / 2)
    assertEquals(60f, xs.max() - xs.min())
    val lid = meshes.filter { it.objectId == project.objects[0].id }
    assertEquals(listOf(0f, 4f), lid.map { it.vertices[2] })
    assertEquals(0f, meshes.single { it.objectId == project.objects[1].id }.vertices[2])
  }
}
