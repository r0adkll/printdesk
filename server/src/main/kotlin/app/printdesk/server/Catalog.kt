package app.printdesk.server

import app.printdesk.model.AddCatalogColors
import app.printdesk.model.AddedCatalogColors
import app.printdesk.model.CatalogBrand
import app.printdesk.model.CatalogLine
import app.printdesk.model.CatalogLineColor
import app.printdesk.model.CatalogLinePlan
import app.printdesk.model.CatalogStatus
import app.printdesk.model.CatalogType
import app.printdesk.model.Color
import app.printdesk.model.Material
import app.printdesk.model.PresetKind
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SlicerId
import app.printdesk.model.machinePreset
import app.printdesk.model.presets
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.time.Duration
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import org.slf4j.LoggerFactory

/** The catalog could not be fetched, or fetching is turned off. */
class CatalogUnavailable(message: String) : Exception(message)

/**
 * A copy of the Open Filament Database (openfilamentdatabase.org, MIT): makers, their filament
 * lines, and each line's colors with the maker's shade. It is community data kept by SimplyPrint.
 *
 * The server keeps the download as one file under its data folder and reads it into memory, so
 * browsing works with no network once it has been fetched; it only goes stale. It is fetched
 * when asked, and by the daily check when it is missing or a week old.
 *
 * It also does the adding: a line becomes a material, and the chosen colors become its colors,
 * so every client adds colors the same way.
 */
class Catalog(
  dir: File,
  private val clock: () -> Long,
  /** Downloads the catalog. Null when fetching is turned off. */
  private val fetch: (() -> ByteArray)?,
  private val settings: Settings,
  private val options: Options,
) {
  private val log = LoggerFactory.getLogger(Catalog::class.java)
  private val file = File(dir, "open-filament-database.json.gz")

  private class Shade(val name: String, val hex: String, val discontinued: Boolean)
  private class Line(val id: String, val brandId: String, val brand: String, val name: String, val type: String, val discontinued: Boolean, val shades: List<Shade>, val leftOut: Int) {
    fun summary() = CatalogLine(id, brand, name, type, shades.size, discontinued)
  }
  private class Loaded(val version: String?, val lines: List<Line>) {
    val byId = lines.associateBy { it.id }
  }

  @Volatile private var loaded: Loaded? = null

  private fun data(): Loaded? = loaded ?: synchronized(this) {
    loaded ?: file.takeIf { it.isFile }?.let {
      try {
        parse(it.readBytes())
      } catch (e: Exception) {
        log.error("the stored filament catalog could not be read; fetch it again", e)
        null
      }
    }.also { loaded = it }
  }

  fun status(): CatalogStatus {
    val data = data()
    return CatalogStatus(
      data?.version, file.takeIf { it.isFile && data != null }?.lastModified(),
      brands = data?.lines.orEmpty().map { it.brandId }.distinct().size,
      lines = data?.lines.orEmpty().size,
      colors = data?.lines.orEmpty().sumOf { it.shades.size },
      attribution = ATTRIBUTION,
    )
  }

  /** Fetches the catalog now and replaces the copy. A download that cannot be read leaves the old copy alone. */
  fun refresh(): CatalogStatus {
    val fetch = fetch ?: throw CatalogUnavailable("fetching the filament catalog is turned off on this server")
    val bytes = try {
      fetch()
    } catch (e: Exception) {
      throw CatalogUnavailable("the filament catalog could not be fetched: ${e.message ?: e::class.simpleName}")
    }
    val parsed = try {
      parse(bytes)
    } catch (e: Exception) {
      throw CatalogUnavailable("the filament catalog that came back could not be read")
    }
    if (parsed.lines.isEmpty()) throw CatalogUnavailable("the filament catalog that came back is empty")
    synchronized(this) {
      file.parentFile.mkdirs()
      val temp = File(file.parentFile, file.name + ".part")
      temp.writeBytes(bytes)
      if (!temp.renameTo(file)) {
        file.delete()
        check(temp.renameTo(file)) { "could not store the filament catalog" }
      }
      file.setLastModified(clock())
      loaded = parsed
    }
    return status()
  }

  /** Checks once a day, and fetches when there is no copy or it is a week old. */
  fun schedule(scope: CoroutineScope): Job = scope.launch {
    while (isActive) {
      if (fetch != null && (!file.isFile || clock() - file.lastModified() > STALE_AFTER.toMillis())) {
        try {
          val status = refresh()
          log.info("filament catalog fetched: {} ({} colors)", status.version, status.colors)
        } catch (e: Exception) {
          log.warn("filament catalog not fetched: {}", e.message)
        }
      }
      delay(Duration.ofDays(1).toMillis())
    }
  }

  private fun matching(type: String?, brand: String?) = data()?.lines.orEmpty().filter {
    (type == null || it.type.equals(type, ignoreCase = true)) && (brand == null || it.brandId == brand)
  }

  /** Makers, each with what it has of [type] when one is given; makers with nothing of it are left out. */
  fun brands(type: String?): List<CatalogBrand> = matching(type, null).groupBy { it.brandId }
    .map { (id, lines) -> CatalogBrand(id, lines.first().brand, lines.size, lines.sumOf { it.shades.size }) }
    .sortedBy { it.name.lowercase() }

  /** Kinds of plastic, most lines first, among one maker's lines when [brand] is given. */
  fun types(brand: String?): List<CatalogType> = matching(null, brand).groupBy { it.type }
    .map { (type, lines) -> CatalogType(type, lines.size) }
    .sortedWith(compareBy({ -it.lines }, { it.name }))

  /** Lines, narrowed by maker, kind of plastic and words that must each appear in the maker, line or kind. */
  fun lines(brand: String?, type: String?, search: String?): List<CatalogLine> {
    val words = search.orEmpty().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return matching(type, brand)
      .filter { line -> words.all { it in line.brand.lowercase() || it in line.name.lowercase() || it in line.type.lowercase() } }
      .sortedWith(compareBy({ it.discontinued }, { it.brand.lowercase() }, { it.name.lowercase() }))
      .take(MAX_LINES).map { it.summary() }
  }

  /** The name a line's material gets here. Bambu Lab's follow the slicer's presets: "Bambu PLA Basic". */
  private fun materialName(line: Line): String {
    val maker = if (line.brand.equals("Bambu Lab", ignoreCase = true)) "Bambu" else line.brand
    return if (line.name.startsWith(maker, ignoreCase = true)) line.name else "$maker ${line.name}"
  }

  private class Plan(val line: Line, val materialName: String, val material: Material?, val entries: List<Pair<Shade, CatalogLineColor>>, val profiles: Map<SlicerId, Map<String, String>>, val without: List<String>)

  /**
   * What adding a line means against what the server has.
   * - The material is found by its name.
   * - A color is already there when the material has one by the maker's name.
   * - A color keeps the maker's name. Names only have to differ within a material.
   * - Each printer gets the line's own profile when the server has one: a filament preset named
   *   after the material, "Bambu PLA Basic @...", that says it fits the printer. A profile already
   *   chosen is kept.
   */
  private fun planOf(line: Line): Plan {
    val name = materialName(line)
    val material = settings.materials().firstOrNull { it.name.equals(name, ignoreCase = true) }
    val own = options.colors().filter { material != null && it.materialId == material.id }.associateBy { it.name.lowercase() }
    val entries = line.shades.map { shade ->
      // Colors added while names had to be unique everywhere carry the line: "Black (PETG HF)".
      val existing = own[shade.name.lowercase()] ?: own["${shade.name} (${line.name})".lowercase()]
      shade to CatalogLineColor(shade.name, shade.hex, existing?.name ?: shade.name, existing?.id, shade.discontinued)
    }
    val presets = settings.presets()
    val machines = presets.filter { it.kind == PresetKind.MACHINE }.associate { it.id to it.name }
    val ofLine = presets.filter { it.kind == PresetKind.FILAMENT && it.name.startsWith("$name @", ignoreCase = true) }.sortedBy { it.name }
    val printers = settings.printers()
    // For each slicer, from among its own.
    val profiles = SlicerId.all.associateWith { engine ->
      printers.mapNotNull { printer ->
        val machine = machines[printer.machinePreset(engine)]
        val found = material?.presets(engine)?.get(printer.id) ?: ofLine.firstOrNull { it.flavor == engine.text && machine != null && machine in it.compatiblePrinters }?.id
        found?.let { printer.id to it }
      }.toMap()
    }
    return Plan(line, name, material, entries, profiles, printers.filter { it.id !in profiles.getValue(SlicerId.BAMBU) }.map { it.name })
  }

  fun plan(lineId: String): CatalogLinePlan? {
    val plan = planOf(data()?.byId?.get(lineId) ?: return null)
    return CatalogLinePlan(plan.line.summary(), plan.materialName, plan.material?.id, plan.entries.map { it.second }, plan.without, plan.line.leftOut)
  }

  /** Adds the named colors of a line, making the material first when it is not there. A refused color is reported and the rest still go. */
  fun add(lineId: String, request: AddCatalogColors): AddedCatalogColors? {
    val plan = planOf(data()?.byId?.get(lineId) ?: return null)
    val wanted = request.colors.map { it.lowercase() }.toSet()
    val existing = plan.material
    val usual = plan.profiles.getValue(SlicerId.BAMBU)
    val others = (plan.profiles - SlicerId.BAMBU).filterValues { it.isNotEmpty() }
    val material = when {
      existing == null -> settings.saveMaterial(null, SaveMaterial(plan.materialName, plan.line.type, usual, others))!!
      existing.presets != usual || existing.enginePresets != others -> settings.saveMaterial(existing.id, SaveMaterial(existing.name, existing.type, usual, others))!!
      else -> existing
    }
    val added = mutableListOf<Color>()
    val failures = mutableListOf<String>()
    for ((shade, color) in plan.entries) {
      if (color.colorId != null || shade.name.lowercase() !in wanted) continue
      try {
        added += options.createColor(SaveColor(color.nameHere, shade.hex, material.id))
      } catch (e: InvalidException) {
        failures += "${color.nameHere} was not added: ${e.message}"
      }
    }
    return AddedCatalogColors(material, added, failures)
  }

  // The download's shape; only what is kept. It is community data and uneven, hence the defaults.
  @Serializable private class DumpBrand(val id: String, val name: String)
  @Serializable private class DumpFilament(val id: String, val name: String, val brand_id: String, val material: String? = null, val discontinued: Boolean = false)
  @Serializable private class DumpVariant(val name: String, val filament_id: String, val color_hex: String? = null, val discontinued: Boolean = false)
  @Serializable private class Dump(val version: String? = null, val brands: List<DumpBrand> = emptyList(), val filaments: List<DumpFilament> = emptyList(), val variants: List<DumpVariant> = emptyList())

  @OptIn(ExperimentalSerializationApi::class)
  private fun parse(gz: ByteArray): Loaded {
    val dump = GZIPInputStream(ByteArrayInputStream(gz)).use { json.decodeFromStream(Dump.serializer(), it) }
    val brands = dump.brands.associate { it.id to it.name.trim() }
    val variants = dump.variants.groupBy { it.filament_id }
    val lines = dump.filaments.mapNotNull { filament ->
      val brand = brands[filament.brand_id]?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
      val all = variants[filament.id].orEmpty().filter { it.name.isNotBlank() }.distinctBy { it.name.trim().lowercase() }
      val shades = all.mapNotNull { variant ->
        val hex = variant.color_hex?.trim()?.uppercase()?.takeIf { HEX.matches(it) } ?: return@mapNotNull null
        Shade(variant.name.trim(), hex, variant.discontinued || filament.discontinued)
      }.sortedBy { it.name.lowercase() }
      if (shades.isEmpty() || filament.name.isBlank()) return@mapNotNull null
      Line(filament.id, filament.brand_id, brand, filament.name.trim(), filament.material?.trim()?.takeIf { it.isNotEmpty() } ?: "Other", filament.discontinued, shades, all.size - shades.size)
    }
    return Loaded(dump.version, lines)
  }

  companion object {
    const val DEFAULT_URL = "https://api.openfilamentdatabase.org/json/all.json.gz"
    const val ATTRIBUTION = "Filament data from the Open Filament Database (openfilamentdatabase.org), maintained by SimplyPrint."
    private const val MAX_LINES = 500
    private val STALE_AFTER: Duration = Duration.ofDays(7)
    private val HEX = Regex("#[0-9A-F]{6}")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** A plain download with time limits, using nothing beyond the JDK's base module. */
    fun fetcher(url: String): () -> ByteArray = {
      val connection = URI(url).toURL().openConnection()
      connection.connectTimeout = 15_000
      connection.readTimeout = 60_000
      connection.setRequestProperty("User-Agent", "printdesk")
      connection.getInputStream().use { it.readBytes() }
    }
  }
}
