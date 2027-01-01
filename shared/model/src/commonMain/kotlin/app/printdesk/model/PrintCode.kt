package app.printdesk.model

private val CODE = Regex("PD-[2-9A-HJKMNP-Z]{6}-[1-9][0-9]{0,4}", RegexOption.IGNORE_CASE)

/**
 * The code of a print, such as `PD-7KX2MQ-3`, in the name of a file or of what a machine says it is
 * printing; null when there is none. It counts only when whole, so `PD-7KX2MQ-12` is not taken for
 * `PD-7KX2MQ-1`. Of several the last one counts, since that is where it is put. Always in capitals.
 */
fun printCodeIn(name: String): String? = CODE.findAll(name)
  .filter { found -> !name.isPartOfWord(found.range.first - 1) && !name.isPartOfWord(found.range.last + 1) }
  .lastOrNull()?.value?.uppercase()

private fun String.isPartOfWord(at: Int) = getOrNull(at)?.isLetterOrDigit() == true
