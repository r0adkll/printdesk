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
    else -> {
      System.err.println("unknown command '${args.first()}'. Run with no arguments to serve, or 'create-token <name>'.")
      exitProcess(2)
    }
  }
}
