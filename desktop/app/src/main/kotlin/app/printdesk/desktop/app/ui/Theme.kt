package app.printdesk.desktop.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The workbench look, shared with the web app: near-black ground, one lime accent, three status hues. */
object Ink {
  val ground = Color(0xFF101114)
  val raised = Color(0xFF17191D)
  /** Side panes: a step below the ground's raised surfaces. */
  val sunken = Color(0xFF14161A)
  val hover = Color(0xFF1E2126)
  val border = Color(0xFF282B32)
  val text = Color(0xFFECEDEE)
  val muted = Color(0xFFA0A5AE)
  val subtle = Color(0xFF6D727C)
  val accent = Color(0xFFC8F250)
  val onAccent = Color(0xFF14170A)
  /** The accent as text on dark ground. */
  val accentText = Color(0xFFDCFF7A)
  val ok = Color(0xFF6FD08C)
  val warn = Color(0xFFF2C14E)
  val danger = Color(0xFFF2705A)
}

object Type {
  val title = TextStyle(color = Ink.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
  val heading = TextStyle(color = Ink.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
  /** Where you are, in the window's toolbar: a step up from body text. */
  val toolbar = TextStyle(color = Ink.muted, fontSize = 15.sp)
  val body = TextStyle(color = Ink.text, fontSize = 13.sp)
  val muted = TextStyle(color = Ink.muted, fontSize = 13.sp)
  val label = TextStyle(color = Color(0xFF8B909A), fontSize = 11.sp, fontWeight = FontWeight.Medium)
  val mono = TextStyle(color = Ink.text, fontSize = 12.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
}

object Space {
  val xs = 4.dp
  val s = 8.dp
  val m = 12.dp
  val l = 20.dp
  val xl = 32.dp
  val radius = 8.dp
}
