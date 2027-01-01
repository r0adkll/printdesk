package app.printdesk.server

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Takes what identifies a printer, its spools, its owner or its network out of a report message. */
class ReportRedactor(private val target: PrinterTarget) {
  private val host = Regex("(?<![0-9A-Za-z])${Regex.escape(target.host)}(?![0-9A-Za-z])", RegexOption.IGNORE_CASE)

  /** One line of JSON, or null for a message that is not JSON and so cannot be cleaned with any confidence. */
  fun redact(message: String): String? = try {
    redact(Json.parseToJsonElement(message)).toString()
  } catch (_: SerializationException) {
    null
  }

  private fun redact(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(element.entries.associate { (key, value) -> withoutSerial(key) to redactField(key, value) })
    is JsonArray -> JsonArray(element.map(::redact))
    JsonNull -> element
    is JsonPrimitive -> if (element.isString) JsonPrimitive(clean(element.content)) else redactNumber(element)
  }

  private fun redactField(key: String, value: JsonElement): JsonElement {
    if (value !is JsonPrimitive || value is JsonNull) return redact(value)
    val name = key.lowercase()
    return when {
      // All zeros means "no tag", which is worth keeping and identifies nothing.
      value.content.all { it == '0' } -> value
      name in TAG_KEYS -> JsonPrimitive("F".repeat(value.content.length))
      SERIAL_KEY.containsMatchIn(name) -> JsonPrimitive(PLACEHOLDER_SERIAL)
      name in ADDRESS_KEYS -> if (value.isString) JsonPrimitive(PLACEHOLDER_ADDRESS) else JsonPrimitive(0)
      PRIVATE_KEY.containsMatchIn(name) -> JsonPrimitive("redacted")
      else -> redact(value)
    }
  }

  private fun redactNumber(value: JsonPrimitive): JsonPrimitive =
    if (value.content == target.serial || value.content == target.accessCode) JsonPrimitive(0) else value

  private fun withoutSerial(text: String) = text.replace(target.serial, PLACEHOLDER_SERIAL, ignoreCase = true)

  /** Text on its own, such as a file name. */
  fun clean(text: String): String = withoutSerial(text)
    .replace(target.accessCode, PLACEHOLDER_CODE)
    .replace(host, PLACEHOLDER_ADDRESS)
    .replace(IPV4, PLACEHOLDER_ADDRESS)
    .replace(COLON_ADDRESS, "00:00:00:00:00:00")

  companion object {
    const val PLACEHOLDER_SERIAL = "01P00A000000000"
    const val PLACEHOLDER_ADDRESS = "192.0.2.10"
    const val PLACEHOLDER_CODE = "12345678"

    private val TAG_KEYS = setOf("tag_uid", "tray_uuid")
    private val ADDRESS_KEYS = setOf("ip", "ipv4", "ipv6", "ip_addr", "ip_address", "gateway", "gw", "dns")
    private val SERIAL_KEY = Regex("(^|_)sn($|_)|serial|^(dev|device|chip)_id$")
    private val PRIVATE_KEY = Regex("ssid|password|passwd|token|secret|access_code|^(user|uid|user_id|user_name|username|nickname)$")

    // No leading zeros, so that firmware versions such as 01.07.00.00 are left alone.
    private const val OCTET = "(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])"
    private val IPV4 = Regex("(?<![0-9.])$OCTET(\\.$OCTET){3}(?![0-9.])")

    // Hardware addresses and IPv6. A time of day has too few colons to match.
    private val COLON_ADDRESS = Regex("(?<![0-9A-Za-z:])[0-9A-Fa-f]{0,4}(:[0-9A-Fa-f]{0,4}){3,7}(?![0-9A-Za-z:])")
  }
}
