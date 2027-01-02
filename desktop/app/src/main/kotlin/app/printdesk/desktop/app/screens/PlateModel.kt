package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.Solid
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Type
import app.printdesk.model.MeshPack
import app.printdesk.model.PlateParts
import app.printdesk.model.plateWords
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/** The ground behind a model: lighter than the window's, so that dark colors stand out against it. */
internal val STAGE = Color(0xFF24272D)

internal fun rgb(hex: String?): Int = hex?.removePrefix("#")?.toIntOrNull(16) ?: 0x8A8F98

/** A plate of any version of a project as a model to turn, in the colors [hexOf] gives its slots, and only its [parts] when those are not all. It is fetched when it is shown. */
@Composable
internal fun PlateModel(services: Services, projectId: String, plateId: String, plateName: String, hexOf: (String) -> String?, modifier: Modifier = Modifier, parts: PlateParts? = null) {
  val session = services.session
  // Kept while this is on screen, so that going between plates fetches each once.
  val fetched = remember(projectId) { HashMap<String, Solid?>() }
  var shown by remember(projectId) { mutableStateOf<Pair<String, Solid?>?>(null) }
  val only = parts?.printed?.mapNotNull { it.objectId }?.toSet()
  val wanted = "$plateId ${only.orEmpty()}"
  LaunchedEffect(session, projectId, wanted) {
    if (session == null) return@LaunchedEffect
    if (wanted !in fetched) {
      // Each choice of parts is another model, so not all that were ever tried are kept.
      if (fetched.size >= MOST_KEPT) fetched.clear()
      fetched[wanted] = try {
        withContext(services.io) { session.api.mesh(projectId, plateId, only)?.let { Solid(MeshPack.decode(it), emptyList()) } }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        null // The job does not need it.
      }
    }
    shown = wanted to fetched[wanted]
  }
  Box(modifier.background(STAGE), contentAlignment = Alignment.Center) {
    val solid = shown?.takeIf { it.first == wanted }?.second
    if (solid != null) ModelView(solid, solid.slots.map { rgb(hexOf(it)) }, "Model of ${plateWords(plateName, parts)}, drag to turn", 0, Modifier.fillMaxSize())
    else Text(if (shown?.first == wanted) "No model of this plate." else "Loading the model…", Modifier.padding(16.dp), style = Type.muted)
    if (parts != null && solid != null) Text("${parts.count}, the others are not shown", Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 6.dp), style = Type.label, maxLines = 1)
  }
}

private const val MOST_KEPT = 8
