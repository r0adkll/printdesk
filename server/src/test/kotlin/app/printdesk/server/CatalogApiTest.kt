package app.printdesk.server

import app.printdesk.model.AddCatalogColors
import app.printdesk.model.AddedCatalogColors
import app.printdesk.model.ApiError
import app.printdesk.model.CatalogBrand
import app.printdesk.model.CatalogLine
import app.printdesk.model.CatalogLinePlan
import app.printdesk.model.CatalogStatus
import app.printdesk.model.CatalogType
import app.printdesk.model.Color
import app.printdesk.model.Material
import app.printdesk.model.PresetKind
import app.printdesk.model.Printer
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrinter
import app.printdesk.model.SavedPreset
import app.printdesk.model.SlicerId
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class CatalogApiTest {

  private fun gz(text: String): ByteArray = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.encodeToByteArray()) } }.toByteArray()

  /** A small download in the catalog's own shape, with the unevenness the real one has. */
  private val dump = gz(
    """
    {"version":"2026.12.29","license":"MIT","sizes":[{"id":"s1","anything":true}],
     "brands":[{"id":"b-bambu","name":"Bambu Lab","origin":"CN"},{"id":"b-over","name":"Overture"},{"id":"b-empty","name":"Nothing Yet"}],
     "filaments":[
       {"id":"l-basic","name":"PLA Basic","brand_id":"b-bambu","material":"PLA","density":1.24},
       {"id":"l-petg","name":"PETG HF","brand_id":"b-bambu","material":"PETG"},
       {"id":"l-over","name":"Overture PLA Pro","brand_id":"b-over","material":"PLA"},
       {"id":"l-old","name":"Easy PLA","brand_id":"b-over","material":"PLA","discontinued":true},
       {"id":"l-none","name":"Mystery","brand_id":"b-over"},
       {"id":"l-lost","name":"No Maker","brand_id":"b-gone","material":"PLA"}
     ],
     "variants":[
       {"id":"v1","name":"Black","color_hex":"#000000","filament_id":"l-basic"},
       {"id":"v2","name":"Jade White","color_hex":"#ffffff","filament_id":"l-basic"},
       {"id":"v3","name":"Orange","color_hex":"#FF6A13","filament_id":"l-basic","discontinued":true},
       {"id":"v4","name":"Arctic Whisper","color_hex":"","filament_id":"l-basic"},
       {"id":"v5","name":"Black","color_hex":"#101010","filament_id":"l-petg"},
       {"id":"v6","name":"Space Gray","color_hex":"#5A5A5A","filament_id":"l-over"},
       {"id":"v7","name":"White","color_hex":"#FFFFFF","filament_id":"l-old"},
       {"id":"v8","name":"Clear","filament_id":"l-none"},
       {"id":"v9","name":"Red","color_hex":"#FF0000","filament_id":"l-lost"}
     ]}
    """.trimIndent(),
  )

  private suspend fun <T> HttpResponse.read(serializer: KSerializer<T>): T = Json.decodeFromString(serializer, bodyAsText())
  private suspend fun <T> TestServer.get(path: String, serializer: KSerializer<T>) = client.get("/api/v1$path").read(serializer)
  private suspend fun <T> TestServer.post(path: String, serializer: KSerializer<T>, body: T) =
    client.post("/api/v1$path") { contentType(ContentType.Application.Json); setBody(Json.encodeToString(serializer, body)) }
  private suspend fun TestServer.fetched() = client.post("/api/v1/catalog/refresh").read(CatalogStatus.serializer())
  private suspend fun TestServer.plan(line: String) = get("/catalog/lines/$line", CatalogLinePlan.serializer())
  private suspend fun TestServer.add(line: String, vararg colors: String) =
    post("/catalog/lines/$line/colors", AddCatalogColors.serializer(), AddCatalogColors(colors.toList())).read(AddedCatalogColors.serializer())
  private suspend fun TestServer.colors() = get("/colors", ListSerializer(Color.serializer()))
  private suspend fun TestServer.materials() = get("/materials", ListSerializer(Material.serializer()))

  @Test
  fun `before the first fetch the catalog is empty, and says whose data it will be`() = withServer(catalog = { dump }) {
    val status = get("/catalog", CatalogStatus.serializer())

    assertEquals(CatalogStatus(null, null, 0, 0, 0, Catalog.ATTRIBUTION), status)
    assertEquals(emptyList(), get("/catalog/brands", ListSerializer(CatalogBrand.serializer())))
    assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/catalog/lines/l-basic").status)
  }

  @Test
  fun `fetching keeps what has a maker and at least one shade, and counts it`() = withServer(catalog = { dump }) {
    val status = fetched()

    // Kept: PLA Basic (3 with a shade), PETG HF, Overture PLA Pro, Easy PLA. Dropped: no shade at all, no maker.
    assertEquals(CatalogStatus("2026.12.29", TEST_NOW, brands = 2, lines = 4, colors = 6, Catalog.ATTRIBUTION), status)
    assertEquals(status, get("/catalog", CatalogStatus.serializer()))
    assertEquals(listOf(CatalogBrand("b-bambu", "Bambu Lab", 2, 4), CatalogBrand("b-over", "Overture", 2, 2)), get("/catalog/brands", ListSerializer(CatalogBrand.serializer())))
  }

  @Test
  fun `makers and kinds of plastic narrow each other, and lines are found by words`() = withServer(catalog = { dump }) {
    fetched()
    val lines = ListSerializer(CatalogLine.serializer())

    assertEquals(listOf(CatalogBrand("b-bambu", "Bambu Lab", 1, 1)), get("/catalog/brands?type=petg", ListSerializer(CatalogBrand.serializer())))
    assertEquals(listOf(CatalogType("PLA", 3), CatalogType("PETG", 1)), get("/catalog/types", ListSerializer(CatalogType.serializer())))
    assertEquals(listOf(CatalogType("PLA", 2)), get("/catalog/types?brand=b-over", ListSerializer(CatalogType.serializer())))
    // What is still made comes before what is not.
    assertEquals(
      listOf(CatalogLine("l-over", "Overture", "Overture PLA Pro", "PLA", 1), CatalogLine("l-old", "Overture", "Easy PLA", "PLA", 1, discontinued = true)),
      get("/catalog/lines?brand=b-over", lines),
    )
    assertEquals(listOf("PLA Basic"), get("/catalog/lines?search=bambu+pla", lines).map { it.name })
    assertEquals(listOf("PETG HF"), get("/catalog/lines?brand=b-bambu&type=PETG", lines).map { it.name })
    assertEquals(4, get("/catalog/lines", lines).size)
  }

  @Test
  fun `a line's colors are set against the server, and adding makes its material once`() = withServer(catalog = { dump }) {
    fetched()

    val before = plan("l-basic")
    assertEquals("Bambu PLA Basic", before.materialName) // as the slicer's presets say it, not "Bambu Lab PLA Basic"
    assertNull(before.materialId)
    assertEquals(listOf("Black" to "#000000", "Jade White" to "#FFFFFF", "Orange" to "#FF6A13"), before.colors.map { it.name to it.hex })
    assertEquals(listOf(false, false, true), before.colors.map { it.discontinued })
    assertEquals(1, before.leftOut) // the one with no shade
    assertTrue(before.colors.all { it.colorId == null && it.nameHere == it.name })

    val added = add("l-basic", "black", "Jade White")

    assertEquals("Bambu PLA Basic" to "PLA", added.material.name to added.material.type)
    assertEquals(listOf("Black", "Jade White"), added.added.map { it.name })
    assertTrue(added.added.all { it.materialId == added.material.id })
    assertEquals(emptyList(), added.failures)

    // Now those two count as there; asking for all three adds only the third, into the same material.
    val after = plan("l-basic")
    assertEquals(added.material.id, after.materialId)
    assertEquals(listOf(true, true, false), after.colors.map { it.colorId != null })
    assertEquals(listOf("Orange"), add("l-basic", "Black", "Jade White", "Orange").added.map { it.name })
    assertEquals(1, materials().size)
    assertEquals(3, colors().size)
  }

  @Test
  fun `a maker's name already in the line is not said twice, and two materials can each have a Black`() = withServer(catalog = { dump }) {
    fetched()
    assertEquals("Overture PLA Pro", plan("l-over").materialName)
    val basic = add("l-basic", "Black")

    val petg = plan("l-petg")

    assertEquals("Black", petg.colors.single().nameHere)
    assertNull(petg.colors.single().colorId) // the other material's Black is not this one's
    val added = add("l-petg", "Black")
    assertEquals(emptyList(), added.failures)
    assertEquals(listOf("Black" to basic.material.id, "Black" to added.material.id).toSet(), colors().map { it.name to it.materialId!! }.toSet())
    assertTrue(plan("l-petg").colors.single().colorId != null)
    // Within one material the name is still taken, and the refusal names the material.
    val again = post("/colors", SaveColor.serializer(), SaveColor("black", "#111111", added.material.id))
    assertEquals(HttpStatusCode.UnprocessableEntity, again.status)
    assertEquals("Bambu PETG HF already has a color named 'black'", again.read(ApiError.serializer()).error)
  }

  @Test
  fun `a color added when names had to differ everywhere still counts as the line's own`() = withServer(catalog = { dump }) {
    fetched()
    val material = add("l-petg").material
    post("/colors", SaveColor.serializer(), SaveColor("Black (PETG HF)", "#101010", material.id))

    val color = plan("l-petg").colors.single()

    assertEquals("Black (PETG HF)", color.nameHere)
    assertTrue(color.colorId != null)
    assertEquals(emptyList(), add("l-petg", "Black").added)
  }

  @Test
  fun `each printer gets the line's own profile when the server has one, and a hand-picked one is kept`() = withServer(catalog = { dump }) {
    fetched()
    fun doc(vararg pairs: Pair<String, String>) = buildJsonObject { pairs.forEach { (k, v) -> put(k, v) } }
    suspend fun preset(kind: PresetKind, name: String, vararg flat: Pair<String, String>, flavor: String = "bambu") =
      post("/presets", SavePreset.serializer(), SavePreset(kind, name, flavor, "2.9.2", doc(), doc("layer_height" to "0.2", *flat))).read(SavedPreset.serializer()).preset
    suspend fun printer(name: String, machine: String) = post("/printers", SavePrinter.serializer(), SavePrinter(name, "P", machine)).read(Printer.serializer())
    val p2s = printer("P2S", preset(PresetKind.MACHINE, "Bambu Lab P2S 0.4 nozzle").id)
    val garage = printer("Garage", preset(PresetKind.MACHINE, "Bambu Lab P1S 0.4 nozzle").id)
    val basicForP2s = preset(PresetKind.FILAMENT, "Bambu PLA Basic @BBL P2S", "compatible_printers" to "Bambu Lab P2S 0.4 nozzle")
    preset(PresetKind.FILAMENT, "Bambu PLA Basic Silk @BBL P1S", "compatible_printers" to "Bambu Lab P1S 0.4 nozzle") // another line's

    assertEquals(listOf("Garage"), plan("l-basic").printersWithoutProfile)
    val added = add("l-basic", "Black")
    assertEquals(mapOf(p2s.id to basicForP2s.id), added.material.presets)

    // The owner picks one by hand for the other printer; the next add leaves it alone.
    val tuned = preset(PresetKind.FILAMENT, "My tuned PLA")
    client.put("/api/v1/materials/${added.material.id}") {
      contentType(ContentType.Application.Json)
      setBody(Json.encodeToString(SaveMaterial.serializer(), SaveMaterial(added.material.name, "PLA", added.material.presets + (garage.id to tuned.id))))
    }
    assertEquals(emptyList(), plan("l-basic").printersWithoutProfile)
    assertEquals(mapOf(p2s.id to basicForP2s.id, garage.id to tuned.id), add("l-basic", "Orange").material.presets)
    assertEquals(emptyMap(), added.material.enginePresets)

    // OrcaSlicer's own preset of the line, called the same, goes with OrcaSlicer's.
    val orca = preset(PresetKind.FILAMENT, "Bambu PLA Basic @BBL P2S", "compatible_printers" to "Bambu Lab P2S 0.4 nozzle", flavor = "orca")
    val machine = preset(PresetKind.MACHINE, "Bambu Lab P2S 0.4 nozzle", flavor = "orca")
    client.put("/api/v1/printers/${p2s.id}") {
      contentType(ContentType.Application.Json)
      setBody(Json.encodeToString(SavePrinter.serializer(), SavePrinter("P2S", "P", p2s.machinePreset, mapOf(SlicerId.ORCA to machine.id))))
    }
    val both = add("l-basic", "Orange").material
    assertEquals(mapOf(p2s.id to basicForP2s.id, garage.id to tuned.id), both.presets)
    assertEquals(mapOf(SlicerId.ORCA to mapOf(p2s.id to orca.id)), both.enginePresets)
  }

  @Test
  fun `a failed or unreadable download is said, and leaves the copy as it was`() {
    var answer: () -> ByteArray = { dump }
    withServer(catalog = { answer() }) {
      fetched()
      answer = { throw java.io.IOException("connection refused") }
      val refused = client.post("/api/v1/catalog/refresh")
      assertEquals(HttpStatusCode.BadGateway, refused.status)
      assertEquals("the filament catalog could not be fetched: connection refused", refused.read(ApiError.serializer()).error)

      answer = { "not a catalog".encodeToByteArray() }
      assertEquals("the filament catalog that came back could not be read", client.post("/api/v1/catalog/refresh").read(ApiError.serializer()).error)
      answer = { gz("""{"brands":[],"filaments":[],"variants":[]}""") }
      assertEquals("the filament catalog that came back is empty", client.post("/api/v1/catalog/refresh").read(ApiError.serializer()).error)

      assertEquals(4, get("/catalog", CatalogStatus.serializer()).lines)
    }
  }

  @Test
  fun `with fetching turned off the server says so, and an unknown line is not found`() = withServer {
    val refused = client.post("/api/v1/catalog/refresh")

    assertEquals(HttpStatusCode.BadGateway, refused.status)
    assertEquals("fetching the filament catalog is turned off on this server", refused.read(ApiError.serializer()).error)
    assertEquals(HttpStatusCode.NotFound, post("/catalog/lines/nope/colors", AddCatalogColors.serializer(), AddCatalogColors(listOf("Black"))).status)
  }

  @Test
  fun `the copy survives a restart, and the address comes from the environment`() {
    val dir = java.nio.file.Files.createTempDirectory("printdesk-catalog").toFile()
    try {
      ServerGraph(Config(dir, 0), { TEST_NOW }, catalogFetch = { dump }).also { it.catalog.refresh(); it.close() }
      val again = ServerGraph(Config(dir, 0), { TEST_NOW })
      assertEquals(4, again.catalog.status().lines)
      assertEquals(TEST_NOW, again.catalog.status().refreshedAtEpochMillis)
      again.close()
    } finally {
      dir.deleteRecursively()
    }
    assertEquals(Catalog.DEFAULT_URL, Config.fromEnv(emptyMap()).catalogUrl)
    assertNull(Config.fromEnv(mapOf("PRINTDESK_CATALOG_URL" to "off")).catalogUrl)
    assertEquals("https://mirror.example.com/all.json.gz", Config.fromEnv(mapOf("PRINTDESK_CATALOG_URL" to "https://mirror.example.com/all.json.gz")).catalogUrl)
  }

  /** Runs only when given a real download: checks the real catalog reads, and says how big it is. */
  @Test
  fun `the real catalog, when asked for`() {
    val real = System.getenv("PRINTDESK_REAL_CATALOG")?.let(::File)?.takeIf { it.isFile } ?: return
    withServer(catalog = { real.readBytes() }) {
      val status = fetched()
      println("REAL CATALOG $status")
      val bambu = get("/catalog/brands", ListSerializer(CatalogBrand.serializer())).first { it.name == "Bambu Lab" }
      val basic = get("/catalog/lines?brand=${bambu.id}", ListSerializer(CatalogLine.serializer())).first { it.name == "PLA Basic" }
      val plan = plan(basic.id)
      println("REAL PLAN ${plan.materialName} ${plan.colors.size} colors, left out ${plan.leftOut}: ${plan.colors.take(5).map { it.name to it.hex }}")
      assertTrue(status.colors > 10_000 && plan.colors.size > 20)
    }
  }
}
