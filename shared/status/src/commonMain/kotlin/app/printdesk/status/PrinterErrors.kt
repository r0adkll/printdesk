package app.printdesk.status

/**
 * The error in a report's `print_error`, or null for none. It is one number, which the printer's own
 * screen and Bambu's lists write as two groups of four hexadecimal digits.
 */
internal fun printerError(value: Long): PrinterError? {
  if (value <= 0 || value > 0xFFFFFFFFL) return null
  val digits = value.toString(16).uppercase().padStart(8, '0')
  val code = "${digits.take(4)}-${digits.drop(4)}"
  return PrinterError(code, MEANINGS[code])
}

internal val PrinterError.isCancelled: Boolean get() = code == "0300-400C" || code == "0500-400E"

/**
 * Those that stop a print most often, in words of our own after Bambu's public list. Anything else is
 * shown by its code alone, and the printer's screen says more.
 */
private val MEANINGS: Map<String, String> = buildMap {
  put("0300-400C", "The print was cancelled.")
  put("0500-400E", "The print was cancelled.")
  put("0300-8000", "The print was paused, for a reason the printer does not know.")
  put("0300-8001", "Someone paused the print.")
  put("0300-8013", "The sliced file asks for a pause here.")
  put("0300-8002", "The first layer looks faulty.")
  put("0C00-8001", "The first layer looks faulty.")
  put("0300-8003", "The print looks like spaghetti.")
  put("0300-8004", "The filament ran out.")
  put("0300-8005", "The front cover of the toolhead fell off.")
  put("0300-8006", "The build plate is missing or not in its place.")
  put("0300-8019", "The build plate is missing or not in its place.")
  put("0300-8007", "The power went out during the print. It may be possible to resume.")
  put("0300-8008", "The nozzle does not heat as it should.")
  put("0300-8009", "The bed does not heat as it should.")
  put("0300-800A", "Filament has piled up in the waste chute.")
  put("0C00-8005", "Filament has piled up in the waste chute.")
  put("0300-800D", "The extruder is not pushing out filament as it should.")
  put("0300-800F", "The door is open.")
  put("0300-8011", "The build plate is not the kind the file was sliced for.")
  put("0300-8014", "The nozzle is covered in filament, or the build plate is not in its place.")
  put("0300-8016", "The nozzle is clogged.")
  put("0300-4006", "The nozzle is clogged.")
  put("0300-8017", "There is something on the bed.")
  put("0300-4000", "The printer could not find its zero height.")
  put("0300-4002", "Bed leveling failed.")
  put("0500-4003", "The printer could not read the file.")
  put("0500-4004", "The printer was busy and did not take the print.")
  put("0500-4006", "The printer's storage is full.")
  put("0500-400B", "The printer could not download the file.")
  put("0500-4037", "The file was sliced for another model of printer.")
  put("0500-4038", "The file was sliced for another size of nozzle.")
  put("07FF-8011", "The filament on the external spool ran out.")
  // The second digit pair is the AMS unit. The same goes wrong in each.
  for (unit in 0..3) {
    val ams = "AMS ${unit + 1}"
    put("070$unit-8003", "$ams could not pull the filament out of the extruder.")
    put("070$unit-8004", "$ams could not pull the filament back. The spool may be stuck.")
    put("070$unit-8005", "$ams could not feed the filament.")
    put("070$unit-8006", "$ams could not feed the filament into the extruder. The spool may be tangled or stuck.")
    put("070$unit-8010", "The motor of $ams is overloaded. The spool may be tangled or stuck.")
    put("070$unit-8011", "The filament in $ams ran out.")
  }
}
