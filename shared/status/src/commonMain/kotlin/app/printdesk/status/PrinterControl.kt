package app.printdesk.status

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What a printer says, beside its [PrinterState], that matters for having it print something (D116). Null where it says nothing. */
data class PrinterControl(
  /**
   * Whether it takes commands that are not signed by Bambu Lab's own software, which it does in
   * Developer Mode. Many printers do not say, and then only trying tells.
   */
  val acceptsCommands: Boolean? = null,
  /** Whether a card or stick is in it. */
  val hasStorage: Boolean? = null,
  /** The id of the print it has, as whoever sent that gave it. */
  val taskId: String? = null,
  /** The fault it shows, as the eight digits people look up, such as `0500-4004`. Null for none. */
  val fault: String? = null,
)

/** The printer's answer to one command. */
data class CommandAnswer(val command: String, val sequenceId: String?, val isAccepted: Boolean, val reason: String?)

/** Null when [report], what was under `print` in a message, is no answer to a command, or does not say how it went. */
internal fun readAnswer(report: JsonObject): CommandAnswer? {
  val result = report.text("result") ?: return null
  return CommandAnswer(report.text("command") ?: return null, report.text("sequence_id"), result.equals("success", ignoreCase = true), report.text("reason"))
}

internal fun readControl(print: JsonObject) = PrinterControl(
  acceptsCommands = acceptsCommands(print),
  hasStorage = print.text("sdcard")?.let { text -> text.toBooleanStrictOrNull() ?: ("HAS_" in text.uppercase()) },
  taskId = print.text("subtask_id")?.takeIf { it != "0" },
  fault = print.text("print_error")?.toLongOrNull()?.takeIf { it > 0 }?.let { it.toString(16).uppercase().padStart(8, '0').chunked(4).joinToString("-") },
)

/** Three signs, each on its own firmware. That it has refused a command outweighs the others. */
private fun acceptsCommands(print: JsonObject): Boolean? {
  val hasRefused = (print["hms"] as? JsonArray).orEmpty().any { item -> (item as? JsonObject)?.let { it.isNumber("attr", REFUSED_ATTR) && it.isNumber("code", REFUSED_CODE) } == true }
  if (hasRefused) return false
  print.text("fun")?.toLongOrNull(16)?.let { return it and SIGNATURE_REQUIRED == 0L }
  val flags = print.text("flag3")?.toLongOrNull() ?: return null
  return when {
    flags and AUTHORIZATION_ON != 0L -> false
    flags and AUTHORIZATION_KNOWN != 0L -> true
    else -> null
  }
}

private const val SIGNATURE_REQUIRED = 0x20000000L
private const val AUTHORIZATION_ON = 0x10L
private const val AUTHORIZATION_KNOWN = 0x10000L

/** HMS 0500-0500-0001-0007: "MQTT Command verification failed". */
private const val REFUSED_ATTR = 0x05000500L
private const val REFUSED_CODE = 0x00010007L

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

/** As a number, or as a text that holds it in either base. */
private fun JsonObject.isNumber(key: String, number: Long) = text(key)?.let { it.toLongOrNull() == number || it.removePrefix("0x").toLongOrNull(16) == number } == true
