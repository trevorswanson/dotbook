package dotbook.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import dotbook.app.Session
import dotbook.core.changeRecovery
import dotbook.core.cleanCode
import dotbook.core.keyInfo
import dotbook.core.newRecoveryCode
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Turning encryption on and off, and opening an encrypted journal on a new phone.

private const val LEAST = 14

/** Whoever has a copy of the server's files can try passwords for as long as they like. Empty for a good one. */
private fun tooWeak(password: String) =
    if (password.length < LEAST || password.toSet().size < 7)
        "This password is too easy to guess for encryption. Use at least $LEAST characters, such as four or five random words."
    else ""

@Composable
private fun Page(title: String, content: @Composable ColumnScope.() -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(Size.grid)) {
        Text(title, Modifier.semantics { heading() }, style = Type.title)
        content()
    }

@Composable
private fun Go(t: Trying, text: String, busy: String, onClick: () -> Unit) {
    Trouble(t)
    Btn(if (t.busy) busy else text, Modifier.fillMaxWidth(), primary = true, enabled = !t.busy, onClick = onClick)
}

@Composable
private fun Line(text: String, button: String, enabled: Boolean = true, onClick: () -> Unit) =
    Row(Modifier.padding(vertical = Size.grid / 2), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = Type.body)
        Btn(button, enabled = enabled, onClick = onClick)
    }

private enum class Doing {
    on,
    off,
    code,
    key,
    back,
}

/** The part of the settings about it. */
@Composable
fun EncryptionLines(session: Session) {
    val me = session.account
    var doing by remember { mutableStateOf<Doing?>(null) }
    if (me == null) {
        Quiet("Shown when the server is in reach.", Modifier.padding(vertical = Size.grid / 2))
        return
    }
    if (me.sealed) {
        Line("Only your devices can read your journal.", "Turn off") { doing = Doing.off }
        Hairline()
        if (session.hasKey) {
            Line("If you lost a device or forgot an old password, replace the key.", "Replace key") {
                doing = Doing.key
            }
            Hairline()
        }
        Line("If someone may have seen your recovery code, or you lost it, make a new one.", "New code") {
            doing = Doing.code
        }
    } else {
        Line(
            "Whoever runs the server can read your journal. Encrypt it, so that only your devices can.",
            "Encrypt",
            me.username.isNotEmpty(),
        ) {
            doing = Doing.on
        }
        if (me.username.isEmpty()) Quiet("Set up your account first.", Modifier.padding(bottom = Size.grid / 2))
    }
    if (me.shelved > 0) {
        Hairline()
        val day = DateFormat.getDateInstance(DateFormat.LONG, Locale.US).format(Date(me.shelved))
        Line("Your old encrypted journal is kept until $day, in case your recovery code turns up.", "Open it") {
            doing = Doing.back
        }
    }
    val done = { doing = null }
    when (doing) {
        Doing.on -> Sheet(done) { TurnOn(session, done) }
        Doing.key -> Sheet(done) { TurnOn(session, done, again = true) }
        Doing.back -> Sheet(done) { BringBack(session, done) }
        Doing.off -> Sheet(done) { TurnOff(session, done) }
        Doing.code -> Sheet(done) { NewCode(session, done) }
        null -> Unit
    }
}

/** Shows a new code, and then asks for a part of it, to be sure that it was written down. */
@Composable
private fun WriteDown(code: String, t: Trying, action: String, busy: String, onDone: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    var end by remember { mutableStateOf("") }
    val context = LocalContext.current
    if (!asking) {
        Page("Your recovery code") {
            Text(
                "Write it down or save it in a password manager. It opens your journal if you forget your password. It is shown only this once.",
                style = Type.body,
            )
            SelectionContainer(Modifier.align(Alignment.CenterHorizontally)) {
                Text(
                    code.take(19) + "-\n" + code.drop(20),
                    textAlign = TextAlign.Center,
                    fontFamily = FontFamily.Monospace,
                    style = Type.title,
                )
            }
            Btn("Copy", Modifier.fillMaxWidth()) {
                val clip = ClipData.newPlainText("Recovery code", code)
                // Android 13 and later then doesn't show it on the screen. Older versions ignore it.
                clip.description.extras =
                    PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            }
            Btn("I have saved it", Modifier.fillMaxWidth(), primary = true) { asking = true }
        }
        return
    }
    fun go() {
        if (cleanCode(end) == cleanCode(code).takeLast(8)) onDone()
        else t.problem = "That is not the end of your code. Go back and look at it again."
    }
    Page("Check your code") {
        Labeled(
            "The last 8 characters of your recovery code",
            end,
            { end = it },
            type = KeyboardType.Password, // no suggestions, and shown as typed
            go = ::go,
        )
        Go(t, action, busy, ::go)
        Btn("Show the code again", Modifier.fillMaxWidth(), enabled = !t.busy) { asking = false }
    }
}

@Composable
private fun TurnOn(session: Session, onDone: () -> Unit, again: Boolean = false) {
    val hasPassword = session.account?.password != false
    val own = !hasPassword && !again
    val code = remember { newRecoveryCode() }
    var password by remember { mutableStateOf("") }
    val fresh = remember { Fresh() }
    var checked by remember { mutableStateOf(false) }
    val t = rememberTrying()
    val chosen = if (own) fresh.first else password
    if (checked) {
        WriteDown(code, t, if (again) "Replace the key" else "Encrypt my journal", "Encrypting") {
            t.go(session.address, work = { session.encrypt(chosen, code) }) {
                session.say(if (again) "Your journal has a new key" else "Your journal is encrypted")
                onDone()
            }
        }
        return
    }
    fun go() {
        t.problem =
            if (own) fresh.problem(least = LEAST).ifEmpty { tooWeak(chosen) }
            else if (password.isEmpty()) "Fill in your password." else ""
        if (t.problem.isEmpty())
            t.go(session.address, work = { session.checkPassword(chosen, again) }) {
                val weak = tooWeak(chosen)
                if (weak.isEmpty()) checked = true else t.problem = "$weak Change it in Settings first."
            }
    }
    Page(if (again) "Replace the key" else "Encrypt your journal") {
        if (again) AboutNewKey() else AboutEncryption(session)
        if (own) {
            Text("Choose a password for the journal. You keep signing in as you do now.", style = Type.body)
            FreshFields(fresh, LEAST, ::go)
        } else if (hasPassword)
            Labeled(
                "Your password",
                password,
                { password = it },
                content = ContentType.Password,
                secret = true,
                go = ::go,
            )
        else JournalPassword(password, { password = it }, ::go)
        Go(t, "Continue", "Checking", ::go)
    }
}

@Composable
private fun AboutNewKey() {
    Text(
        "Do this if someone has a device of yours that was unlocked. Sign it out under Devices first. It keeps what it has, but can't read anything new.",
        style = Type.body,
    )
    Text(
        "It also helps if you chose a new password and forgot the one from before, which still opens your journal.",
        style = Type.body,
    )
    Text(
        "You get a new recovery code, and your other devices ask for your password again. Passkeys only sign in after this, until you let them open the journal again.",
        style = Type.body,
    )
}

@Composable
private fun AboutEncryption(session: Session) {
    Text(
        "Your devices then encrypt everything before they send it, and the server can't read it. It still sees how many entries there are and when they change.",
        style = Type.body,
    )
    Text(
        "Nobody can get it back for you. If you lose your password, your recovery code and every device that is unlocked, the journal is gone for good.",
        style = Type.strong,
    )
    Text(
        "Your other devices ask for your password once. Update their app first. The server deletes its readable copies, but can't delete backups that you made elsewhere." +
            if (session.account?.admin == true)
                " The Markdown files for Obsidian are removed, and not written any more."
            else "",
        style = Type.body,
    )
}

@Composable
private fun TurnOff(session: Session, onDone: () -> Unit) {
    var password by remember { mutableStateOf("") }
    val t = rememberTrying()
    fun go() {
        if (password.isNotEmpty())
            t.go(session.address, work = { session.decrypt(password) }) {
                session.say("Your journal is not encrypted any more")
                onDone()
            }
    }
    Page("Turn off encryption?") {
        Text(
            "Whoever runs the server can read your journal again. Your other devices ask before they go on without it.",
            style = Type.body,
        )
        JournalPassword(password, { password = it }, ::go)
        Go(t, "Turn off encryption", "Decrypting", ::go)
    }
}

@Composable
private fun JournalPassword(value: String, onChange: (String) -> Unit, go: () -> Unit) =
    Labeled(
        "The password that opens your journal",
        value,
        onChange,
        content = ContentType.Password,
        secret = true,
        go = go,
    )

@Composable
private fun NewCode(session: Session, onDone: () -> Unit) {
    val code = remember { newRecoveryCode() }
    var password by remember { mutableStateOf("") }
    var checked by remember { mutableStateOf(false) }
    val t = rememberTrying()
    if (checked) {
        WriteDown(code, t, "Use this code", "Saving") {
            t.go(session.address, work = { session.http.changeRecovery(password, code) }) {
                session.say("Your old recovery code does not work any more")
                onDone()
            }
        }
        return
    }
    fun go() {
        if (password.isNotEmpty()) t.go(session.address, work = { session.checkPassword(password) }) { checked = true }
    }
    Page("New recovery code") {
        Text("The old one works until you have saved the new one.", style = Type.body)
        JournalPassword(password, { password = it }, ::go)
        Go(t, "Continue", "Checking", ::go)
    }
}

/** For someone who found the code after all. */
@Composable
private fun BringBack(session: Session, onDone: () -> Unit) {
    val own = session.account?.password == false
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val fresh = remember { Fresh() }
    val t = rememberTrying()
    fun go() {
        val next = if (own) fresh.first else password
        t.problem =
            when {
                code.isBlank() -> "Fill in your recovery code."
                own -> fresh.problem(least = LEAST).ifEmpty { tooWeak(next) }
                else -> tooWeak(next).let { if (it.isEmpty()) "" else "$it Change it in Settings first." }
            }
        if (t.problem.isEmpty())
            t.go(
                session.address,
                if (own) "That code is not right."
                else "That code is not right, or the password is not the one you sign in with.",
                { session.bringBack(code, next) },
            ) {
                session.say("Your encrypted journal is back")
                onDone()
            }
    }
    Page("Open your old journal") {
        Text("What you wrote since is added to it, and it is encrypted again.", style = Type.body)
        Labeled("Recovery code", code, { code = it }, type = KeyboardType.Password)
        if (own) FreshFields(fresh, LEAST, ::go)
        else
            Labeled(
                "Your password",
                password,
                { password = it },
                content = ContentType.Password,
                secret = true,
                go = ::go,
            )
        Go(t, "Open it", "Opening", ::go)
    }
}

/** The last way out of a locked journal. */
@Composable
private fun StartAgain(session: Session, onBack: () -> Unit, onDone: () -> Unit) {
    val hasPassword = session.account?.password != false
    var password by remember { mutableStateOf("") }
    val t = rememberTrying()
    fun go() {
        t.problem = if (hasPassword && password.isEmpty()) "Fill in your password." else ""
        if (t.problem.isEmpty()) t.go(session.address, work = { session.startAgain(password) }) { onDone() }
    }
    Page("Start again?") {
        Text(
            "Look for a device where your journal is still open first. There you can go to Settings, Encryption, Replace the key, and lose nothing.",
            style = Type.body,
        )
        Text(
            "Otherwise nobody can open your journal. You can go on with an empty one, which isn't encrypted until you turn that on. What is stored on this phone goes into it. The old one is kept for 30 days, in case your recovery code turns up.",
            style = Type.body,
        )
        if (hasPassword)
            Labeled(
                "The password you sign in with",
                password,
                { password = it },
                content = ContentType.Password,
                secret = true,
                go = ::go,
            )
        Go(t, "Start an empty journal", "Starting", ::go)
        Btn("Back", Modifier.fillMaxWidth(), enabled = !t.busy, onClick = onBack)
    }
}

/** Opens the journal on a phone that has no key yet. */
@Composable
fun Unlock(session: Session, onDone: () -> Unit) {
    // After a reset, the journal still has the password from before. An account without one gets a new one with the
    // code.
    var own by remember { mutableStateOf<Boolean?>(null) }
    val hasPassword = session.account?.password != false
    val reset = own == true && hasPassword
    var byCode by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var now by remember { mutableStateOf("") }
    val fresh = remember { Fresh() }
    val t = rememberTrying()
    var passkeys by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        own = withContext(Dispatchers.IO) { runCatching { session.http.keyInfo().own }.getOrNull() }
        passkeys = withContext(Dispatchers.IO) { runCatching { session.http.about()?.passkeys }.getOrNull() == true }
    }
    var lost by remember { mutableStateOf(false) }
    if (lost) {
        StartAgain(session, { lost = false }, onDone)
        return
    }
    val chooses = byCode && !hasPassword
    fun go() {
        val next = if (reset) now else if (chooses) fresh.first else null
        t.problem =
            when {
                (if (byCode) code else password).isBlank() ->
                    "Fill in your ${if (byCode) "recovery code" else "password"}."
                chooses -> fresh.problem(least = LEAST).ifEmpty { tooWeak(fresh.first) }
                reset -> tooWeak(now).let { if (it.isEmpty()) "" else "$it Change it in Settings first." }
                else -> ""
            }
        if (t.problem.isEmpty())
            t.go(
                session.address,
                if (byCode) "That code is not right, or the password is not the one you sign in with."
                else "That password is not right.",
                { session.unlock(if (byCode) null else password, code, next) },
            ) {
                onDone()
            }
    }
    Page("Unlock your journal") {
        Text(
            "Your journal is encrypted. " +
                if (reset)
                    "You chose a new password since, but the journal still opens with the one from before, or with your recovery code."
                else "This phone asks only once.",
            style = Type.body,
        )
        if (byCode) Labeled("Recovery code", code, { code = it }, type = KeyboardType.Password)
        else
            Labeled(
                if (reset) "Password from before" else "Password",
                password,
                { password = it },
                content = ContentType.Password,
                secret = true,
                go = if (reset) null else ::go,
            )
        if (reset)
            Labeled(
                "The password you sign in with now",
                now,
                { now = it },
                content = ContentType.Password,
                secret = true,
                go = ::go,
            )
        if (chooses) FreshFields(fresh, LEAST, ::go)
        Go(t, "Unlock", "Unlocking", ::go)
        Btn(
            if (byCode) "Use the password instead" else "Use your recovery code instead",
            Modifier.fillMaxWidth(),
            enabled = !t.busy,
        ) {
            byCode = !byCode
            t.problem = ""
        }
        if (passkeys) WithPasskey(session, session.address, t, onDone)
        Btn("I have neither", Modifier.fillMaxWidth(), enabled = !t.busy) { lost = true }
    }
}

/** Asks before this phone sends anything that can be read. */
@Composable
fun TurnedOff(session: Session, onDone: () -> Unit) =
    Page("Encryption is off") {
        Text(
            "The journal on the server is not encrypted any more. If you turned it off on another device, go on. If you did not, ask whoever runs the server first: whatever this phone sends from now on can be read there.",
            style = Type.body,
        )
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s, Alignment.End)) {
            Btn("Not now", onClick = onDone)
            Btn("Go on without encryption", danger = true) {
                session.dropKey()
                onDone()
            }
        }
    }
