package app.printdesk.server

import app.printdesk.server.db.Machine as Row
import app.printdesk.server.db.PrintdeskDb
import app.printdesk.status.Machine
import app.printdesk.status.MachineStatus
import app.printdesk.status.MachineTest
import app.printdesk.status.Machines as MachineList
import app.printdesk.status.SaveMachine
import app.printdesk.status.StatusProblem
import app.printdesk.status.TestMachine
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** A machine was not saved, because its status could not be read. */
class MachineNotReadException(val problem: StatusProblem, val test: MachineTest) : Exception("the machine was not read")

/** The stored access code is needed but cannot be decrypted. */
class CodeNeededException : Exception(CODE_NEEDED)

internal const val CODE_NEEDED =
  "The access code must be entered again: the server's PRINTDESK_SECRET_KEY has changed, or the stored code is damaged."
private const val CODE_MISSING = "a machine needs its access code"

/** The physical printers on the network (D96), and their status as the [watch] has it (D108). */
class Machines(
  private val db: PrintdeskDb,
  private val clock: () -> Long,
  private val source: PrinterStatusSource,
  private val secrets: Secrets,
  private val watch: MachineWatch,
  private val newId: () -> String = { UUID.randomUUID().toString() },
) {
  private val q get() = db.machineQueries

  /** Called once a machine was saved or deleted. */
  var changed: () -> Unit = {}

  @Volatile private var isWatching = false

  /** Connects to every machine and stays connected, from now on also to those added later. */
  fun startWatching() {
    isWatching = true
    watchAll()
  }

  @Synchronized
  private fun watchAll() {
    changed()
    if (isWatching) watch.reconcile(q.machines().executeAsList())
  }

  fun list() = MachineList(q.machines().executeAsList().map(::machine), secrets.problem)

  suspend fun test(request: TestMachine): MachineTest =
    read(
      PrinterTarget(
        cleanHost(request.host), cleanSerial(request.serial), cleanCode(request.code) ?: throw InvalidException(CODE_MISSING),
        acceptedSha256 = cleanFingerprint(request.acceptFingerprint),
      ),
    ).toTest()

  /**
   * Adds a machine, or changes the one with [id]; null when there is no such machine. A new
   * address, serial or access code is saved only once status has been read with it.
   */
  suspend fun save(id: String?, request: SaveMachine): Machine? {
    val old = id?.let { q.machineById(it).executeAsOneOrNull() ?: return null }
    secrets.requireKey()
    val name = request.name.trim()
    if (name.isEmpty()) throw InvalidException("a machine needs a name")
    val host = cleanHost(request.host)
    val serial = cleanSerial(request.serial)
    val newCode = request.code?.let(::cleanCode)
    val accepted = cleanFingerprint(request.acceptFingerprint)
    val machineId = id ?: newId()
    checkFits(machineId, name, request.printerId, serial)

    suspend fun save(): Machine? {
      val access = access(old, machineId, host, serial, newCode, accepted)
      return db.transactionWithResult {
        // Again, because connecting took a while.
        checkFits(machineId, name, request.printerId, serial)
        if (old == null) {
          q.insertMachine(machineId, name, request.printerId, host, serial, access.fingerprint, access.sealedCode, clock(), access.issuerVerified)
        } else {
          q.updateMachine(name, request.printerId, host, serial, access.fingerprint, access.sealedCode, access.issuerVerified, machineId)
        }
        q.machineById(machineId).executeAsOneOrNull()?.let(::machine)
      }.also { watchAll() }
    }
    // From before it is tried until it is saved, so that the watch does not come back with what is being replaced.
    return if (newCode == null && old?.host == host) save() else watch.withoutWatching(serial) { save() }
  }

  private suspend fun access(old: Row?, id: String, host: String, serial: String, newCode: String?, accepted: String?): Access {
    if (newCode == null) return keptAccess(old, host, serial)
    val certificate = certificateSeen(PrinterTarget(host, serial, newCode, acceptedSha256 = accepted))
    return Access(certificate.sha256, secrets.seal(newCode, id), if (certificate.isIssuerKnown == true) 1 else 0)
  }

  fun delete(id: String): Boolean {
    q.machineById(id).executeAsOneOrNull() ?: return false
    q.deleteMachine(id)
    watchAll()
    return true
  }

  /** Null when there is no such machine. */
  suspend fun status(id: String): MachineStatus? {
    val row = q.machineById(id).executeAsOneOrNull() ?: return null
    secrets.requireKey()
    return watch.status(row)
  }

  /** Of every machine of a printer, as the watch has it; null when there is no such printer. */
  suspend fun statusOfPrinter(printerId: String): List<MachineStatus>? {
    db.settingsQueries.printerById(printerId).executeAsOneOrNull() ?: return null
    val rows = q.machinesOfPrinter(printerId).executeAsList()
    // Someone with no machines has no use for the key, so is not told to set one.
    if (rows.isNotEmpty()) secrets.requireKey()
    return coroutineScope { rows.map { async { watch.status(it) } }.awaitAll() }
  }

  private suspend fun read(target: PrinterTarget): StatusReading =
    watch.steppingAside(target.serial) { source.read(target, LISTEN_FOR, untilFull = true) }

  /** The certificate of a machine whose status was read; anything less is refused. */
  private suspend fun certificateSeen(target: PrinterTarget): PresentedCertificate {
    val reading = read(target)
    reading.problem?.let { throw MachineNotReadException(it, reading.toTest()) }
    return checkNotNull(reading.certificate) { "status was read without a certificate" }
  }

  private class Access(val fingerprint: String, val sealedCode: String, val issuerVerified: Long?)

  /**
   * For a change that brings no access code. At a new address the stored code is given only to the
   * certificate it was given to before; trusting another takes a person entering the code.
   */
  private suspend fun keptAccess(old: Row?, host: String, serial: String): Access {
    if (old == null) throw InvalidException(CODE_MISSING)
    if (old.serial != serial) throw InvalidException("another serial is another machine, so its access code is needed too")
    if (old.host != host) {
      val code = secrets.open(old.sealed_code, old.id) ?: throw CodeNeededException()
      certificateSeen(PrinterTarget(host, serial, code, pinnedSha256 = old.fingerprint))
    }
    return Access(old.fingerprint, old.sealed_code, old.issuer_verified)
  }

  private fun checkFits(id: String, name: String, printerId: String, serial: String) {
    db.settingsQueries.printerById(printerId).executeAsOneOrNull() ?: throw InvalidException("machine '$name' is of a printer that does not exist")
    q.machineByName(name).executeAsOneOrNull()?.takeIf { it.id != id }?.let { throw InvalidException("there is already a machine named '$name'") }
    q.machineBySerial(serial).executeAsOneOrNull()?.takeIf { it.id != id }
      ?.let { throw InvalidException("the machine with that serial is already here, as '${it.name}'") }
  }

  private fun machine(row: Row) = Machine(
    id = row.id,
    name = row.name,
    printerId = row.printer_id,
    host = row.host,
    serial = row.serial,
    fingerprint = row.fingerprint,
    // Without a key it cannot be told, and the missing key is the thing to say.
    hasCode = secrets.problem != null || secrets.open(row.sealed_code, row.id) != null,
    issuerVerified = row.issuer_verified?.let { it != 0L },
    lanSend = row.lan_send != 0L,
    camera = row.camera != 0L,
  )

  private fun StatusReading.toTest() = MachineTest(
    reachable = isPortOpen,
    secure = tlsVersion != null,
    certificateMatches = certificate?.isForSerial,
    fingerprint = certificate?.sha256,
    signedIn = isSignedIn,
    fullReport = hasFullReport,
    state = state,
    problem = problem,
    issuer = certificate?.issuer,
    issuerVerified = certificate?.isIssuerKnown,
    certificateCount = certificate?.sentCount,
  )

  // What was typed is not repeated back in these: it could be an access code in the wrong box.

  private fun cleanHost(text: String) = text.trim().takeIf(HOST::matches)
    ?: throw InvalidException("a machine needs an address or a name on the network, without a port")

  /** Upper case as printers have it, since it is compared exactly with the certificate. */
  private fun cleanSerial(text: String) = text.trim().uppercase().takeIf(PrinterTarget::isSerial)
    ?: throw InvalidException("a serial number has only letters and digits")

  private fun cleanFingerprint(text: String?): String? = text?.let {
    PrinterTarget.sha256(it) ?: throw InvalidException("the fingerprint to accept is not a SHA-256")
  }

  private fun cleanCode(text: String): String? = text.trim().ifEmpty { null }

  private companion object {
    /** How long to wait for a full report. */
    val LISTEN_FOR = 8.seconds

    /** Names, IPv4 and IPv6. */
    val HOST = Regex("[A-Za-z0-9._-]{1,253}|[0-9A-Fa-f.]*(:[0-9A-Fa-f.]*){2,8}")
  }
}
