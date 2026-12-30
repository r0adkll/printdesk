package app.printdesk.server

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlin.system.exitProcess

fun main(args: Array<String>) {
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
    else -> {
      System.err.println("unknown command '${args.first()}'. Run with no arguments to serve, 'create-token <name>', 'snapshot' or 'openapi'.")
      exitProcess(2)
    }
  }
}
