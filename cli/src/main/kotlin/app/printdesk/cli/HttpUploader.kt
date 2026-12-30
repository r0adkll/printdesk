package app.printdesk.cli

import app.printdesk.desktop.PresetName
import app.printdesk.desktop.PresetSync
import app.printdesk.desktop.PresetUploader
import app.printdesk.desktop.SyncResult
import app.printdesk.model.ApiError
import app.printdesk.model.SavePreset
import app.printdesk.model.SavedPreset
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.serialization.json.Json

/** Sends presets to a Printdesk server with an API token. */
class HttpUploader(server: String, private val token: String) : PresetUploader {
  private val endpoint = URI.create(server.trimEnd('/') + "/api/v1/presets")
  private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
  private val json = Json { ignoreUnknownKeys = true }

  override fun upload(preset: SavePreset): SavedPreset {
    val request = HttpRequest.newBuilder(endpoint)
      .timeout(Duration.ofSeconds(30))
      .header("Authorization", "Bearer $token")
      .header("Content-Type", "application/json")
      .POST(HttpRequest.BodyPublishers.ofString(json.encodeToString(SavePreset.serializer(), preset)))
      .build()
    val response = http.send(request, HttpResponse.BodyHandlers.ofString())
    if (response.statusCode() !in 200..299) {
      val said = try {
        json.decodeFromString(ApiError.serializer(), response.body()).error
      } catch (e: Exception) {
        "the server answered ${response.statusCode()}"
      }
      throw IllegalStateException(if (response.statusCode() == 401) "the server did not accept the token" else said)
    }
    return json.decodeFromString(SavedPreset.serializer(), response.body())
  }
}
