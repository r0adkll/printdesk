package app.printdesk.server

import app.printdesk.status.PrinterState
import app.printdesk.status.ReportKind
import app.printdesk.status.StatusProblem
import app.printdesk.status.Tray
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val USAGE =
  "usage: printdesk printer-probe --host <address or name> --serial <serial> [--seconds 20] [--save <file>] [--accept-fingerprint <sha256>]"

private const val CODE_VARIABLE = "PRINTDESK_PRINTER_CODE"

/**
 * Finds out, step by step, whether a printer lets its status be read, and prints what it said.
 * The access code is never an argument, because other programs on the machine can see those.
 */
class PrinterProbe(
  private val source: PrinterStatusSource,
  private val env: Map<String, String>,
  /** Asks without showing what is typed; null when there is no console to ask on. */
  private val askForCode: (() -> CharArray?)?,
  private val out: (String) -> Unit,
  private val err: (String) -> Unit,
  private val port: Int = 8883,
) {

  /** The exit code: 0 when a state was read, 1 when not, 2 when it was not started. */
  suspend fun run(args: List<String>): Int {
    val options = try {
      parse(args)
    } catch (e: UsageException) {
      err(e.message)
      err(USAGE)
      return 2
    }
    val code = env[CODE_VARIABLE]?.trim()?.ifEmpty { null } ?: askForCode?.invoke()?.concatToString()?.trim()?.ifEmpty { null }
    if (code == null) {
      err(
        "The printer's access code is needed. Run this in a terminal to be asked for it (with 'podman exec', add -it), " +
          "or put it in the environment variable $CODE_VARIABLE. It is not taken as an argument, because other " +
          "programs can see those.",
      )
      return 2
    }

    out("Probing ${options.host} (serial ${options.serial}), listening for ${options.listenFor}. Nothing on the printer is changed.")
    out("")
    val target = PrinterTarget(options.host, options.serial, code, port, acceptedSha256 = options.accepted)
    val reading = source.read(target, options.listenFor, untilFull = false)
    describe(reading, options.listenFor).forEach { out(it.printable()) }
    val isSaved = options.save?.let { save(it, reading, target) } ?: true
    return if (reading.problem == null && isSaved) 0 else 1
  }

  private class Options(val host: String, val serial: String, val listenFor: Duration, val save: File?, val accepted: String?)

  private class UsageException(override val message: String) : Exception(message)

  private fun parse(args: List<String>): Options {
    val values = mutableMapOf<String, String>()
    val rest = args.iterator()
    while (rest.hasNext()) {
      val name = rest.next()
      // What was typed is not repeated back: it could be an access code.
      if (name !in setOf("--host", "--serial", "--seconds", "--save", "--accept-fingerprint")) throw UsageException("There is an argument this command does not know.")
      if (!rest.hasNext()) throw UsageException("$name needs a value.")
      values[name] = rest.next()
    }
    val host = values["--host"]?.trim()?.ifEmpty { null } ?: throw UsageException("--host is missing.")
    val serial = values["--serial"]?.trim()?.ifEmpty { null } ?: throw UsageException("--serial is missing.")
    if (!PrinterTarget.isSerial(serial)) throw UsageException("A serial number has only letters and digits.")
    val seconds = values["--seconds"]?.let { text ->
      text.toIntOrNull()?.takeIf { it in 1..600 } ?: throw UsageException("--seconds must be a whole number from 1 to 600.")
    } ?: 20
    val save = values["--save"]?.let(::File)
    if (save != null && save.exists()) throw UsageException("$save already exists; name a new file.")
    if (save != null && save.absoluteFile.parentFile?.isDirectory != true) throw UsageException("There is no folder to put $save in.")
    val accepted = values["--accept-fingerprint"]?.let {
      PrinterTarget.sha256(it) ?: throw UsageException("--accept-fingerprint must be a SHA-256: 64 digits from 0 to f.")
    }
    return Options(host, serial, seconds.seconds, save, accepted)
  }

  private fun describe(reading: StatusReading, listenFor: Duration): List<String> = buildList {
    line("Port $port", if (reading.isPortOpen) "open" else "not reachable")
    if (reading.isPortOpen) {
      line("TLS", reading.tlsVersion?.let { "$it (only 1.2 is offered; no server name is sent)" } ?: "not established")
      reading.certificate?.let { certificate ->
        line("Certificate", "${certificate.commonName ?: "no name"} (${if (certificate.isForSerial) "matches" else "DOES NOT MATCH"} the serial)")
        line("  Presented", if (certificate.sentCount == 1) "1 certificate" else "${certificate.sentCount} certificates")
        line("  Issuer", certificate.issuer)
        certificate.isIssuerKnown?.let { isKnown ->
          val accepted = if (reading.tlsVersion != null) ", and accepted by its fingerprint" else ""
          line("  Authority", if (isKnown) "a known Bambu Lab authority" else "NOT KNOWN to this version of Printdesk$accepted")
        }
        line("  Valid", "${certificate.validFrom} to ${certificate.validUntil}")
        line("  SHA-256", certificate.sha256)
      }
    }
    if (reading.tlsVersion != null) line("Sign-in", if (reading.isSignedIn) "accepted" else "not accepted")
    if (reading.isSignedIn) {
      line("Full state", requestOutcome(reading))
      line("Reports", reportCount(reading, listenFor))
    }
    reading.problem?.let {
      add("")
      add("Result: status could not be read. ${it.message}")
      if (it.kind == StatusProblem.Kind.UNKNOWN_ISSUER) {
        add(
          "It may be a newer model, or something else pretending to be the printer. If you are sure it is the printer, " +
            "run this again with --accept-fingerprint and the SHA-256 above. The access code is then sent to it.",
        )
      }
    }
    reading.state?.let {
      add("")
      add("Result: status can be read. The printer says:")
      addAll(describe(it))
    }
  }

  private fun MutableList<String>.line(label: String, value: String) {
    add("$label:".padEnd(LABEL_WIDTH) + value)
  }

  private fun requestOutcome(reading: StatusReading) = when (reading.fullStateRequest) {
    FullStateRequest.NOT_SENT -> "not asked for"
    FullStateRequest.CONNECTION_CLOSED ->
      "asked for (pushall), and the printer closed the connection; connected again only to listen"
    FullStateRequest.SENT ->
      if (reading.hasFullReport) {
        "asked for (pushall), and a full report arrived"
      } else {
        "asked for (pushall); the connection stayed open, but no full report arrived"
      }
  }

  private fun reportCount(reading: StatusReading, listenFor: Duration): String {
    val status = reading.reports.filter { it.kind == ReportKind.FULL || it.kind == ReportKind.PARTIAL }
    val other = reading.reports.size - status.size
    val first = status.firstOrNull()?.let { if (it.kind == ReportKind.FULL) "; the first looked full" else "; the first looked partial" }
    return "${status.size} within $listenFor${first.orEmpty()}" + if (other > 0) " ($other other messages)" else ""
  }

  private fun describe(state: PrinterState): List<String> = buildList {
    line("  State", state.activityName ?: "not given")
    state.jobName?.let { line("  Job", it) }
    state.progressPercent?.let { line("  Progress", "$it%" + state.remainingMinutes?.let { left -> ", $left min left" }.orEmpty()) }
    state.layer?.let { line("  Layer", "$it" + state.totalLayers?.let { total -> " of $total" }.orEmpty()) }
    if (state.nozzles.isEmpty()) line("  Nozzle", "not given")
    for (nozzle in state.nozzles) {
      line("  Nozzle ${nozzle.id}", listOfNotNull(nozzle.diameterMm?.let { "$it mm" }, nozzle.type).joinToString(", ").ifEmpty { "not given" })
    }
    if (state.amsUnits.isEmpty()) line("  AMS", "none reported")
    for (unit in state.amsUnits) {
      val air = listOfNotNull(
        unit.humidity?.let { "humidity $it" },
        unit.temperatureCelsius?.let { String.format(Locale.ROOT, "%.1f °C", it) },
      )
      line("  AMS ${unit.id}", air.joinToString(", "))
      for (tray in unit.trays) line("    Tray ${tray.position}", describe(tray))
    }
    if (state.externalSpools.isEmpty()) line("  External", "none reported")
    for (spool in state.externalSpools) line("  External ${spool.position}", describe(spool))
  }.map(String::trimEnd)

  private fun describe(tray: Tray): String =
    if (tray.isEmpty) {
      "empty"
    } else {
      listOf(
        listOfNotNull(tray.materialType ?: "unknown material", tray.subBrand?.let { "($it)" }).joinToString(" "),
        tray.colorHex ?: "no color",
        tray.filamentId?.let { "filament $it" } ?: "no filament id",
        tray.remainingPercent?.let { "$it% left" } ?: "remaining unknown",
      ).joinToString(", ")
    }

  private fun save(file: File, reading: StatusReading, target: PrinterTarget): Boolean {
    val redactor = ReportRedactor(target)
    val lines = reading.reports.mapNotNull { redactor.redact(it.text) }
    val skipped = reading.reports.size - lines.size
    out("")
    if (lines.isEmpty()) {
      out("Nothing was saved: no messages arrived that could be.")
      return true
    }
    try {
      file.writeText(lines.joinToString("") { it + "\n" })
    } catch (e: IOException) {
      err("The messages could not be saved: ${e.message}")
      return false
    }
    out("${lines.size} messages saved to $file." + if (skipped > 0) " $skipped could not be read, and were left out." else "")
    out(
      "Serial numbers, spool tags, network addresses and the like were replaced in it. Names of print jobs were not. " +
        "Look it over before sharing it.",
    )
    return true
  }

  private companion object {
    const val LABEL_WIDTH = 17
  }
}

/** What a printer sends is not trusted to be harmless to a terminal. */
private fun String.printable() = map { if (it.isISOControl()) '?' else it }.joinToString("")
