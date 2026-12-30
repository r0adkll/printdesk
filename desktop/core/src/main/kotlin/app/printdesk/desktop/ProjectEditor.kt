package app.printdesk.desktop

import app.printdesk.model.Color
import app.printdesk.model.Colorway
import app.printdesk.model.Material
import app.printdesk.model.OptionKind
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.Recipe
import app.printdesk.model.SaveColorway
import app.printdesk.model.ShapeChoice
import app.printdesk.model.offered

/**
 * The part of the server that a project is set up through: what each slot is printed in, which
 * jobs are optional, the recipe for each job, and its colorways (D77). The real one speaks HTTP;
 * tests use a fake. Every change throws [ServerRefusal] with the server's reason when it is refused.
 */
interface ProjectEditor {
  fun project(id: String): Project
  /** Replaces all of the project's options. */
  fun saveOptions(projectId: String, options: List<ProjectOption>): Project
  /** Replaces which recipe each job prints with, by job name. */
  fun saveJobRecipes(projectId: String, jobs: Map<String, String>): Project
  /** Adds a colorway, or changes the one with [id]. */
  fun saveColorway(projectId: String, id: String?, colorway: SaveColorway): Colorway
  fun deleteColorway(projectId: String, id: String)
  fun colors(): List<Color>
  fun materials(): List<Material>
  fun recipes(): List<Recipe>
}

/** What a change asked for in the editor comes to: the options to save, or why it cannot be done. */
sealed interface OptionEdit {
  data class Save(val options: List<ProjectOption>) : OptionEdit
  data class Refuse(val why: String) : OptionEdit
}

/** The option that says which colors [slot] offers, if it has one yet. */
fun List<ProjectOption>.colorOf(slot: String): ProjectOption? = firstOrNull { it.kind == OptionKind.COLOR && it.slot == slot }

/**
 * Puts [next] in place of [slot]'s option, with a default that is still among what it offers and
 * no left-out colors of materials it no longer has. A slot left offering nothing has no option.
 */
private fun List<ProjectOption>.put(slot: String, next: ProjectOption, colors: List<Color>): OptionEdit {
  val current = colorOf(slot)
  val tidy = next.copy(excludedColors = next.excludedColors.filter { id -> colors.any { it.id == id && it.materialId in next.materials } })
  val still = tidy.offered(colors)
  if (still.isEmpty()) return OptionEdit.Save(filter { it != current })
  val fixed = tidy.copy(defaultColor = tidy.defaultColor?.takeIf { id -> still.any { it.id == id } } ?: still.first().id)
  return OptionEdit.Save(if (current == null) this + fixed else map { if (it == current) fixed else it })
}

/** Adds [material] to what [slot] is printed in, or takes it off (D76). */
fun List<ProjectOption>.toggleMaterial(slot: String, material: Material, colors: List<Color>): OptionEdit {
  val current = colorOf(slot)
  val has = current != null && material.id in current.materials
  if (!has && colors.none { it.materialId == material.id }) return OptionEdit.Refuse("${material.name} has no colors yet. Add some under Materials first.")
  val base = current ?: ProjectOption("$slot color", OptionKind.COLOR, slot = slot)
  return put(slot, base.copy(materials = if (has) base.materials - material.id else base.materials + material.id), colors)
}

/** Leaves [color] out of what [slot] offers, or lets it back in. */
fun List<ProjectOption>.toggleColor(slot: String, color: Color, colors: List<Color>): OptionEdit {
  val current = colorOf(slot) ?: return OptionEdit.Refuse("Choose a material for $slot first.")
  val offered = current.offered(colors)
  val isOffered = offered.any { it.id == color.id }
  if (isOffered && offered.size == 1) return OptionEdit.Refuse("A slot has to offer at least one color.")
  if (color.id in current.allowedColors) return put(slot, current.copy(allowedColors = current.allowedColors - color.id), colors)
  return put(slot, current.copy(excludedColors = if (isOffered) current.excludedColors + color.id else current.excludedColors - color.id), colors)
}

fun List<ProjectOption>.withDefault(slot: String, colorId: String): OptionEdit {
  val current = colorOf(slot) ?: return OptionEdit.Refuse("Choose a material for $slot first.")
  return OptionEdit.Save(map { if (it == current) current.copy(defaultColor = colorId) else it })
}

/** The choice between jobs that decides whether [job] prints, if there is one. */
fun List<ProjectOption>.deciding(job: String): ProjectOption? = firstOrNull { option -> option.kind == OptionKind.SHAPE && option.choices.any { job in it.jobs } }

/** True for a choice that only makes [job] optional: print it, or not. */
fun ProjectOption.onlyOptional(job: String) = choices.size == 2 && choices.any { it.jobs == listOf(job) } && choices.any { it.jobs.isEmpty() }

/** Makes [job] part of every run, or something a colorway can leave out. */
fun List<ProjectOption>.optional(job: String, optional: Boolean): OptionEdit {
  val deciding = deciding(job)
  return when {
    deciding != null && !deciding.onlyOptional(job) -> OptionEdit.Refuse("Whether $job prints is decided by the choice '${deciding.name}'.")
    optional && deciding == null ->
      OptionEdit.Save(this + ProjectOption(job, OptionKind.SHAPE, choices = listOf(ShapeChoice("With $job", listOf(job)), ShapeChoice("Without $job", emptyList())), defaultChoice = "With $job"))
    !optional && deciding != null -> OptionEdit.Save(this - deciding)
    else -> OptionEdit.Save(this)
  }
}
