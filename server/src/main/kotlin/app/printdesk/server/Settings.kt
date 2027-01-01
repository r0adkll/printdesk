package app.printdesk.server

import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import app.printdesk.model.Color
import app.printdesk.model.Job
import app.printdesk.model.Material
import app.printdesk.model.Preset
import app.printdesk.model.PresetKind
import app.printdesk.model.PresetRef
import app.printdesk.model.PresetVersion
import app.printdesk.model.Printer
import app.printdesk.model.Project
import app.printdesk.model.Recipe
import app.printdesk.model.ResolvedFilament
import app.printdesk.model.ResolvedJob
import app.printdesk.model.SaveJobRecipes
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrinter
import app.printdesk.model.SaveRecipe
import app.printdesk.model.SavedPreset
import app.printdesk.model.SlicerId
import app.printdesk.model.machinePreset
import app.printdesk.model.presets
import app.printdesk.model.Slot
import app.printdesk.server.db.PrintdeskDb
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Presets, printers, materials and recipes, and which exact settings a job would be sliced with. */
class Settings(
  private val db: PrintdeskDb,
  private val clock: () -> Long,
  private val newId: () -> String = { UUID.randomUUID().toString() },
) {
  private val q get() = db.settingsQueries

  // Presets

  /** Stores a preset pulled from a slicer. Adds a version only when the settings actually changed. */
  fun savePreset(request: SavePreset): SavedPreset {
    val name = request.name.trim()
    val flavor = request.flavor.trim().lowercase()
    if (name.isEmpty()) throw InvalidException("a preset needs a name")
    if (flavor.isEmpty()) throw InvalidException("a preset needs a slicer flavor, such as 'bambu'")
    if (request.systemBase.isBlank()) throw InvalidException("a preset needs the slicer version it was flattened against")
    if (request.flattened.isEmpty()) throw InvalidException("a preset needs its flattened settings")

    var created = false
    val id = db.transactionWithResult {
      val existing = q.presetByKey(request.kind.name, name, flavor).executeAsOneOrNull()
      val presetId = existing?.id ?: newId().also { q.insertPreset(it, request.kind.name, name, flavor, clock()) }
      val latest = q.latestVersion(presetId).executeAsOneOrNull()
      val unchanged = latest != null &&
        Json.parseToJsonElement(latest.flattened_json) == request.flattened &&
        Json.parseToJsonElement(latest.document_json) == request.document
      if (!unchanged) {
        q.insertVersion(
          presetId, (latest?.number ?: 0) + 1, request.systemBase.trim(),
          Json.encodeToString(JsonObject.serializer(), request.document),
          Json.encodeToString(JsonObject.serializer(), request.flattened),
          clock(),
        )
        created = true
      }
      presetId
    }
    return SavedPreset(preset(id)!!, created)
  }

  fun presets(): List<Preset> = q.presets().executeAsList().mapNotNull { preset(it.id) }

  fun preset(id: String): Preset? {
    val row = q.presetById(id).executeAsOneOrNull() ?: return null
    val latest = q.latestVersion(id).executeAsOne()
    val kind = PresetKind.valueOf(row.kind)
    val flattened = Json.parseToJsonElement(latest.flattened_json) as? JsonObject ?: JsonObject(emptyMap())
    fun strings(key: String) = when (val value = flattened[key]) {
      is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
      is JsonPrimitive -> listOfNotNull(value.contentOrNull)
      else -> emptyList()
    }.filter { it.isNotBlank() }
    return Preset(
      row.id, kind, row.name, row.flavor, latest.number.toInt(), latest.system_base, latest.created_at,
      compatiblePrinters = if (kind == PresetKind.MACHINE) emptyList() else strings("compatible_printers"),
      answersTo = if (kind == PresetKind.MACHINE) (listOf(row.name) + strings("inherits")).distinct() else emptyList(),
    )
  }

  fun presetVersion(id: String, number: Int): PresetVersion? =
    q.versionByNumber(id, number.toLong()).executeAsOneOrNull()?.let {
      PresetVersion(
        it.number.toInt(), it.system_base, it.created_at,
        Json.decodeFromString(JsonObject.serializer(), it.document_json),
        Json.decodeFromString(JsonObject.serializer(), it.flattened_json),
      )
    }

  private fun requirePreset(id: String, kind: PresetKind, engine: SlicerId, what: String): Preset {
    val preset = preset(id) ?: throw InvalidException("$what names a preset that does not exist")
    if (preset.kind != kind) {
      throw InvalidException("$what needs a ${kind.name.lowercase()} preset, but '${preset.name}' is a ${preset.kind.name.lowercase()} preset")
    }
    if (preset.flavor != engine.text) throw InvalidException("$what needs a preset of ${engine.label}'s, but '${preset.name}' is one of ${SlicerId(preset.flavor).label}'s")
    return preset
  }

  /** Refuses a slicer there is no such thing as. */
  fun requireEngine(engine: SlicerId) {
    if (engine !in SlicerId.all) throw InvalidException("there is no slicer '$engine'")
  }

  /** Refuses presets of slicers there are not, and Bambu Studio's, which have a place of their own. */
  private fun <T> Map<SlicerId, T>.checked(): Map<SlicerId, T> = onEach { (engine, _) ->
    requireEngine(engine)
    if (engine == SlicerId.BAMBU) throw InvalidException("the presets of ${engine.label} do not go with those of the other slicers")
  }

  // Printers

  fun printers(): List<Printer> = q.printers().executeAsList().map { printer(it.id)!! }

  fun printer(id: String): Printer? = q.printerById(id).executeAsOneOrNull()?.let { row ->
    val presets = q.printerPresets(id).executeAsList().associate { SlicerId(it.flavor) to it.preset_id }
    Printer(row.id, row.name, row.model, presets[SlicerId.BAMBU], presets - SlicerId.BAMBU)
  }

  fun savePrinter(id: String?, request: SavePrinter): Printer? {
    val before = id?.let { printer(it) ?: return null }
    val name = request.name.trim()
    if (name.isEmpty()) throw InvalidException("a printer needs a name")
    if (request.model.isBlank()) throw InvalidException("a printer needs a model")
    q.printerByName(name).executeAsOneOrNull()?.takeIf { it.id != id }?.let { throw InvalidException("there is already a printer named '$name'") }
    val presets = request.enginePresets?.checked() ?: before?.enginePresets.orEmpty()
    val all = presets + listOfNotNull(request.machinePreset?.let { SlicerId.BAMBU to it })
    for ((engine, preset) in all) requirePreset(preset, PresetKind.MACHINE, engine, "printer '$name'")
    val printerId = id ?: newId()
    db.transaction {
      if (id == null) q.insertPrinter(printerId, name, request.model.trim(), clock()) else q.updatePrinter(name, request.model.trim(), printerId)
      q.clearPrinterPresets(printerId)
      for ((engine, preset) in all) q.insertPrinterPreset(printerId, engine.text, preset)
    }
    return printer(printerId)
  }

  /**
   * Deletes a printer and, with it, the preset each material and recipe had for it: those mean
   * nothing without the printer. Refused while machines are of this printer, since adding one again
   * takes its access code. False when there is no such printer.
   */
  fun deletePrinter(id: String): Boolean {
    val printer = printer(id) ?: return false
    db.transaction {
      val machines = db.machineQueries.machinesOfPrinter(id).executeAsList()
      if (machines.isNotEmpty()) {
        val names = machines.joinToString { "'${it.name}'" }
        val (are, them) = if (machines.size == 1) "machine $names is" to "it" else "machines $names are" to "them"
        throw InUseException("$are of printer '${printer.name}'; delete $them or give $them another printer first")
      }
      q.deleteMaterialPresetsOfPrinter(id)
      q.deleteRecipePresetsOfPrinter(id)
      q.clearPrinterPresets(id)
      q.deletePrinter(id)
    }
    return true
  }

  /** Deletes a material no color is made of. Refused, naming a color, while one still is. */
  /** Says which project slot is printed in a material, if any. Set by [Options], which reads the projects' options. */
  var materialUse: (String) -> String? = { null }

  fun deleteMaterial(id: String): Boolean {
    val material = material(id) ?: return false
    db.optionsQueries.colors().executeAsList().firstOrNull { it.material_id == id }?.let {
      throw InUseException("color '${it.name}' is made of '${material.name}'; give it another material first")
    }
    materialUse(id)?.let { throw InUseException("$it is printed in '${material.name}'; take it off that slot first") }
    db.transaction {
      q.clearMaterialPresets(id)
      q.deleteMaterial(id)
    }
    return true
  }

  /** Deletes a recipe no job prints with. Refused, naming a job, while one still does. */
  fun deleteRecipe(id: String): Boolean {
    val recipe = recipe(id) ?: return false
    q.jobsUsingRecipe(id).executeAsList().firstOrNull()?.let {
      throw InUseException("plate '${it.job_name}' of ${it.project_name} prints with '${recipe.name}'; give it another recipe first")
    }
    db.transaction {
      q.clearRecipePresets(id)
      q.deleteRecipe(id)
    }
    return true
  }

  private fun checkAssignments(all: Map<SlicerId, Map<String, String>>, kind: PresetKind, what: String) {
    for ((engine, presets) in all) for ((printerId, presetId) in presets) {
      val printer = printer(printerId) ?: throw InvalidException("$what has a preset for a printer that does not exist")
      requirePreset(presetId, kind, engine, "$what on ${printer.name}")
    }
  }

  // Materials

  fun materials(): List<Material> = q.materials().executeAsList().map { material(it.id)!! }

  fun material(id: String): Material? = q.materialById(id).executeAsOneOrNull()?.let { row ->
    val presets = q.materialPresets(id).executeAsList().groupBy({ SlicerId(it.flavor) }, { it.printer_id to it.preset_id }).mapValues { it.value.toMap() }
    Material(row.id, row.name, row.type, presets[SlicerId.BAMBU].orEmpty(), presets - SlicerId.BAMBU)
  }

  fun saveMaterial(id: String?, request: SaveMaterial): Material? {
    val before = id?.let { material(it) ?: return null }
    val name = request.name.trim()
    if (name.isEmpty()) throw InvalidException("a material needs a name")
    if (request.type.isBlank()) throw InvalidException("a material needs a type, such as PLA")
    q.materialByName(name).executeAsOneOrNull()?.takeIf { it.id != id }?.let { throw InvalidException("there is already a material named '$name'") }
    val presets = (request.enginePresets?.checked() ?: before?.enginePresets.orEmpty()) + (SlicerId.BAMBU to request.presets)
    checkAssignments(presets, PresetKind.FILAMENT, "material '$name'")
    val materialId = id ?: newId()
    db.transaction {
      if (id == null) q.insertMaterial(materialId, name, request.type.trim(), clock()) else q.updateMaterial(name, request.type.trim(), materialId)
      q.clearMaterialPresets(materialId)
      for ((engine, chosen) in presets) for ((printerId, presetId) in chosen) q.insertMaterialPreset(materialId, printerId, engine.text, presetId)
    }
    return material(materialId)
  }

  // Recipes

  fun recipes(): List<Recipe> = q.recipes().executeAsList().map { recipe(it.id)!! }

  fun recipe(id: String): Recipe? = q.recipeById(id).executeAsOneOrNull()?.let { row ->
    val presets = q.recipePresets(id).executeAsList().groupBy({ SlicerId(it.flavor) }, { it.printer_id to it.preset_id }).mapValues { it.value.toMap() }
    Recipe(row.id, row.name, presets[SlicerId.BAMBU].orEmpty(), SlicerId(row.engine), presets - SlicerId.BAMBU)
  }

  fun saveRecipe(id: String?, request: SaveRecipe): Recipe? {
    val before = id?.let { recipe(it) ?: return null }
    val name = request.name.trim()
    if (name.isEmpty()) throw InvalidException("a recipe needs a name")
    q.recipeByName(name).executeAsOneOrNull()?.takeIf { it.id != id }?.let { throw InvalidException("there is already a recipe named '$name'") }
    val engine = request.engine ?: before?.engine ?: SlicerId.BAMBU
    requireEngine(engine)
    val presets = (request.enginePresets?.checked() ?: before?.enginePresets.orEmpty()) + (SlicerId.BAMBU to request.presets)
    checkAssignments(presets, PresetKind.PROCESS, "recipe '$name'")
    val recipeId = id ?: newId()
    db.transaction {
      if (id == null) q.insertRecipe(recipeId, name, engine.text, clock()) else q.updateRecipe(name, engine.text, recipeId)
      q.clearRecipePresets(recipeId)
      for ((of, chosen) in presets) for ((printerId, presetId) in chosen) q.insertRecipePreset(recipeId, printerId, of.text, presetId)
    }
    return recipe(recipeId)
  }

  fun jobRecipesOf(projectId: String): Map<String, String> =
    q.jobRecipesOf(projectId).executeAsList().associate { it.job_name to it.recipe_id }

  /** Replaces which recipe each of the project's jobs prints with. */
  fun saveJobRecipes(project: Project, request: SaveJobRecipes) {
    val jobNames = project.versions.last().jobs.map { it.name }.toSet()
    for ((jobName, recipeId) in request.jobs) {
      if (jobName !in jobNames) throw InvalidException("this project has no plate named '$jobName'")
      if (recipe(recipeId) == null) throw InvalidException("plate '$jobName' is given a recipe that does not exist")
    }
    db.transaction {
      q.clearJobRecipes(project.id)
      for ((jobName, recipeId) in request.jobs) q.insertJobRecipe(project.id, jobName, recipeId)
    }
  }

  // Resolution

  /**
   * The exact settings [job] would be sliced with: a printer, its machine preset, the recipe's
   * process preset for that printer, and each used slot's material preset for it, all of the same
   * slicer: the [requestedEngine], or else the recipe's. Anything missing is added to [problems] and left null, so a caller sees the whole picture at once.
   */
  fun resolveJob(
    projectId: String,
    job: Job,
    slots: List<Slot>,
    colorBySlotId: Map<String, Color?>,
    requestedPrinter: String?,
    requestedEngine: SlicerId?,
    problems: MutableList<String>,
  ): ResolvedJob {
    val recipe = jobRecipesOf(projectId)[job.name]?.let(::recipe)
    val engine = requestedEngine ?: recipe?.engine ?: SlicerId.BAMBU
    val usedSlots = slots.filter { slot -> job.parts.any { it.slotId == slot.id } }
    val materials = usedSlots.associate { slot -> slot.id to colorBySlotId[slot.id]?.materialId?.let(::material) }

    if (recipe == null) problems += "plate '${job.name}' has no recipe"
    for (slot in usedSlots) {
      val color = colorBySlotId[slot.id] ?: continue
      if (materials[slot.id] == null) problems += "color '${color.name}' has no material, so slot '${slot.name}' cannot be printed"
    }

    // Said only of a slicer that is not the usual one.
    val whose = if (engine == SlicerId.BAMBU) "" else "${engine.label} "

    /** Why [printer] cannot print this job, or empty when it can. */
    fun gaps(printer: Printer): List<String> = buildList {
      if (printer.machinePreset(engine) == null) add("${printer.name} has no ${whose}machine preset")
      if (recipe != null && printer.id !in recipe.presets(engine)) add("recipe '${recipe.name}' has no ${whose}process preset for ${printer.name}")
      for (material in materials.values.filterNotNull().distinctBy { it.id }) {
        if (printer.id !in material.presets(engine)) add("material '${material.name}' has no ${whose}profile for ${printer.name}")
      }
    }

    val all = printers()
    val printer: Printer? = when {
      requestedPrinter != null -> printer(requestedPrinter).also {
        if (it == null) problems += "plate '${job.name}' was given a printer that does not exist" else problems += gaps(it)
      }
      all.isEmpty() -> null.also { problems += "there are no printers yet" }
      else -> all.firstOrNull { gaps(it).isEmpty() && recipe != null && materials.values.none { m -> m == null } }
        ?: null.also {
          // Only worth explaining when the job itself is set up; otherwise the messages above already say what to fix.
          if (recipe != null && materials.values.none { m -> m == null }) {
            problems += "no printer can print plate '${job.name}': " + all.joinToString("; ") { gaps(it).let { gaps -> if (engine == SlicerId.BAMBU) gaps.first() else gaps.joinToString(" and ") } }
          }
        }
    }

    fun ref(presetId: String?): PresetRef? = presetId?.let(::preset)?.let { PresetRef(it.id, it.name, it.latestVersion) }
    return ResolvedJob(
      jobId = job.id,
      name = job.name,
      printer = printer,
      recipe = recipe?.name,
      machine = ref(printer?.machinePreset(engine)),
      process = ref(printer?.let { recipe?.presets(engine)?.get(it.id) }),
      filaments = usedSlots.map { slot ->
        val material = materials[slot.id]
        ResolvedFilament(slot.id, material?.name, ref(printer?.let { material?.presets(engine)?.get(it.id) }))
      },
      engine = engine,
    )
  }
}
