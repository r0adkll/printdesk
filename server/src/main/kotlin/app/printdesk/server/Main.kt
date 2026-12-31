package app.printdesk.server

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking

fun main(args: Array<String>) {
  // For the owner's secret store, so nothing but the key is printed. Needs no settings.
  if (args.firstOrNull() == "secret-key") return println(Secrets.newKey())
  val config = Config.fromEnv()
  when (args.firstOrNull()) {
    null -> {
      val graph = ServerGraph(config)
      Runtime.getRuntime().addShutdownHook(Thread(graph::close))
      graph.startSchedules()
      embeddedServer(CIO, port = config.port) { printdesk(graph) }.start(wait = true)
    }
    // The way to get a first token before anyone can sign in through a browser: run inside the container.
    "create-token" -> {
      val name = args.drop(1).joinToString(" ").ifBlank {
        System.err.println("usage: printdesk create-token <name>")
        exitProcess(2)
      }
      val graph = ServerGraph(config)
      try {
        val created = graph.tokens.create(name)
        println("Token '${created.token.name}' created. It is shown only now:")
        println(created.secret)
      } finally {
        graph.close()
      }
    }
    // Safe while the server is running: SQLite takes the copy under a read lock.
    "snapshot" -> {
      val graph = ServerGraph(config)
      try {
        val file = graph.snapshots.take()
        println("Snapshot written: $file (${file.length()} bytes)")
      } finally {
        graph.close()
      }
    }
    // Regenerates the stored copy: printdesk openapi > docs/openapi.json
    "openapi" -> print(OpenApi.text())
    // Says whether a printer lets its status be read. Needs no data folder and stores nothing.
    "printer-probe" -> {
      val probe = PrinterProbe(
        source = MqttPrinterStatus(),
        env = System.getenv(),
        askForCode = System.console()?.let { console -> { console.readPassword("Access code (not shown as you type): ") } },
        out = ::println,
        err = System.err::println,
      )
      exitProcess(runBlocking { probe.run(args.drop(1)) })
    }
    else -> {
      System.err.println("unknown command '${args.first()}'. Run with no arguments to serve, 'create-token <name>', 'snapshot', 'openapi', 'printer-probe' or 'secret-key'.")
      exitProcess(2)
    }
  }
}
