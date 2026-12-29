package app.printdesk.server

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer

fun main() {
  val config = Config.fromEnv()
  val graph = ServerGraph(config)
  Runtime.getRuntime().addShutdownHook(Thread(graph::close))
  embeddedServer(CIO, port = config.port) { printdesk(graph) }.start(wait = true)
}
