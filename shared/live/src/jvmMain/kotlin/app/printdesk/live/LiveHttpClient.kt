package app.printdesk.live

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import java.util.concurrent.TimeUnit

/** An HTTP client fit for a [LiveClient]: it pings, so that a server that is gone is noticed. One is enough for an app. */
fun liveHttpClient(): HttpClient = HttpClient(OkHttp) {
  install(WebSockets)
  engine {
    config {
      connectTimeout(10, TimeUnit.SECONDS)
      pingInterval(20, TimeUnit.SECONDS)
    }
  }
}
