package dotbook.ui

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dotbook.app.Remind
import dotbook.app.Reminders
import dotbook.app.Session

/** Sets when reminders come, and asks for Android's permission first where that is needed. */
@Composable
fun rememberReminders(session: Session): (Remind) -> Unit {
    fun tell() =
        session.say(if (session.canNotify) "Reminders are on" else "Android is keeping reminders off. See Settings.")
    val ask =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            session.checkNotify()
            tell()
        }
    return { at ->
        session.remindAt(at)
        if (at != Remind.off) {
            if (Build.VERSION.SDK_INT >= 33 && !session.canNotify) ask.launch(Reminders.PERMISSION) else tell()
        }
    }
}

@Composable
fun ReminderSettings(session: Session) {
    val context = LocalContext.current
    val set = rememberReminders(session)
    val now = session.remind ?: Remind.off
    Heading("Remind me to review")
    Choice(
        now,
        listOf(
            Triple(Remind.off, "Off", null),
            Triple(Remind.evening, "Last evening", null),
            Triple(Remind.morning, "Morning after", null),
        ),
        set,
    )
    Quiet(
        when (now) {
            Remind.off -> "No notification when a week or month is ready to review."
            Remind.evening -> "Around 7 PM on the last day of a week or month."
            Remind.morning -> "Around 9 AM on the day after a week or month ends."
        }
    )
    if (now != Remind.off && !session.canNotify) {
        Quiet(
            "Android is keeping Dotbook's notifications off.",
            Modifier.padding(top = Space.s, bottom = Space.s),
            palette.red,
        )
        Btn("Open Android settings") { Reminders.openSettings(context) }
    }
}
