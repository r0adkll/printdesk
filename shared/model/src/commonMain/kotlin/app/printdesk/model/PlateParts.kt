package app.printdesk.model

import kotlinx.serialization.Serializable

/**
 * One thing on a plate that a job can print or leave out (D125): a [JobObject], and so all that is moved
 * and printed as one, whatever it is made of. By name and number like a [JobSeam], as names outlive a version.
 */
@Serializable
data class PlatePart(
  val name: String,
  /** Which of the plate's objects of this name it is, from 1. */
  val occurrence: Int = 1,
  /** The id it has in the file of the job's version. Passed over in a request. */
  val objectId: String? = null,
)

/** What a print has of its plate, where that is not all of it. Neither list is ever empty, and both are in the file's order. */
@Serializable
data class PlateParts(val printed: List<PlatePart>, val leftOut: List<PlatePart>) {
  /** The name of one of them, with its number when another on the plate has the same. */
  fun title(part: PlatePart): String = title(part, printed + leftOut)

  /** Such as "Lid insert only", or "2 of 5 parts". */
  val words: String get() = printed.singleOrNull()?.let { "${title(it)} only" } ?: count

  /** All of it in a sentence or two, for where a mistake is still to be caught. */
  val about: String get() = "Prints ${printed.joinToString(", ", transform = ::title)}. Leaves out ${leftOut.joinToString(", ", transform = ::title)}."

  /** Such as "2 of 5 parts". */
  val count: String get() = "${printed.size} of ${printed.size + leftOut.size} parts"
}

val JobObject.asPart: PlatePart get() = PlatePart(name, occurrence, objectId)

/** The name of [part], with its number when another [among] them has the same. */
fun title(part: PlatePart, among: List<PlatePart>): String = if (among.count { it.name == part.name } > 1) "${part.name} (${part.occurrence})" else part.name

/** This plate with only what [parts] has printed, or all of it. */
fun Job.only(parts: PlateParts?): Job {
  if (parts == null) return this
  val ids = parts.printed.map { it.objectId }.toSet()
  return copy(parts = this.parts.filter { it.objectId in ids }, objects = objects.filter { it.objectId in ids })
}

/** A plate's name with what is printed of it, such as "Inserts · Lid insert only". */
fun plateWords(plate: String, parts: PlateParts?): String = if (parts == null) plate else "$plate · ${parts.words}"

/** The plate this is a print of, and what of it when that is not all. */
val JobPrint.plateWords: String get() = plateWords(plateName, parts)

/** What a print is called among the [quantity] of its plate, such as "Inserts 2 of 3 · Lid insert only". */
fun JobPrint.nameOf(quantity: Int): String = plateWords(if (quantity == 1) plateName else "$plateName $copy of $quantity", parts)

/** As [plateWords], for a file's name: [most] characters at most, and when there is no room for a part's name, how many there are. */
fun JobPrint.plateForFile(most: Int = 40): String {
  val parts = parts ?: return plateName
  return listOf("$plateName - ${parts.words}", "$plateName - ${parts.count}").firstOrNull { it.length <= most }
    ?: " - ${parts.count}".let { end -> plateName.take((most - end.length).coerceAtLeast(0)).trim() + end }
}
