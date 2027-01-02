package app.printdesk.desktop.app.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.ui.Icons
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.status.MachineStatus
import app.printdesk.status.PrinterActivity
import app.printdesk.status.PrinterState
import app.printdesk.status.StatusProblem
import app.printdesk.status.Temperature

/** How things stand with a machine, in the one word its card has for it (D117). `web/src/lib/machines.ts` says the same. */
internal enum class Stand(val words: String, val color: Color) {
  Idle("Idle", Ink.ok),
  Preparing("Preparing", Ink.text),
  Printing("Printing", Ink.text),
  Paused("Paused", Ink.warn),
  Finished("Finished", Ink.accentText),
  Attention("Needs attention", Ink.warn),
  Offline("Offline", Ink.muted),
  /** It is there, but something about how it was added is no longer right. Only a person can change that. */
  Setup("Needs setup", Ink.warn),
  Reading("Reading…", Ink.muted),
  Unknown("Not known", Ink.muted),
}

internal fun standOf(status: MachineStatus?, unasked: Boolean): Stand {
  val state = status?.state
  return when {
    status == null -> if (unasked) Stand.Unknown else Stand.Reading
    status.problem != null -> if (status.problem!!.kind.needsPerson) Stand.Setup else Stand.Offline
    state == null -> Stand.Unknown
    else -> when (state.activity) {
      PrinterActivity.PREPARING -> Stand.Preparing
      PrinterActivity.PRINTING -> Stand.Printing
      PrinterActivity.PAUSED -> Stand.Paused
      PrinterActivity.FAILED -> Stand.Attention
      else -> when {
        state.error != null -> Stand.Attention
        state.activity == PrinterActivity.FINISHED -> Stand.Finished
        state.activity == PrinterActivity.IDLE -> Stand.Idle
        else -> Stand.Unknown
      }
    }
  }
}

/** True for what trying again cannot mend, and could make worse: a printer can shut out one that keeps sending a wrong code. */
internal val StatusProblem.Kind.needsPerson: Boolean
  get() = when (this) {
    StatusProblem.Kind.WRONG_PRINTER, StatusProblem.Kind.CERTIFICATE_CHANGED, StatusProblem.Kind.UNKNOWN_ISSUER, StatusProblem.Kind.NOT_AUTHORIZED,
    StatusProblem.Kind.SIGN_IN_FAILED, StatusProblem.Kind.NOT_ALLOWED_TO_LISTEN, StatusProblem.Kind.CODE_NEEDED -> true
    StatusProblem.Kind.UNKNOWN_HOST, StatusProblem.Kind.UNREACHABLE, StatusProblem.Kind.PORT_CLOSED, StatusProblem.Kind.TLS_FAILED,
    StatusProblem.Kind.NO_REPORT, StatusProblem.Kind.CONNECTION_CLOSED, StatusProblem.Kind.REQUEST_REFUSED -> false
  }

/** Why a machine cannot be read, without its address or serial, which the server's own message can name. That one is under Setup. */
internal fun StatusProblem.Kind.words(): String = when (this) {
  StatusProblem.Kind.UNKNOWN_HOST, StatusProblem.Kind.UNREACHABLE, StatusProblem.Kind.PORT_CLOSED -> "It can't be reached on the network. It may be switched off."
  StatusProblem.Kind.TLS_FAILED, StatusProblem.Kind.REQUEST_REFUSED -> "It answers, but its status can't be read."
  StatusProblem.Kind.NO_REPORT -> "It answers, but doesn't say how it is."
  StatusProblem.Kind.CONNECTION_CLOSED -> "It broke off the connection."
  StatusProblem.Kind.WRONG_PRINTER -> "Another printer answers at its address."
  StatusProblem.Kind.CERTIFICATE_CHANGED -> "Its certificate is not the one it was added with."
  StatusProblem.Kind.UNKNOWN_ISSUER -> "Its certificate is from an issuer nobody has accepted."
  StatusProblem.Kind.NOT_AUTHORIZED, StatusProblem.Kind.SIGN_IN_FAILED -> "It refused the access code."
  StatusProblem.Kind.NOT_ALLOWED_TO_LISTEN -> "It doesn't let Printdesk listen to it."
  StatusProblem.Kind.CODE_NEEDED -> "Its access code has to be entered again."
}

/** What the printer says is wrong, or null. */
internal fun PrinterState.errorWords(): String? = error?.let { it.message?.let { words -> "$words (${it.code})" } ?: "The printer reports error ${it.code}. Its screen says more." }

/** The heat and the nozzles, in one quiet line; null when the printer says neither. */
internal fun PrinterState.heatWords(): String? {
  fun Temperature.words(): String {
    val target = targetCelsius ?: 0
    // Within a few degrees it is there, and the two numbers would only flicker.
    return if (target > 0 && kotlin.math.abs(target - celsius) > 3) "$celsius → $target °C" else "$celsius °C"
  }
  val sizes = nozzles.mapNotNull { it.diameterMm }
  return listOfNotNull(
    nozzleTemperature?.let { "Nozzle ${it.words()}" },
    bedTemperature?.let { "Bed ${it.words()}" },
    sizes.ifEmpty { null }?.joinToString(" and ")?.let { "$it mm nozzle" + if (sizes.size > 1) "s" else "" },
  ).joinToString(" · ").ifEmpty { null }
}

@Composable
internal fun StandPill(stand: Stand, percent: Int?, modifier: Modifier = Modifier) =
  Pill(stand.words + (if (stand == Stand.Printing || stand == Stand.Paused) percent?.let { " $it%" } else null).orEmpty(), stand.color, modifier) {
    when (stand) {
      Stand.Idle -> Dot(stand.color)
      Stand.Preparing, Stand.Reading, Stand.Unknown -> Ring(stand.color)
      Stand.Printing -> MarkShape(Mark.Busy(percent))
      Stand.Paused -> Glyph(Icons.pause, stand.color)
      Stand.Finished -> Glyph(Icons.check, stand.color)
      Stand.Attention -> Glyph(Icons.alert, stand.color)
      Stand.Setup -> Glyph(Icons.presets, stand.color)
      Stand.Offline -> Glyph(Icons.unplug, stand.color)
    }
  }

@Composable
internal fun Glyph(icon: ImageVector, color: Color) = Image(icon, null, Modifier.size(12.dp), colorFilter = ColorFilter.tint(color))
