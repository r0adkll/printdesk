package app.printdesk.server

import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.PlateCopies
import app.printdesk.model.PrintSlice
import app.printdesk.model.ReportSlice
import app.printdesk.model.SavePrinter
import app.printdesk.status.CameraKind
import app.printdesk.status.SaveMachine
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.runBlocking

/** A machine of the simulation: a made-up address, a printer that says how it is, and a camera. */
private class SimulatedMachine(val name: String, val printerId: String, number: Int, report: String, val cameraOn: Boolean, val frames: FakeFrameCamera? = null, val video: FakeVideoCamera? = null) {
  val host = "192.0.2.${10 + number}"
  val serial = "01P00A00000000$number"
  val printer = FakePrinter(serial, onRequest = listOf(report))
}

/**
 * A whole server with simulated machines and cameras, on this machine only, for the browser's tests
 * and for looking at the apps without a printer. Takes the settings a real one does. Everything it
 * shows is drawn or made up. `web/e2e/serve.mjs` starts it.
 */
fun main() {
  val config = Config.fromEnv()
  fun closedPort() = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
  val machines = mutableListOf<SimulatedMachine>()
  val printers = object : PrinterStatusSource {
    private val real = MqttPrinterStatus(authorities = TestCertificates.authorities)
    override suspend fun read(target: PrinterTarget, listenFor: kotlin.time.Duration, untilFull: Boolean) = real.read(target.here(), listenFor, untilFull)
    override suspend fun follow(target: PrinterTarget, fullWithin: kotlin.time.Duration, heard: suspend (Heard) -> Unit) = real.follow(target.here(), fullWithin, heard)
    private fun PrinterTarget.here() = PrinterTarget("127.0.0.1", serial, accessCode, machines.single { it.host == host }.printer.port, pinnedSha256, acceptedSha256)
  }
  val cameras = object : CameraSource {
    override suspend fun watch(target: PrinterTarget, kind: CameraKind, seen: (CameraPart) -> Unit): CameraProblem {
      val machine = machines.single { it.host == target.host }
      return HereOnly(PrinterCameras(authorities = TestCertificates.authorities, framesPort = machine.frames?.port ?: closedPort(), videoPort = machine.video?.port ?: closedPort())).watch(target, kind, seen)
    }
  }
  val graph = ServerGraph(config, printerStatus = printers, printerFiles = NoPrinterFiles, cameraSource = cameras, cameraTiming = CameraTiming(retryBusy = kotlin.time.Duration.parse("2s")))
  Runtime.getRuntime().addShutdownHook(Thread(graph::close))

  runBlocking {
    val p1s = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
    val p2s = graph.settings.savePrinter(null, SavePrinter("P2S", "Bambu Lab P2S"))!!
    val job = graph.printJobs.create(CreatePrintJob(graph.plainProject("Pocket Case"), "Shelf order", 2, listOf(PlateCopies("Case", listOf(CopiesOn(2, printerId = p1s.id))))))
    for ((at, print) in job.prints.withIndex()) graph.printJobs.reportSlice(job.id, print.id, ReportSlice(p1s.id, PrintSlice(10_800, 64.0, listOf(64.0), "$at".repeat(64), "Study Mac")))
    val printing = FULL_REPORT.replace("\"Pocket Case\"", "\"Pocket Case ${job.prints.first().code}\"")
    val idle = FULL_REPORT.replace("\"RUNNING\"", "\"IDLE\"").replace("\"Pocket Case\"", "\"\"")

    machines += SimulatedMachine("Heron", p1s.id, 1, printing, cameraOn = false, FakeFrameCamera("01P00A000000001", every = 250))
    machines += SimulatedMachine("Wren", p1s.id, 2, idle, cameraOn = true, FakeFrameCamera("01P00A000000002", every = 250).also { it.isTaken = true })
    machines += SimulatedMachine("Finch", p1s.id, 3, idle, cameraOn = true)
    // As an X1 is said to do, it ends each connection after a while.
    machines += SimulatedMachine("Robin", p2s.id, 4, idle, cameraOn = false, video = FakeVideoCamera("01P00A000000004").also { it.endsAfter = 20 * DrawnVideo.PER_SECOND })
    machines += SimulatedMachine("Plover", p2s.id, 5, idle.withLiveviewOff(), cameraOn = true)
    for (each in machines) {
      val saved = graph.machines.save(null, SaveMachine(each.name, each.printerId, each.host, each.serial, TEST_CODE))!!
      if (each.cameraOn) graph.cameras.switch(saved.id, true)
    }
  }
  graph.startSchedules()
  embeddedServer(CIO, port = config.port, host = "127.0.0.1") { printdesk(graph) }.start(wait = true)
}
