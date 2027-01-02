package app.printdesk.server

import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A printer that can be sent prints over the local network (D116): takes files ([ftp]), and when told
 * to print one looks at the command as a printer would, answers, and goes through the states of a print.
 * How it behaves is put together from public accounts of real ones, which D116 lists. A real one can differ.
 */
class SimulatedPrinter(private val serial: String = TEST_SERIAL) : AutoCloseable {
  /** Null is a printer that does not say. What it then does about a command is up to [onUnsigned]. */
  @Volatile var saysDeveloperMode: Boolean? = true
  @Volatile var onUnsigned = Unsigned.TAKES
  @Volatile var activity = "IDLE"
  @Volatile var hasCard: Boolean? = true
  @Volatile var nozzle = "0.4"
  /** As JSON, in the first AMS. */
  @Volatile var trays = listOf(tray(0, "PLA", "101010FF", "GFA00"), tray(1, "PETG", "FFFFFFFF", "GFG00"), """{"id":"2"}""", """{"id":"3"}""")
  /** Loses each file before it is told to print it. */
  @Volatile var losesFiles = false
  /** What it says it prints, and the id of that print. */
  @Volatile var name = ""
  @Volatile var task = "0"

  enum class Unsigned { TAKES, REFUSES, IGNORES, WARNS }

  /** The names of the prints it began. */
  val begun: MutableList<String> = Collections.synchronizedList(mutableListOf())
  /** Every command to print, as it was sent. */
  val commands: MutableList<JsonObject> = Collections.synchronizedList(mutableListOf())

  val ftp = FakeFtps(serial)
  val mqtt = FakePrinter(serial, takes = ::take)

  /** Leads the server's uploads here, whatever address and port they are for. */
  val files = object : PrinterFiles {
    private val real = FtpsPrinterFiles(authorities = TestCertificates.authorities)
    override suspend fun upload(target: PrinterTarget, name: String, file: File, sent: (Long) -> Unit) = real.upload(target.here(), name, file, sent)
    override suspend fun delete(target: PrinterTarget, name: String) = real.delete(target.here(), name)
    private fun PrinterTarget.here() = PrinterTarget("127.0.0.1", serial, accessCode, ftp.port, pinnedSha256).also { check(port == FtpsPrinterFiles.PORT) }
  }

  fun status(extra: String = "") = buildString {
    append("""{"print":{"command":"push_status","gcode_state":"$activity","mc_percent":0,"subtask_name":"$name","subtask_id":"$task","nozzle_diameter":"$nozzle","hms":[],"print_error":0,""")
    saysDeveloperMode?.let { append(""""fun":"${if (it) "4183" else "20004183"}",""") }
    hasCard?.let { append(""""sdcard":$it,""") }
    append(""""ams":{"ams":[{"id":"0","humidity":"4","temp":"21.5","tray":[${trays.joinToString(",")}]}]},"vt_tray":{"id":"254"}$extra}}""")
  }

  fun goTo(activity: String) {
    this.activity = activity
    mqtt.say(status())
  }

  private fun take(message: String): Boolean {
    val root = Json.parseToJsonElement(message).jsonObject
    if ("pushing" in root) {
      mqtt.sayLater(status())
      return true
    }
    val command = root.getValue("print").jsonObject
    commands += command
    val sequence = command.getValue("sequence_id")
    fun answer(result: String, reason: String) = mqtt.say("""{"print":{"command":"project_file","sequence_id":$sequence,"result":"$result","reason":"$reason"}}""")
    fun fault(code: Int) = mqtt.say(status(""","print_error":$code""").replace(""""print_error":0,""", ""))
    later {
      when (onUnsigned) {
        Unsigned.TAKES -> Unit
        Unsigned.REFUSES -> return@later answer("fail", "mqtt message verify failed")
        Unsigned.IGNORES -> return@later
        Unsigned.WARNS -> return@later mqtt.say(status().replace(""""hms":[]""", """"hms":[{"attr":83887360,"code":65543}]""").replace(""""fun":"4183",""", ""))
      }
      problemWith(command)?.let { return@later answer("fail", it) }
      if (activity in setOf("PREPARE", "RUNNING", "PAUSE")) return@later fault(0x05004004)
      val path = command.text("url").removePrefix("ftp://").trimStart('/')
      if (losesFiles) ftp.files.remove(path)
      val file = ftp.files[path] ?: return@later fault(0x05004002)
      val md5 = MessageDigest.getInstance("MD5").digest(file).joinToString("") { "%02x".format(it) }
      if (!md5.equals(command.text("md5"), ignoreCase = true)) return@later answer("fail", "md5 check failed")
      if (!file.holds(command.text("param"))) return@later fault(0x05004003)
      answer("success", "")
      name = command.text("subtask_name")
      task = command.text("task_id")
      begun += name
      goTo("PREPARE")
      Thread.sleep(30)
      goTo("RUNNING")
    }
    return true
  }

  /** What is wrong with the command itself, before anything is looked up. */
  private fun problemWith(command: JsonObject): String? {
    for (key in listOf("timelapse", "bed_leveling", "flow_cali", "vibration_cali", "layer_inspect", "use_ams")) {
      val value = command[key]?.jsonPrimitive
      if (value == null || value.isString || value.booleanOrNull == null) return "$key is not a yes or no"
    }
    for (key in listOf("auto_bed_leveling", "extrude_cali_flag")) {
      val value = command[key]?.jsonPrimitive
      if (value == null || value.isString || value.intOrNull !in 0..2) return "$key is not 0, 1 or 2"
    }
    val id = command.text("task_id").toLongOrNull()
    if (id == null || id !in 1..Int.MAX_VALUE || command.text("task_id") == task) return "no new task id"
    val flat = (command["ams_mapping"] as? JsonArray)?.map { it.jsonPrimitive.int } ?: return "no mapping"
    val pairs = (command["ams_mapping2"] as? JsonArray)?.map { it.jsonObject.getValue("ams_id").jsonPrimitive.int to it.jsonObject.getValue("slot_id").jsonPrimitive.int } ?: return "no second mapping"
    if (flat.size != pairs.size) return "the mappings differ"
    if (flat.zip(pairs).any { (number, pair) -> if (number < 0) pair.first != 255 else pair != number / 4 to number % 4 }) return "the mappings differ"
    if (command.getValue("use_ams").jsonPrimitive.boolean != flat.any { it >= 0 }) return "use_ams does not fit the mapping"
    return null
  }

  private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

  private fun ByteArray.holds(path: String) = ZipInputStream(inputStream()).use { zip -> generateSequence { zip.nextEntry }.any { it.name == path } }

  /** What it says must not be said from the thread that is reading what it is told. */
  private fun later(block: () -> Unit) {
    thread(isDaemon = true, name = "simulated-printer") { block() }
  }

  private fun FakePrinter.sayLater(text: String) = later { say(text) }

  override fun close() {
    ftp.close()
    mqtt.close()
  }

  companion object {
    fun tray(position: Int, type: String, color: String, id: String) = """{"id":"$position","tray_type":"$type","tray_color":"$color","tray_info_idx":"$id"}"""
  }
}
