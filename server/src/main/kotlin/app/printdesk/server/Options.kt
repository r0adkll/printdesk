package app.printdesk.server

import app.printdesk.model.Color
import app.printdesk.model.offered
import app.printdesk.model.Colorway
import app.printdesk.model.OptionKind
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.ProjectVersion
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import app.printdesk.model.ResolvedSlot
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveColorway
import app.printdesk.model.SaveOptions
import app.printdesk.server.db.PrintdeskDb
import java.util.UUID
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** The request is well-formed but does not make sense for this project. The message says why. */
class InvalidException(message: String) : Exception(message)

/** The thing cannot be deleted because something still depends on it. The message says what. */
class InUseException(message: String) : Exception(message)

/** Colors, a project's options, its colorways, and what a set of choices resolves to. */
class Options(
  private val db: PrintdeskDb,
  private val clock: () -> Long,
  private val settings: Settings,
  private val newId: () -> String = { UUID.randomUUID().toString() },
) {
  private val optionList = ListSerializer(ProjectOption.serializer())
  private val stringMap = MapSerializer(String.serializer(), String.serializer())

  // Colors

  fun colors(): List<Color> = db.optionsQueries.colors().executeAsList().map { Color(it.id, it.name, it.hex, it.material_id) }

  fun createColor(request: SaveColor): Color = saveColor(null, request)!!

  /** Creates a color, or with [id] changes one. Null when there is no color with that id. */
  fun saveColor(id: String?, request: SaveColor): Color? {
    if (id != null && db.optionsQueries.colorById(id).executeAsOneOrNull() == null) return null
    val name = request.name.trim()
    if (name.isEmpty()) throw InvalidException("a color needs a name")
    val hex = request.hex.trim().uppercase()
    if (!HEX.matches(hex)) throw InvalidException("'${request.hex}' is not a color like #1B1B1D")
    val material = request.materialId?.let { settings.material(it) ?: throw InvalidException("color '$name' names a material that does not exist") }
    // A name is taken only within its material: two makers can each sell a "Black".
    db.optionsQueries.colorByName(name).executeAsList().firstOrNull { it.id != id && it.material_id == request.materialId }?.let {
      throw InvalidException(if (material == null) "there is already a color named '$name'" else "${material.name} already has a color named '$name'")
    }
    val colorId = id ?: newId()
    if (id != null) {
      // Moved to another material, a color may drop out of what a slot offers.
      val after = colors().map { if (it.id == id) it.copy(materialId = request.materialId) else it }
      stranded(id, after)?.let { throw InUseException("'$name' cannot change material: $it") }
    }
    if (id == null) {
      db.optionsQueries.insertColor(colorId, name, hex, request.materialId, clock())
    } else {
      db.optionsQueries.updateColor(name, hex, request.materialId, colorId)
    }
    return Color(colorId, name, hex, request.materialId)
  }

  /**
   * Deletes a color nothing offers. False when there is no such color; refused, naming the first
   * project that uses it, while any project's options or colorways still do.
   */
  fun deleteColor(id: String): Boolean {
    val color = db.optionsQueries.colorById(id).executeAsOneOrNull() ?: return false
    fun projectName(projectId: String) = db.projectQueries.projectNameById(projectId).executeAsOneOrNull() ?: "a project"
    for (row in db.optionsQueries.allOptionDocuments().executeAsList()) {
      val option = Json.decodeFromString(optionList, row.document_json).firstOrNull { id in it.allowedColors } ?: continue
      throw InUseException("'${color.name}' is offered by '${option.name}' in ${projectName(row.project_id)}; take it out of that option first")
    }
    for (row in db.optionsQueries.allColorways().executeAsList()) {
      if (id in Json.decodeFromString(stringMap, row.choices_json).values) {
        throw InUseException("'${color.name}' is used by colorway '${row.name}' in ${projectName(row.project_id)}")
      }
    }
    stranded(id, colors().filter { it.id != id })?.let { throw InUseException("'${color.name}' $it") }
    db.optionsQueries.deleteColor(id)
    return true
  }

  /**
   * Why the color [id] is still needed, given the colors there would be [after] a change: it is
   * some slot's default, or a colorway's choice, and the slot would no longer offer it. Null when
   * nothing depends on it.
   */
  private fun stranded(id: String, after: List<Color>): String? {
    fun projectName(projectId: String) = db.projectQueries.projectNameById(projectId).executeAsOneOrNull() ?: "a project"
    for (row in db.optionsQueries.allOptionDocuments().executeAsList()) {
      val options = Json.decodeFromString(optionList, row.document_json).filter { it.kind == OptionKind.COLOR }
      val colorways = colorwaysOf(row.project_id)
      for (option in options) {
        if (option.offered(after).any { it.id == id }) continue
        if (option.defaultColor == id) return "is the default of '${option.name}' in ${projectName(row.project_id)}; choose another default first"
        colorways.firstOrNull { it.choices[option.name] == id }?.let { return "is used by colorway '${it.name}' in ${projectName(row.project_id)}" }
      }
    }
    return null
  }

  /** The slot that is printed in material [id], said for a person, or null when none is. */
  fun materialUse(id: String): String? {
    for (row in db.optionsQueries.allOptionDocuments().executeAsList()) {
      val option = Json.decodeFromString(optionList, row.document_json).firstOrNull { id in it.materials } ?: continue
      return "slot '${option.slot}' of ${db.projectQueries.projectNameById(row.project_id).executeAsOneOrNull() ?: "a project"}"
    }
    return null
  }

  // Options

  fun optionsOf(projectId: String): List<ProjectOption> =
    db.optionsQueries.optionsOf(projectId).executeAsOneOrNull()?.let { Json.decodeFromString(optionList, it) }.orEmpty()

  /** Replaces all of a project's options. Refused if it would leave a saved colorway meaningless. */
  fun saveOptions(project: Project, request: SaveOptions): List<ProjectOption> {
    val version = project.latest()
    val options = request.options.map { it.normalized() }
    validateOptions(options, version)
    for (colorway in colorwaysOf(project.id)) {
      try {
        validateChoices(colorway.choices, options, complete = true)
      } catch (e: InvalidException) {
        throw InvalidException("colorway '${colorway.name}' would no longer work: ${e.message}")
      }
    }
    db.optionsQueries.saveOptions(project.id, Json.encodeToString(optionList, options), clock())
    return options
  }

  private fun ProjectOption.normalized() = copy(
    name = name.trim(),
    slot = slot?.trim(),
    defaultChoice = defaultChoice?.trim(),
    choices = choices.map { choice -> choice.copy(name = choice.name.trim(), jobs = choice.jobs.map { it.trim() }) },
  )

  private fun validateOptions(options: List<ProjectOption>, version: ProjectVersion) {
    if (options.any { it.name.isEmpty() }) throw InvalidException("every option needs a name")
    options.duplicate { it.name.lowercase() }?.let { throw InvalidException("two options are both named '$it'") }

    val slotNames = version.slots.map { it.name }.toSet()
    val jobNames = version.jobs.map { it.name }.toSet()
    val colors = colors()
    val colorIds = colors.map { it.id }.toSet()
    val materialIds = settings.materials().map { it.id }.toSet()

    val colorOptions = options.filter { it.kind == OptionKind.COLOR }
    for (option in colorOptions) {
      val slot = option.slot ?: throw InvalidException("color option '${option.name}' does not say which slot it fills")
      if (slot !in slotNames) throw InvalidException("option '${option.name}' fills slot '$slot', which this project does not have")
      option.materials.duplicate { it }?.let { throw InvalidException("option '${option.name}' lists a material twice") }
      (option.materials - materialIds).firstOrNull()?.let { throw InvalidException("option '${option.name}' is printed in a material that does not exist ($it)") }
      option.allowedColors.duplicate { it }?.let { throw InvalidException("option '${option.name}' lists a color twice") }
      (option.allowedColors - colorIds).firstOrNull()?.let { throw InvalidException("option '${option.name}' offers a color that does not exist ($it)") }
      val offered = option.offered(colors).map { it.id }.toSet()
      if (offered.isEmpty()) {
        throw InvalidException(if (option.materials.isEmpty()) "option '${option.name}' offers no colors" else "option '${option.name}' offers no colors: its materials have none, or every one is left out")
      }
      val default = option.defaultColor ?: throw InvalidException("option '${option.name}' needs a default color")
      if (default !in offered) throw InvalidException("option '${option.name}' has a default that is not among its colors")
    }
    colorOptions.duplicate { it.slot!! }?.let { throw InvalidException("two options both fill slot '$it'") }

    val shapeOptions = options.filter { it.kind == OptionKind.SHAPE }
    for (option in shapeOptions) {
      if (option.choices.isEmpty()) throw InvalidException("option '${option.name}' has no choices")
      if (option.choices.any { it.name.isEmpty() }) throw InvalidException("every choice of '${option.name}' needs a name")
      option.choices.duplicate { it.name.lowercase() }?.let { throw InvalidException("option '${option.name}' has two choices named '$it'") }
      for (choice in option.choices) {
        (choice.jobs.toSet() - jobNames).firstOrNull()?.let {
          throw InvalidException("choice '${choice.name}' of '${option.name}' includes plate '$it', which this project does not have")
        }
      }
      val default = option.defaultChoice ?: throw InvalidException("option '${option.name}' needs a default choice")
      if (option.choices.none { it.name == default }) throw InvalidException("option '${option.name}' has a default that is not among its choices")
    }
    // A job governed by two shape options would have no clear answer to "is it included?".
    shapeOptions.flatMap { option -> option.choices.flatMap { it.jobs }.distinct().map { it to option.name } }
      .groupBy({ it.first }, { it.second }).entries.firstOrNull { it.value.size > 1 }
      ?.let { throw InvalidException("plate '${it.key}' is governed by two options: ${it.value.joinToString(" and ") { n -> "'$n'" }}") }
  }

  // Colorways

  fun colorwaysOf(projectId: String): List<Colorway> = db.optionsQueries.colorwaysOf(projectId).executeAsList()
    .map { Colorway(it.id, it.name, Json.decodeFromString(stringMap, it.choices_json)) }

  fun createColorway(project: Project, request: SaveColorway): Colorway {
    val name = checkColorway(project, request, exceptId = null)
    val id = newId()
    db.optionsQueries.insertColorway(id, project.id, name, Json.encodeToString(stringMap, request.choices), clock())
    return Colorway(id, name, request.choices)
  }

  /** Null when the project has no colorway with that id. */
  fun updateColorway(project: Project, id: String, request: SaveColorway): Colorway? {
    db.optionsQueries.colorwayById(id, project.id).executeAsOneOrNull() ?: return null
    val name = checkColorway(project, request, exceptId = id)
    db.optionsQueries.updateColorway(name, Json.encodeToString(stringMap, request.choices), id, project.id)
    return Colorway(id, name, request.choices)
  }

  fun deleteColorway(project: Project, id: String): Boolean {
    db.optionsQueries.colorwayById(id, project.id).executeAsOneOrNull() ?: return false
    db.optionsQueries.deleteColorway(id, project.id)
    return true
  }

  private fun checkColorway(project: Project, request: SaveColorway, exceptId: String?): String {
    val name = request.name.trim()
    if (name.isEmpty()) throw InvalidException("a colorway needs a name")
    if (colorwaysOf(project.id).any { it.id != exceptId && it.name.equals(name, ignoreCase = true) }) {
      throw InvalidException("this project already has a colorway named '$name'")
    }
    validateChoices(request.choices, optionsOf(project.id), complete = true)
    return name
  }

  /** Checks choices against options. With [complete], every option must be answered. */
  private fun validateChoices(choices: Map<String, String>, options: List<ProjectOption>, complete: Boolean) {
    val byName = options.associateBy { it.name }
    val colors = colors()
    for ((optionName, value) in choices) {
      val option = byName[optionName] ?: throw InvalidException("there is no option named '$optionName'")
      when (option.kind) {
        OptionKind.COLOR -> if (option.offered(colors).none { it.id == value }) throw InvalidException("'${option.name}' does not offer that color")
        OptionKind.SHAPE -> if (option.choices.none { it.name == value }) throw InvalidException("'${option.name}' has no choice '$value'")
      }
    }
    if (complete) {
      (byName.keys - choices.keys).firstOrNull()?.let { throw InvalidException("no choice was made for '$it'") }
    }
  }

  // Resolution

  /** What the given choices mean for the project's latest version. Defaults fill anything not chosen. */
  fun resolve(project: Project, request: ResolveRequest): Resolution {
    val version = project.latest()
    val options = optionsOf(project.id)
    val chosen = chosen(project, options, request)

    val problems = mutableListOf<String>()
    val jobNames = version.jobs.map { it.name }.toSet()
    val slotNames = version.slots.map { it.name }.toSet()

    // Jobs: everything no shape option governs, plus the jobs of each option's chosen alternative.
    val shapeOptions = options.filter { it.kind == OptionKind.SHAPE }
    val governed = shapeOptions.flatMap { option -> option.choices.flatMap { it.jobs } }.toSet()
    val included = (jobNames - governed).toMutableSet()
    for (option in shapeOptions) {
      val choice = option.choices.first { it.name == (chosen[option.name] ?: option.defaultChoice) }
      for (job in choice.jobs) {
        if (job in jobNames) included += job else problems += "'${option.name}: ${choice.name}' includes plate '$job', which this version does not have"
      }
    }
    val jobs = version.jobs.filter { it.name in included }

    // Slots: only those the included jobs print with.
    val colorsById = colors().associateBy { it.id }
    val colorBySlot = options.filter { it.kind == OptionKind.COLOR }.associate { option ->
      if (option.slot !in slotNames) problems += "option '${option.name}' fills slot '${option.slot}', which this version does not have"
      option.slot to colorsById[chosen[option.name] ?: option.defaultColor]
    }
    val usedSlotIds = jobs.flatMap { job -> job.parts.map { it.slotId } }.toSet()
    val slots = version.slots.filter { it.id in usedSlotIds }.map { slot ->
      val color = colorBySlot[slot.name]
      if (color == null) problems += "slot '${slot.name}' has no color: choose the material it is printed in"
      ResolvedSlot(slot.id, slot.name, color)
    }
    if (jobs.isEmpty()) problems += "these choices include no plates"

    request.engines.values.forEach(settings::requireEngine)
    val settingsProblems = mutableListOf<String>()
    val colorBySlotId = slots.associate { it.slotId to it.color }
    val resolvedJobs = jobs.map { job ->
      settings.resolveJob(project.id, job, version.slots, colorBySlotId, request.printers[job.name], request.engines[job.name], settingsProblems)
    }
    (request.printers.keys + request.engines.keys - jobNames).firstOrNull()?.let { throw InvalidException("this project has no plate named '$it'") }

    return Resolution(version.id, resolvedJobs, slots, problems, settingsProblems.distinct())
  }

  /** The colorway's choices and those made over it, without defaults. */
  private fun chosen(project: Project, options: List<ProjectOption>, request: ResolveRequest): Map<String, String> {
    val saved = request.colorway?.let { id ->
      colorwaysOf(project.id).firstOrNull { it.id == id } ?: throw InvalidException("this project has no such colorway")
    }
    return (saved?.choices.orEmpty() + request.choices).also { validateChoices(it, options, complete = false) }
  }

  /** What [request] comes to for every option, with defaults for those it leaves open. Means the same later, whatever the defaults and colorways are then. */
  fun everyChoice(project: Project, request: ResolveRequest): Map<String, String> {
    val options = optionsOf(project.id)
    val defaults = options.mapNotNull { option -> (option.defaultColor ?: option.defaultChoice)?.let { option.name to it } }.toMap()
    return defaults + chosen(project, options, request)
  }

  /**
   * Everything about the project's options and recipes that does not line up with its latest
   * version, whatever is chosen. Unlike [resolve], this looks at every choice, not just the defaults.
   */
  fun audit(project: Project): List<String> {
    val version = project.latest()
    val slotNames = version.slots.map { it.name }.toSet()
    val jobNames = version.jobs.map { it.name }.toSet()
    val options = optionsOf(project.id)
    val recipes = settings.jobRecipesOf(project.id)
    return buildList {
      for (option in options) {
        if (option.kind == OptionKind.COLOR && option.slot !in slotNames) {
          add("option '${option.name}' fills slot '${option.slot}', which this version does not have")
        }
        for (choice in option.choices) {
          for (job in choice.jobs - jobNames) add("'${option.name}: ${choice.name}' includes plate '$job', which this version does not have")
        }
      }
      val filled = options.filter { it.kind == OptionKind.COLOR }.map { it.slot }.toSet()
      for (slot in version.slots) if (slot.name !in filled) add("slot '${slot.name}' has no material")
      for (job in recipes.keys - jobNames) add("a recipe is assigned to plate '$job', which this version does not have")
      for (job in jobNames - recipes.keys) add("plate '$job' has no recipe")
      for (seam in project.seams) {
        val job = version.jobs.firstOrNull { it.name == seam.job }
        if (job == null || job.objects.none { it.name == seam.objectName && it.occurrence == seam.occurrence }) {
          add("a seam corner is chosen for object '${seam.objectName}' of plate '${seam.job}', which this version does not have")
        }
      }
    }
  }

  private fun Project.latest(): ProjectVersion = versions.last()

  private fun <T, K> List<T>.duplicate(key: (T) -> K): K? =
    groupingBy(key).eachCount().entries.firstOrNull { it.value > 1 }?.key

  private companion object {
    val HEX = Regex("#[0-9A-F]{6}")
  }
}
