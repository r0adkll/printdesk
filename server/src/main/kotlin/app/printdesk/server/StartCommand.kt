package app.printdesk.server

import app.printdesk.status.TrayPlace
import app.printdesk.status.wireNumber
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.slf4j.LoggerFactory

/**
 * Has a printer print a file that was put on it (D116): the one command Printdesk ever gives a printer.
 * The names and forms are those that Bambu Studio sends, as far as public sources have them; D116 lists those.
 */
class StartCommand(
  /** In the printer's top folder. */
  private val fileName: String,
  /** What the printer is to call the print: with its code, by which it is recognized from then on. */
  private val name: String,
  /** Where in the file the G-code is. */
  private val gcode: String,
  private val md5: String,
  /** Never used before, as a printer passes over a print with the id of its last. */
  val taskId: String,
  /** For each of the file's filaments, used or not, the tray it comes from. */
  private val trays: List<TrayPlace?>,
  private val levelBed: Boolean,
  private val timelapse: Boolean,
  /** The P2S has no such calibration. */
  private val calibratesVibration: Boolean,
) {
  val sequenceId: String get() = taskId

  /** What the printer is told of the filaments, as it is sent. It names neither the printer nor an address. */
  fun log(print: String, machine: String) {
    val sent = print()
    LOG.info("print {} is started on machine '{}' with use_ams {}, ams_mapping {}, ams_mapping2 {}", print, machine, sent["use_ams"], sent["ams_mapping"], sent["ams_mapping2"])
  }

  fun json(): String = buildJsonObject { put("print", print()) }.toString()

  private fun print(): JsonObject = buildJsonObject {
    put("sequence_id", sequenceId)
    put("command", COMMAND)
    put("param", gcode)
    put("url", "ftp://$fileName")
    put("file", fileName)
    put("md5", md5)
    put("subtask_name", name)
    for (key in listOf("project_id", "subtask_id", "task_id")) put(key, taskId)
    put("profile_id", "0")
    put("bed_type", "auto")
    put("timelapse", timelapse)
    // Older firmware goes by the yes or no, newer by the number beside it: 0 is no, 1 is yes, 2 is when it is due.
    put("bed_leveling", levelBed)
    put("auto_bed_leveling", if (levelBed) 1 else 0)
    put("flow_cali", false)
    put("extrude_cali_flag", 2)
    put("vibration_cali", calibratesVibration)
    put("layer_inspect", false)
    put("use_ams", trays.any { it?.unit != null })
    putJsonArray("ams_mapping") { trays.forEach { add(it?.wireNumber ?: -1) } }
    putJsonArray("ams_mapping2") {
      for (tray in trays) {
        addJsonObject {
          put("ams_id", tray?.unit ?: NONE)
          put("slot_id", if (tray == null) NONE else if (tray.unit == null) 0 else tray.position)
        }
      }
    }
  }

  companion object {
    const val COMMAND = "project_file"
    private val LOG = LoggerFactory.getLogger(StartCommand::class.java)
    private const val NONE = 255
  }
}
