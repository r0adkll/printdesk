package app.printdesk.desktop

import app.printdesk.model.Color
import app.printdesk.model.Material
import app.printdesk.model.Preset
import app.printdesk.model.PresetKind
import app.printdesk.model.Printer
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveMaterial
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MaterialsTest {
  private fun row(line: String, name: String, code: String, vararg shades: String) =
    """{"fila_color_code":"$code","fila_id":"X","fila_type":"$line","fila_color_name":{"de":"anders","en":"$name"},"fila_color":[${shades.joinToString(",") { "\"$it\"" }}]}"""

  private val text = """{"data":[
    ${row("PETG HF", "Black", "33102", "#000000FF")},
    ${row("PLA Matte", "Charcoal", "11101", "#000000FF")},
    ${row("PLA Basic", "Orange", "10300", "#ff6a13FF")},
    ${row("PLA Basic", "Black", "10101", "#000000FF")},
    ${row("PLA Basic", "Jade White", "10100", "#FFFFFFFF")},
    ${row("PLA Basic", "Arctic Whisper", "10900", "#9CDBD9FF", "#FFFFFFFF")},
    ${row("PLA Marble", "Only Two Tone", "13000", "#111111FF", "#222222FF")}
  ],"total":7}"""

  private val catalog = parseBambuCatalog(text)
  private val basic = catalog.first()

  @Test
  fun `the catalog groups colors by line, the common lines first, in Bambu's own color order`() {
    assertEquals(listOf("PLA Basic", "PLA Matte", "PETG HF"), catalog.map { it.name })
    assertEquals(listOf(CatalogColor("Jade White", "#FFFFFF"), CatalogColor("Black", "#000000"), CatalogColor("Orange", "#FF6A13")), basic.colors)
    assertEquals("Bambu PLA Basic", basic.material)
    assertEquals("PLA", basic.type)
    assertEquals("PETG", catalog.last().type)
  }

  @Test
  fun `two-tone spools are counted and left out, and a line with nothing else is not offered`() {
    assertEquals(1, basic.twoTone)
    assertTrue(catalog.none { it.name == "PLA Marble" })
  }

  @Test
  fun `without the slicer's color list the catalog says so`() {
    val failure = assertFailsWith<SlicerNotFound> { bambuCatalog(File("/nowhere/BambuStudio.app")) }
    assertEquals("Bambu Studio's list of filament colors was not found in /nowhere/BambuStudio.app.", failure.message)
  }

  /** Stands in for the server, with its rule that color names are unique. */
  private class FakeServer : MaterialServer {
    val colors = mutableListOf<Color>()
    val materials = mutableListOf<Material>()
    var printers = listOf(Printer("p2s", "P2S", "P2S", "m-p2s"), Printer("p1s", "Garage", "P1S", "m-p1s"))
    var presets = listOf(
      Preset("m-p2s", PresetKind.MACHINE, "Bambu Lab P2S 0.4 nozzle", "bambu", 1, "b", 0),
      Preset("m-p1s", PresetKind.MACHINE, "Bambu Lab P1S 0.4 nozzle", "bambu", 1, "b", 0),
      Preset("f-basic-p2s", PresetKind.FILAMENT, "Bambu PLA Basic @BBL P2S", "bambu", 1, "b", 0, compatiblePrinters = listOf("Bambu Lab P2S 0.4 nozzle", "Bambu Lab P2S 0.6 nozzle")),
      Preset("f-silk-p1s", PresetKind.FILAMENT, "Bambu PLA Basic Silk @BBL P1S", "bambu", 1, "b", 0, compatiblePrinters = listOf("Bambu Lab P1S 0.4 nozzle")),
    )
    override fun colors() = colors.toList()
    override fun saveColor(id: String?, color: SaveColor): Color {
      if (colors.any { it.id != id && it.name.equals(color.name, ignoreCase = true) }) throw ServerRefusal(422, "there is already a color named '${color.name}'")
      val saved = Color(id ?: "c${colors.size + 1}", color.name, color.hex, color.materialId)
      colors.removeAll { it.id == saved.id }
      colors += saved
      return saved
    }
    override fun deleteColor(id: String) { colors.removeAll { it.id == id } }
    override fun materials() = materials.toList()
    override fun saveMaterial(id: String?, material: SaveMaterial): Material {
      val saved = Material(id ?: "mat${materials.size + 1}", material.name, material.type, material.presets)
      materials.removeAll { it.id == saved.id }
      materials += saved
      return saved
    }
    override fun deleteMaterial(id: String) { materials.removeAll { it.id == id } }
    override fun printers() = printers
    override fun presets() = presets
  }

  private fun plan(server: FakeServer, line: CatalogLine = basic) = planCatalog(line, server.materials(), server.colors(), server.printers(), server.presets())

  @Test
  fun `adding a line makes its material, with the line's own profile for each printer that has one, and its colors`() {
    val server = FakeServer()
    val plan = plan(server)

    assertNull(plan.material)
    assertEquals(mapOf("p2s" to "f-basic-p2s"), plan.profiles) // the Silk preset is another line's
    assertEquals(listOf("Garage"), plan.withoutProfile.map { it.name })

    val result = addFromCatalog(server, plan, setOf("Jade White", "Orange"))

    assertEquals(listOf(Material("mat1", "Bambu PLA Basic", "PLA", mapOf("p2s" to "f-basic-p2s"))), server.materials)
    assertEquals(listOf(Color("c1", "Jade White", "#FFFFFF", "mat1"), Color("c2", "Orange", "#FF6A13", "mat1")), server.colors)
    assertEquals(2, result.added.size)
    assertTrue(result.failures.isEmpty())
  }

  @Test
  fun `colors the material already has are not added twice, and the rest can follow later`() {
    val server = FakeServer()
    addFromCatalog(server, plan(server), setOf("Black"))

    val again = plan(server)

    assertEquals("mat1", again.material?.id)
    assertEquals(listOf(null, "Black", null), again.entries.map { it.existing?.name })
    addFromCatalog(server, again, setOf("Black", "Orange", "Jade White"))
    assertEquals(listOf("Black", "Jade White", "Orange"), server.colors.map { it.name })
    assertEquals(1, server.materials.size)
  }

  @Test
  fun `a name another material already uses gets the line added to it`() {
    val server = FakeServer()
    server.colors += Color("mine", "Black", "#101010", "some-other-material")

    val plan = plan(server)

    assertEquals(listOf("Jade White", "Black (PLA Basic)", "Orange"), plan.entries.map { it.name })
    assertTrue(plan.entries.all { it.existing == null })
    addFromCatalog(server, plan, setOf("Black"))
    assertEquals(listOf("Black", "Black (PLA Basic)"), server.colors.map { it.name })
    // And next time that one counts as there.
    assertEquals("Black (PLA Basic)", plan(server).entries[1].existing?.name)
  }

  @Test
  fun `a profile chosen by hand is kept, and one that has since arrived is filled in`() {
    val server = FakeServer()
    server.materials += Material("mat1", "bambu pla basic", "PLA", mapOf("p1s" to "hand-picked"))

    val result = addFromCatalog(server, plan(server), emptySet())

    assertEquals(mapOf("p1s" to "hand-picked", "p2s" to "f-basic-p2s"), result.material.presets)
    assertEquals("bambu pla basic", result.material.name)
  }

  @Test
  fun `a color the server refuses is reported and the others still go`() {
    val server = FakeServer()
    val plan = plan(server)
    server.colors += Color("late", "Orange", "#FF0000", null) // arrived after the plan was made

    val result = addFromCatalog(server, plan, setOf("Jade White", "Orange", "Black"))

    assertEquals(listOf("Jade White", "Black"), result.added.map { it.name })
    assertEquals(listOf("Orange was not added: there is already a color named 'Orange'"), result.failures)
  }
}
