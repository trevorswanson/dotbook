package dotbook.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dotbook.app.HomeNetwork
import dotbook.app.Joining
import dotbook.app.OtherAccount
import dotbook.app.Session
import dotbook.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SHORTEST = 10
private const val BLOCKED =
    "Android is keeping Dotbook off your home network. In Android's settings for Dotbook, open Permissions and allow Nearby devices."
private val REFUSED =
    mapOf(
        "disabled" to "This account is turned off. Ask whoever runs this server.",
        "taken" to "That is already in use here. Choose another one.",
        "provider_failed" to "The sign-in service did not answer. Try again later, or sign in with your password.",
        "provider_no_account" to
            "Nobody here is linked to that sign-in. If you have an account, sign in with your password, and link it in the browser under Settings. If not, ask whoever runs this server.",
        "no_address" to "Passkeys need DOTBOOK_URL to be set on the server.",
        "behind" to "The journal kept changing meanwhile. Try again in a moment.",
        "shelved" to "You did this less than 30 days ago. Only one old journal can be kept.",
        "moved" to "Another device did the same at this moment. Try again.",
        "claimed" to "This server already has its first account. Go back to the address to sign in.",
        "bad_login" to
            "Use letters, digits, dots, dashes or underscores for the username, and start with a letter or digit.",
    )

/** What went wrong, in words. [wrong] is for a password that isn't right. */
private fun problemOf(e: Exception, wrong: String): String =
    when (e) {
        is SignInNeeded -> if (e.reason == "sign_in") "This phone was signed out. Sign in again first." else wrong
        is OtherAccount ->
            "This phone has the journal of ${e.username.ifEmpty { "another account" }}. Sign out in Settings before you use another account here."
        is TooManyTries -> "Too many tries. Wait half a minute, then try again."
        is Mistyped -> "A recovery code has 28 letters and digits. Look for one that is missing or wrong."
        is WrongLock -> "The server sent a key that does not open with that. Tell whoever runs it."
        is UnsafeKdf -> "The server asked for a weak kind of sign-in, so nothing was sent."
        is Refused -> REFUSED[e.reason] ?: "The server did not accept that."
        is java.net.UnknownHostException -> "No server was found at that address."
        is java.net.ConnectException -> "Nothing answered at that address. Check it, and the port if it has one."
        is java.net.SocketTimeoutException -> "The server took too long to answer."
        is javax.net.ssl.SSLException -> "The server's certificate could not be checked."
        else -> e.message ?: "The server did not answer."
    }

private val answered =
    listOf(
        SignInNeeded::class,
        OtherAccount::class,
        TooManyTries::class,
        UnsafeKdf::class,
        Refused::class,
        Mistyped::class,
        WrongLock::class,
    )

/**
 * One request at a time to a server, what went wrong with it, and Android's question about the home network when that
 * is what it takes.
 */
internal class Trying(private val context: Context, private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set

    var problem by mutableStateOf("")
    var blocked by mutableStateOf(false)
        private set

    /** The account that was signed in to has been deleted, and is still there for a while. */
    var left by mutableStateOf<Leaving?>(null)

    var ask: () -> Unit = {}
    private var waiting: () -> Unit = {}

    fun <T> go(address: String, wrong: String = "That password is not right.", work: () -> T, then: (T) -> Unit) {
        if (busy) return
        busy = true
        problem = ""
        blocked = false
        fun connect() {
            scope.launch {
                try {
                    val out = withContext(Dispatchers.IO) { work() }
                    busy = false
                    then(out)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (e is Leaving) {
                        left = e
                        busy = false
                        return@launch
                    }
                    blocked = e::class !in answered && shut(address)
                    problem = if (blocked) BLOCKED else problemOf(e, wrong)
                    busy = false
                }
            }
        }
        waiting = ::connect
        scope.launch { if (shut(address)) ask() else connect() }
    }

    fun answered() = waiting()

    private suspend fun shut(address: String) =
        withContext(Dispatchers.IO) { HomeNetwork.blocks(context, Http.cleanAddress(address)) }
}

@Composable
internal fun rememberTrying(): Trying {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val t = remember { Trying(context, scope) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { t.answered() }
    t.ask = { ask.launch(HomeNetwork.PERMISSION) }
    return t
}

@Composable
internal fun Trouble(t: Trying) {
    val context = LocalContext.current
    if (t.problem.isNotEmpty())
        Text(
            t.problem,
            Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            color = palette.red,
            style = Type.body,
        )
    if (t.blocked) Btn("Open Android settings", Modifier.fillMaxWidth()) { HomeNetwork.openSettings(context) }
}

@Composable
internal fun Labeled(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    note: String = "",
    content: ContentType? = null,
    secret: Boolean = false,
    type: KeyboardType = if (secret) KeyboardType.Password else KeyboardType.Text,
    hint: String = "",
    go: (() -> Unit)? = null,
) = Column {
    Text(label, style = Type.body)
    Field(
        value,
        onChange,
        label,
        if (content != null) Modifier.semantics { contentType = content } else Modifier,
        hint,
        secret = secret,
        options =
            KeyboardOptions(
                keyboardType = type,
                autoCorrectEnabled = false,
                imeAction = if (go != null) ImeAction.Go else ImeAction.Next,
            ),
        actions = if (go != null) KeyboardActions(onGo = { go() }) else KeyboardActions.Default,
    )
    if (note.isNotEmpty()) Quiet(note)
}

/** A new password, typed twice. */
internal class Fresh {
    var first by mutableStateOf("")
    var again by mutableStateOf("")

    /** Empty when it can be used. */
    fun problem(server: String? = null, least: Int = SHORTEST) =
        when {
            first.length < least -> "Use at least $least characters for the new password."
            first != again -> "The two new passwords are not the same."
            first == server -> "Choose another password than the server's."
            else -> ""
        }
}

@Composable
internal fun FreshFields(f: Fresh, least: Int = SHORTEST, go: (() -> Unit)? = null) {
    Labeled(
        "New password",
        f.first,
        { f.first = it },
        "At least $least characters. The server never sees it, so nobody can look it up for you.",
        ContentType.NewPassword,
        secret = true,
    )
    Labeled("New password again", f.again, { f.again = it }, content = ContentType.NewPassword, secret = true, go = go)
}

private enum class Step {
    address,
    account,
    claim,
    password,
}

/** First the address, because the server says what else to ask for. */
@Composable
fun SignIn(session: Session, again: Boolean = false, onDone: () -> Unit = {}) {
    val had = session.account?.username.orEmpty()
    var address by rememberSaveable { mutableStateOf(session.address) }
    var username by rememberSaveable { mutableStateOf(had) }
    var password by remember { mutableStateOf("") }
    var device by rememberSaveable { mutableStateOf(Session.phoneName) }
    var step by rememberSaveable { mutableStateOf(Step.address) }
    var open by rememberSaveable { mutableStateOf(false) }
    var provider by rememberSaveable { mutableStateOf("") }
    var passkeys by rememberSaveable { mutableStateOf(false) }
    val hasPassword = !again || session.account?.password != false
    val browse = rememberBrowser(session)
    val t = rememberTrying()
    fun reach() {
        if (address.isNotBlank())
            t.go(address, work = { Http(address).about() }) {
                open = it?.open == true
                provider = it?.provider.orEmpty()
                passkeys = it?.passkeys == true
                step = if (it == null) Step.password else if (it.claimed) Step.account else Step.claim
            }
    }
    LaunchedEffect(Unit) { if (again && step == Step.address) reach() }
    fun go() {
        val name = if (step == Step.password) null else username.trim()
        if (password.isEmpty() || name?.isEmpty() == true) return
        t.go(
            address,
            if (name == null) "That password is not right." else "That username or password is not right.",
            { session.signIn(address, name, password, device) },
        ) {
            onDone()
        }
    }
    t.left?.let {
        Left(session, address, it, t, password, device, onDone)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(Size.grid)) {
        Text(
            if (again) "Sign in again" else if (session.alone) "Turn on sync" else "Dotbook",
            Modifier.semantics { heading() },
            style = if (again || session.alone) Type.title else Type.display,
        )
        if (step == Step.address) {
            if (!again)
                Text(
                    if (session.alone)
                        "Your journal stays on this phone, and your server gets a copy for your other devices."
                    else
                        "Keep your journal on your own server, with a copy on every device. Or keep it only on this phone.",
                    style = Type.body,
                )
            Column {
                Labeled(
                    "Server address",
                    address,
                    { address = it },
                    type = KeyboardType.Uri,
                    hint = "journal.example.com",
                    go = ::reach,
                )
                if (address.trim().startsWith("http://", ignoreCase = true))
                    Quiet(
                        "Without https, others on the network could read your journal.",
                        color = palette.red,
                    )
            }
            Trouble(t)
            Btn(
                if (t.busy) "Connecting" else "Continue",
                Modifier.fillMaxWidth(),
                primary = true,
                enabled = !t.busy,
                onClick = ::reach,
            )
            if (!again && !session.hasJournal)
                Column {
                    Btn("Use only this phone", Modifier.fillMaxWidth(), enabled = !t.busy) { session.startAlone() }
                    Quiet("No server and no account.")
                }
            return@Column
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s), Alignment.CenterVertically) {
            Quiet(Http.cleanAddress(address), Modifier.weight(1f))
            Btn("Change address", quiet = true, enabled = !t.busy) {
                t.problem = ""
                step = Step.address
            }
        }
        if (step == Step.claim) {
            Claim(session, address, t, onDone)
            return@Column
        }
        // The journal on this phone belongs to one account, so another name can't sign in over it.
        if (step == Step.account) {
            if (again && had.isNotEmpty()) Text(signedInAs("Username: ", had, ""), style = Type.body)
            else
                Labeled(
                    "Username",
                    username,
                    { username = it },
                    content = ContentType.Username,
                    type = KeyboardType.Email,
                )
        }
        if (hasPassword) {
            Labeled("Password", password, { password = it }, content = ContentType.Password, secret = true, go = ::go)
            Labeled("Name this device", device, { device = it.take(60) })
        }
        Trouble(t)
        if (hasPassword)
            Btn(
                if (t.busy) "Signing in" else "Sign in",
                Modifier.fillMaxWidth(),
                primary = true,
                enabled = !t.busy,
                onClick = ::go,
            )
        if (step == Step.account && passkeys) WithPasskey(session, address, t, onDone)
        if (step == Step.account && provider.isNotEmpty())
            Btn("Sign in with $provider", Modifier.fillMaxWidth(), primary = !hasPassword, enabled = !t.busy) {
                t.go(address, work = { session.toProvider(address) }) {
                    browse(it)
                    onDone()
                }
            }
        // Links in mails open in the browser, so these start there too.
        if (step == Step.account && hasPassword)
            Chips {
                Btn("Forgot your password?", quiet = true) { browse(Http.cleanAddress(address) + "/forgot") }
                if (open && !again)
                    Btn("Create an account", quiet = true) { browse(Http.cleanAddress(address) + "/register") }
            }
    }
}

/** The account has a journal already. Nothing has been sent yet. */
@Composable
internal fun Join(session: Session, joining: Joining) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun answer(yes: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { session.join(yes) }.isSuccess }
            busy = false
            if (!ok) session.say("That did not work. Try again.")
        }
    }
    Sheet({ answer(false) }) {
        Text("Add your journal to that account?", Modifier.semantics { heading() }, style = Type.title)
        Text(
            buildAnnotatedString {
                append("The account ")
                if (joining.username.isNotEmpty()) {
                    withStyle(Type.strong.toSpanStyle()) { append(joining.username) }
                    append(" ")
                }
                append(
                    "has a journal already. The two become one on all its devices, and can't be taken apart again. A habit that is in both shows twice."
                )
            },
            Modifier.padding(vertical = Space.m),
            style = Type.body,
        )
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s, Alignment.End)) {
            Btn("Cancel", enabled = !busy) { answer(false) }
            Btn("Add it", primary = true, enabled = !busy) { answer(true) }
        }
    }
}

/** Opens the browser, which knows the passkeys for the server's address. */
@Composable
internal fun WithPasskey(session: Session, address: String, t: Trying, onDone: () -> Unit) {
    val browse = rememberBrowser(session)
    Btn("Use a passkey", Modifier.fillMaxWidth(), enabled = !t.busy) {
        t.go(address, work = { session.toPasskey(address) }) {
            browse(it)
            onDone()
        }
    }
}

private const val TOO_LATE = "That took too long, or was started on another phone. Sign in again."

/** Shown when the browser comes back from the sign-in provider. Someone new chooses a username here. */
@Composable
fun FromProvider(session: Session) {
    val back = session.back ?: return
    val address = remember { session.backFor }
    var new by rememberSaveable(back.ticket) { mutableStateOf(false) }
    var username by rememberSaveable(back.ticket) { mutableStateOf("") }
    var device by rememberSaveable { mutableStateOf(Session.phoneName) }
    val t = rememberTrying()
    fun finish(name: String) =
        t.go(address, TOO_LATE, { session.fromProvider(back.ticket, device, name) }) {
            if (it == null) session.doneWithProvider()
            else if (session.hasJournal && !session.alone)
                t.problem =
                    "There is no account for that sign-in yet, and this phone has the journal of ${session.account?.username.orEmpty().ifEmpty { "another account" }}. Sign out in Settings before you use another account here."
            else {
                username = it
                new = true
            }
        }
    LaunchedEffect(back) {
        when {
            back.ticket.isEmpty() ->
                t.problem =
                    when (back.error) {
                        "denied" -> "The sign-in service did not let you in."
                        "group" ->
                            "Your account there is not in the group that can use this server. Ask whoever runs it."
                        "failed" ->
                            "The sign-in service gave an answer that the server could not use. The reason is in the log of the server."
                        else -> TOO_LATE
                    }
            !new -> finish("")
        }
    }
    t.left?.let {
        Left(session, address, it, t, "", device, session::doneWithProvider)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(Size.grid)) {
        Text(if (new) "Create your account" else "Dotbook", Modifier.semantics { heading() }, style = Type.title)
        if (new) {
            Text("You are new here. You get a journal of your own on this server.", style = Type.body)
            Labeled(
                "Username",
                username,
                { username = it },
                content = ContentType.NewUsername,
                type = KeyboardType.Email,
            )
            Labeled("Name this device", device, { device = it.take(60) })
        } else if (t.busy) Quiet("Signing in")
        Trouble(t)
        if (new)
            Btn(
                if (t.busy) "Creating" else "Create the account",
                Modifier.fillMaxWidth(),
                primary = true,
                enabled = !t.busy,
            ) {
                if (username.isNotBlank()) finish(username.trim())
            }
        if (!t.busy) Btn("Back", quiet = true, onClick = session::doneWithProvider)
    }
}

@Composable
internal fun rememberBrowser(session: Session): (String) -> Unit {
    val uris = LocalUriHandler.current
    return { url ->
        try {
            uris.openUri(url)
        } catch (_: IllegalArgumentException) {
            session.say("No browser was found on this phone.")
        }
    }
}

@Composable
private fun signedInAs(before: String, username: String, after: String) = buildAnnotatedString {
    append(before)
    withStyle(Type.strong.toSpanStyle()) { append(username) }
    append(after)
}

/** Gives the first account its name and password. */
@Composable
private fun Claim(session: Session, address: String, t: Trying, onDone: () -> Unit) {
    var server by remember { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf(session.account?.username.orEmpty()) }
    val fresh = remember { Fresh() }
    var device by rememberSaveable { mutableStateOf(Session.phoneName) }
    fun go() {
        if (server.isEmpty() || username.isBlank()) {
            t.problem = "Fill in the server password and a username."
            return
        }
        t.problem = fresh.problem(server)
        if (t.problem.isEmpty())
            t.go(
                address,
                "That is not the server's password.",
                { session.claim(address, server, username.trim(), fresh.first, device) },
            ) {
                onDone()
            }
    }
    Column(verticalArrangement = Arrangement.spacedBy(Size.grid)) {
        Text("Set up your account", Modifier.semantics { heading() }, style = Type.title)
        Text(
            "Choose the username and password you will sign in with from now on. The journal and devices on this server stay as they are.",
            style = Type.body,
        )
        Labeled(
            "Server password",
            server,
            { server = it },
            "The one from DOTBOOK_PASSWORD. It is needed only this once.",
            secret = true,
        )
        Labeled("Username", username, { username = it }, content = ContentType.NewUsername, type = KeyboardType.Email)
        FreshFields(fresh, go = if (session.hasJournal && !session.alone) ::go else null)
        if (!session.hasJournal || session.alone) Labeled("Name this device", device, { device = it.take(60) })
        Trouble(t)
        Btn(
            if (t.busy) "Setting up" else "Set up the account",
            Modifier.fillMaxWidth(),
            primary = true,
            enabled = !t.busy,
            onClick = ::go,
        )
    }
}

/** The account in the settings. */
@Composable
fun AccountLine(session: Session, onChange: () -> Unit) {
    val me = session.account
    var open by remember { mutableStateOf(false) }
    if (me == null) {
        Quiet("Shown when the server is in reach.", Modifier.padding(vertical = Size.grid / 2))
        return
    }
    Row(Modifier.padding(vertical = Size.grid / 2), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
        Text(
            if (me.username.isEmpty())
                buildAnnotatedString {
                    append("Your journal has no username yet. Everyone signs in with the server's password.")
                }
            else signedInAs("Signed in as ", me.username, "."),
            Modifier.weight(1f),
            style = Type.body,
        )
        if (me.password) Btn(if (me.username.isEmpty()) "Set up" else "Change password") { open = true }
    }
    val browse = rememberBrowser(session)
    if (me.username.isNotEmpty()) {
        Hairline()
        Row(Modifier.padding(vertical = Size.grid / 2), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
            Text(
                "Sign in with a passkey instead of a password. Opens the browser, where you add them.",
                Modifier.weight(1f),
                style = Type.body,
            )
            Btn("Passkeys") { browse(session.address + "/settings") }
        }
    }
    if (me.admin && me.username.isNotEmpty()) {
        Hairline()
        Row(Modifier.padding(vertical = Size.grid / 2), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
            Text(
                "Invite people, and manage who has an account. Opens in the browser.",
                Modifier.weight(1f),
                style = Type.body,
            )
            Btn("People") { browse(session.address + "/people") }
        }
    }
    var deleting by remember { mutableStateOf(false) }
    if (me.username.isNotEmpty()) {
        Hairline()
        if (me.admin)
            Quiet(
                "You are the admin of this server, so your account can't be deleted.",
                Modifier.padding(vertical = Size.grid / 2),
            )
        else
            Row(
                Modifier.padding(vertical = Size.grid / 2),
                Arrangement.spacedBy(Space.m),
                Alignment.CenterVertically,
            ) {
                Text("Delete your account on this server.", Modifier.weight(1f), style = Type.body)
                Btn("Delete account", danger = true) { deleting = true }
            }
    }
    if (deleting) Sheet({ deleting = false }) { DeleteAccount(session, me) { deleting = false } }
    // Kept while the sheet is open, because the account gets its name before the sheet has closed.
    val claiming = remember(open) { me.username.isEmpty() }
    if (open)
        Sheet({ open = false }) {
            if (claiming)
                Claim(session, session.address, rememberTrying()) {
                    open = false
                    session.say("Your account is set up")
                    onChange()
                }
            else
                ChangePassword(session, me.username) {
                    open = false
                    onChange()
                }
        }
}

@Composable
internal fun DeleteAccount(session: Session, me: Account, onDone: () -> Unit) {
    var password by remember { mutableStateOf("") }
    var keep by remember { mutableStateOf(true) }
    val t = rememberTrying()
    fun go() {
        t.problem = if (me.password && password.isEmpty()) "Fill in your password." else ""
        if (t.problem.isEmpty())
            t.go(session.address, work = { session.deleteAccount(password, keep) }) {
                if (keep) session.say("Your account was deleted. Your journal is only on this phone now.")
                onDone()
            }
    }
    Column(verticalArrangement = Arrangement.spacedBy(Size.grid)) {
        Text("Delete your account?", Modifier.semantics { heading() }, style = Type.title)
        Text(
            "All your devices stop syncing at once. For 14 days you can take it back by signing in. Then the server erases the account and its journal.",
            style = Type.body,
        )
        Column {
            Text("The journal on this phone", style = Type.body)
            Choice(keep, listOf(Triple(true, "Keep it", null), Triple(false, "Erase it", null)), 0.dp) { keep = it }
            Quiet(
                if (keep) "You go on with it here, without a server."
                else "Nothing stays here. Copies on your other devices stay until you sign out there."
            )
        }
        if (me.password)
            Labeled(
                "Your password",
                password,
                { password = it },
                content = ContentType.Password,
                secret = true,
                go = ::go,
            )
        Trouble(t)
        Btn(
            if (t.busy) "Deleting" else "Delete account",
            Modifier.fillMaxWidth(),
            danger = true,
            enabled = !t.busy,
            onClick = ::go,
        )
    }
}

/** Instead of signing in to an account that was deleted. */
@Composable
internal fun Left(
    session: Session,
    address: String,
    left: Leaving,
    t: Trying,
    password: String,
    device: String,
    onDone: () -> Unit,
) {
    var sure by remember { mutableStateOf(false) }
    val stays = remember { session.has(left) }
    Column(verticalArrangement = Arrangement.spacedBy(Size.grid)) {
        Text(
            if (sure) "Erase it now?" else "You deleted this account",
            Modifier.semantics { heading() },
            style = Type.title,
        )
        Text(
            if (!sure)
                "It is erased on ${dayLabel(session.dayOf(left.until), session.today)}. Until then you can have it back, with everything in it."
            else
                "The account and its journal go from the server, and this can't be undone." +
                    if (stays) " What is on this phone stays here." else "",
            style = Type.body,
        )
        Trouble(t)
        if (sure) {
            Btn("Erase it now", Modifier.fillMaxWidth(), danger = true, enabled = !t.busy) {
                t.go(address, LATE, { session.eraseNow(address, left) }) {
                    t.left = null
                    session.say("Your account was erased")
                    onDone()
                }
            }
            Btn("Back", Modifier.fillMaxWidth(), quiet = true, enabled = !t.busy) { sure = false }
        } else {
            Btn("Restore my account", Modifier.fillMaxWidth(), primary = true, enabled = !t.busy) {
                t.go(address, LATE, { session.stay(address, left, password, device) }) {
                    t.left = null
                    onDone()
                }
            }
            Btn("Erase it now", Modifier.fillMaxWidth(), enabled = !t.busy) { sure = true }
            Btn("Not now", Modifier.fillMaxWidth(), quiet = true, enabled = !t.busy) {
                t.left = null
                onDone()
            }
        }
    }
}

private const val LATE = "That took too long. Sign in again."

@Composable
private fun ChangePassword(session: Session, username: String, onDone: () -> Unit) {
    var current by remember { mutableStateOf("") }
    val fresh = remember { Fresh() }
    var keep by remember { mutableStateOf(false) }
    val t = rememberTrying()
    fun go() {
        t.problem = if (current.isEmpty()) "Fill in your current password." else fresh.problem()
        if (t.problem.isEmpty())
            t.go(
                session.address,
                "Your current password is not right.",
                { session.changePassword(username, current, fresh.first, keep) },
            ) {
                session.say(
                    if (keep) "Your password was changed"
                    else "Your password was changed, and your other devices were signed out"
                )
                onDone()
            }
    }
    Column(verticalArrangement = Arrangement.spacedBy(Size.grid)) {
        Text("Change password", Modifier.semantics { heading() }, style = Type.title)
        Labeled("Current password", current, { current = it }, content = ContentType.Password, secret = true)
        FreshFields(fresh, go = ::go)
        Row(
            Modifier.fillMaxWidth().heightIn(min = Size.row).toggleable(keep, role = Role.Checkbox) { keep = it },
            Arrangement.spacedBy(Space.s),
            Alignment.CenterVertically,
        ) {
            Checkbox(
                keep,
                null,
                colors =
                    CheckboxDefaults.colors(
                        checkedColor = palette.pen,
                        checkmarkColor = palette.onPen,
                        uncheckedColor = palette.ink2,
                    ),
            )
            Text("Keep my other devices signed in", style = Type.body)
        }
        Trouble(t)
        Btn(
            if (t.busy) "Changing" else "Change password",
            Modifier.fillMaxWidth(),
            primary = true,
            enabled = !t.busy,
            onClick = ::go,
        )
    }
}
