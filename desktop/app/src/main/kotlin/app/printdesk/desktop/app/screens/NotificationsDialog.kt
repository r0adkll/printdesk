package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.Notifications
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tick
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.live.NotificationKind

private val NotificationKind.label get() = when (this) {
  NotificationKind.PRINT_FINISHED -> "A print is finished"
  NotificationKind.PRINT_NEEDS_ATTENTION -> "A print needs attention"
  NotificationKind.JOB_FINISHED -> "A job is finished"
  NotificationKind.SLICE_FAILED -> "The server could not slice a plate"
}

/** Which news is shown as a notification on this Mac (D110). Each choice counts at once. */
@Composable
internal fun NotificationsDialog(notifications: Notifications, onClose: () -> Unit) {
  LaunchedEffect(Unit) { notifications.start() }
  Dialog(onDismissRequest = onClose) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.width(400.dp).clip(shape).background(Ink.ground).border(1.dp, Ink.border, shape)) {
      Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
        Text("Notifications", Modifier.weight(1f), style = Type.heading)
        Button("Close", onClose)
      }
      Divider()
      Column(Modifier.padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text("Tell me on this Mac when:", style = Type.muted)
        for (kind in NotificationKind.entries) {
          val on = notifications.isOn(kind)
          Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).toggleable(on, role = Role.Switch) { notifications.set(kind, it) }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Tick(on)
            Text(kind.label)
          }
        }
        when (notifications.allowed) {
          Notifications.Allowed.No -> Notice(listOf("macOS does not let Printdesk show notifications. Allow them in System Settings, under Notifications."), Tone.Warning)
          Notifications.Allowed.NotHere -> Notice(listOf("Only the installed app can show notifications, and this is not it."), Tone.Warning)
          Notifications.Allowed.Yes, null -> Text("They are shown while Printdesk is open, also behind other apps.", style = Type.muted)
        }
      }
    }
  }
}
