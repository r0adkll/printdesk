package app.printdesk.presets

import java.io.File
import java.math.BigDecimal
import java.math.MathContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A cache of OrcaSlicer's that cannot be read, usually because a newer OrcaSlicer writes them another way. */
class OrcaCacheUnreadable(file: File, why: String, cause: Throwable? = null) :
  Exception("${file.name}, in which OrcaSlicer keeps its built-in presets, could not be read: $why. Printdesk may need an update for this version of OrcaSlicer.", cause)

/**
 * One vendor's built-in presets, from the `<vendor>.opc` that OrcaSlicer ships them in since 2.5
 * (D114). It has each preset as its JSON file had it: the preset's own settings and the name of the
 * one it inherits from. Here they become that JSON again, so that all else treats both alike.
 *
 * The form is OrcaSlicer's own and could change with any release. So everything that can be checked
 * is, and a file that is not exactly as expected is refused rather than half read.
 */
class OrcaPresetCache private constructor(val vendor: String, val version: String, val presets: Map<PresetKind, Map<String, JsonObject>>) {
  companion object {
    private const val MAGIC = 0x4F52435A
    private const val FORMAT = 2
    private const val HEADER_BYTES = 20

    fun read(file: File): OrcaPresetCache {
      val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
      if (bytes.limit() < HEADER_BYTES || bytes.getInt() != MAGIC) throw OrcaCacheUnreadable(file, "it is not a preset cache")
      val format = bytes.getInt()
      if (format != FORMAT) throw OrcaCacheUnreadable(file, "it is of form $format, and only $FORMAT is known")
      if (bytes.getLong() != (bytes.limit() - HEADER_BYTES).toLong()) throw OrcaCacheUnreadable(file, "it is not whole")
      val sum = bytes.getInt()
      if (CRC32().apply { update(bytes.array(), HEADER_BYTES, bytes.limit() - HEADER_BYTES) }.value.toInt() != sum) throw OrcaCacheUnreadable(file, "it is damaged")
      return try {
        Reader(bytes).cache()
      } catch (e: Exception) {
        throw OrcaCacheUnreadable(file, e.message ?: "it ends too soon", e)
      }
    }
  }

  private class Reader(private val bytes: ByteBuffer) {
    private lateinit var settingNames: List<String>
    private lateinit var types: List<Int>
    private lateinit var choiceNames: List<String>

    fun cache(): OrcaPresetCache {
      check(bytes.getInt() == FORMAT) { "its two form numbers differ" }
      val vendor = text()
      val version = text()
      settingNames = list { text() }
      types = list { short() }
      choiceNames = list { text() }
      check(settingNames.size == types.size) { "its settings and their types do not match" }
      repeat(size()) { text(); skipVendor() }
      val process = presets(PresetKind.PROCESS)
      val filament = presets(PresetKind.FILAMENT)
      val machine = presets(PresetKind.MACHINE)
      bytes.getLong()
      check(!bytes.hasRemaining()) { "there is more in it than expected" }
      return OrcaPresetCache(vendor, version, mapOf(PresetKind.PROCESS to process, PresetKind.FILAMENT to filament, PresetKind.MACHINE to machine))
    }

    /** What the vendor is and sells, which nothing here needs. */
    private fun skipVendor() {
      repeat(5) { text() }
      repeat(size()) {
        repeat(3) { text() }
        bytes.get()
        text()
        repeat(3) { list { text() } }
        repeat(9) { text() }
      }
      repeat(2) { list { text() } }
    }

    private fun presets(kind: PresetKind): Map<String, JsonObject> = buildMap {
      repeat(bytes.getInt()) {
        val name = text()
        text()
        val settings = LinkedHashMap<String, JsonElement>()
        repeat(bytes.getInt()) {
          val index = short()
          settings[settingNames[index]] = value(types[index])
        }
        val document = linkedMapOf<String, JsonElement>("type" to JsonPrimitive(kind.key), "name" to JsonPrimitive(name), "from" to JsonPrimitive("system"))
        fun note(key: String, value: String) { if (value.isNotEmpty()) document[key] = JsonPrimitive(value) }
        note("inherits", text())
        list { text() }.takeIf { it.isNotEmpty() }?.let { document["include"] = JsonArray(it.map(::JsonPrimitive)) }
        text()
        note("instantiation", text())
        note("setting_id", text())
        note("filament_id", text())
        list { text() }
        put(name, JsonObject(document + settings))
      }
    }

    /** A setting's value as its JSON file writes it: everything is text, and what there can be several of is a list. */
    private fun value(type: Int): JsonElement = when (type) {
      FLOAT -> JsonPrimitive(number())
      INT -> JsonPrimitive(bytes.getInt().toString())
      STRING -> JsonPrimitive(text())
      PERCENT -> JsonPrimitive("${number()}%")
      FLOAT_OR_PERCENT -> JsonPrimitive(numberOrPercent())
      POINT -> JsonPrimitive("${number()},${number()}")
      POINT3 -> JsonPrimitive("${number()},${number()},${number()}")
      BOOL -> JsonPrimitive(flag())
      ENUM -> JsonPrimitive(choices().single())
      LIST + FLOAT -> texts { number() }
      LIST + INT -> texts { whole() }
      LIST + STRING -> texts { text() }
      LIST + PERCENT -> texts { number().let { if (it == NIL) it else "$it%" } }
      LIST + FLOAT_OR_PERCENT -> texts { numberOrPercent() }
      LIST + POINT -> texts { "${number()}x${number()}" }
      LIST + BOOL -> texts { flag() }
      LIST + ENUM -> JsonArray(choices().map(::JsonPrimitive))
      LIST + POINTS -> texts { list { "${number()}x${number()}" }.joinToString(",") }
      LIST + INTS -> texts { list { whole() }.joinToString(",") }
      else -> error("it has a setting of a kind that is not known ($type)")
    }

    private fun texts(read: () -> String) = JsonArray(list(read).map(::JsonPrimitive))

    private fun whole() = bytes.getInt().let { if (it == Int.MAX_VALUE) NIL else it.toString() }

    private fun flag() = when (bytes.get().toInt() and 0xFF) { 0 -> "0"; 0xFF -> NIL; else -> "1" }

    private fun numberOrPercent(): String {
      val number = number()
      return if (bytes.get().toInt() != 0) "$number%" else number
    }

    /** Choices by name. One the writer had no name for has its number. */
    private fun choices(): List<String> = List(bytes.getInt()) {
      val index = short()
      if (index == 0) whole() else choiceNames[index]
    }

    /** With six digits, as the slicer writes numbers. */
    private fun number(): String {
      val value = bytes.getDouble()
      if (value.isNaN()) return NIL
      check(value.isFinite()) { "it has a number without end" }
      val rounded = BigDecimal(value).round(MathContext(6)).stripTrailingZeros()
      if (rounded.signum() == 0) return "0"
      val exponent = rounded.precision() - rounded.scale() - 1
      if (exponent in -4..5) return rounded.toPlainString()
      val digits = rounded.movePointLeft(exponent).stripTrailingZeros().toPlainString()
      return "${digits}e${if (exponent < 0) "-" else "+"}${kotlin.math.abs(exponent).toString().padStart(2, '0')}"
    }

    private fun short() = bytes.getShort().toInt() and 0xFFFF

    private fun size(): Int = bytes.getLong().also { check(it in 0..bytes.remaining()) { "it has a length that cannot be" } }.toInt()

    private fun text(): String = ByteArray(size()).also { bytes.get(it) }.decodeToString()

    private fun <T> list(read: () -> T): List<T> = List(size()) { read() }
  }
}

private const val NIL = "nil"
private const val LIST = 0x4000
private const val FLOAT = 1
private const val INT = 2
private const val STRING = 3
private const val PERCENT = 4
private const val FLOAT_OR_PERCENT = 5
private const val POINT = 6
private const val POINT3 = 7
private const val BOOL = 8
private const val ENUM = 9
private const val POINTS = 10
private const val INTS = 11
