package dotbook.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dotbook.app.BuildConfig
import dotbook.app.HomeNetwork
import dotbook.app.Session
import dotbook.app.SyncState
import dotbook.app.TextSize
import dotbook.app.Theme
import dotbook.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

sealed class Route(val name: String) {
    /** null is always today, also after midnight. */
    data class Day(val day: String?) : Route("day/" + day.orEmpty())

    data class Month(val month: String?) : Route("month/" + month.orEmpty())

    data object Future : Route("future/")

    data object Topics : Route("topics/")

    data class Topic(val id: String) : Route("topic/$id")

    data object Reviews : Route("reviews/")

    data class Review(val id: String) : Route("review/$id")

    data class Migrate(val month: Boolean) : Route("migrate/" + if (month) "month" else "")

    data object Settings : Route("settings/")

    companion object {
        fun parse(s: String): Route =
            s.substringAfter('/').let { arg ->
                when (s.substringBefore('/')) {
                    "month" -> Month(arg.ifEmpty { null })
                    "future" -> Future
                    "topics" -> Topics
                    "topic" -> Topic(arg)
                    "reviews" -> Reviews
                    "review" -> Review(arg)
                    "migrate" -> Migrate(arg == "month")
                    "settings" -> Settings
                    else -> Day(arg.ifEmpty { null })
                }
            }
    }
}

private class Tab(val name: String, val icon: String, val route: Route, val owns: (Route) -> Boolean)

private val TABS =
    listOf(
        Tab("Today", Icons.today, Route.Day(null)) { it is Route.Day },
        Tab("Month", Icons.month, Route.Month(null)) { it is Route.Month },
        Tab("Future", Icons.future, Route.Future) { it == Route.Future },
        Tab("Collections", Icons.collections, Route.Topics) { it == Route.Topics || it is Route.Topic },
        Tab("Review", Icons.review, Route.Reviews) { it == Route.Reviews || it is Route.Review || it is Route.Migrate },
    )

@Composable
fun Root(session: Session) =
    DotbookTheme(session.look) {
        Box(Modifier.fillMaxSize().paper()) {
            val journal = session.journal
            if (!session.signedIn)
                Column(
                    Modifier.fillMaxSize()
                        .safeDrawingPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(Space.l, 64.dp)
                ) {
                    SignIn(session)
                }
            else if (journal != null) Shell(session, journal)
        }
    }

/** The page that the logging box writes on, and whether that is [away]: another page than the one on screen. */
private class Target(val log: String, val away: Boolean)

private fun target(route: Route, journal: Journal, today: String): Target? =
    when (route) {
        is Route.Day -> Target("d/" + (route.day ?: today), false)
        is Route.Month -> Target("m/" + (route.month ?: monthOf(today)), false)
        Route.Future -> Target("f/" + addMonths(monthOf(today), 1), true)
        is Route.Topic ->
            if (journal.collection(route.id) != null) Target("c/" + route.id, false) else Target("d/$today", true)
        is Route.Review -> Target(reviewTarget(route.id, today), true)
        is Route.Migrate -> Target(if (route.month) "m/" + monthOf(today) else "d/$today", true)
        Route.Topics,
        Route.Reviews -> Target("d/$today", true)
        Route.Settings -> null
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Shell(session: Session, journal: Journal, start: Route = Route.Day(null)) {
    val stack =
        rememberSaveable(
            saver =
                Saver(
                    { s -> ArrayList(s.map { it.name }) },
                    { l: ArrayList<String> -> l.map(Route::parse).toMutableStateList() },
                )
        ) {
            mutableStateListOf(start)
        }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var signing by remember { mutableStateOf(false) }
    val draft = rememberDraft() // kept here, so that what was typed is still there on the next page
    var writingOnPage by remember { mutableStateOf(false) }
    val route = stack.last()
    val nav = remember {
        Nav(
            { to ->
                // A tab, or the next day, month or review, replaces what is there. Anything else can be backed out of.
                val here = stack.last()
                val sideways =
                    (to is Route.Day && here is Route.Day) ||
                        (to is Route.Month && here is Route.Month) ||
                        (to is Route.Review && here is Route.Review)
                if (TABS.any { it.route == to }) {
                    stack.clear()
                    if (to != Route.Day(null)) stack += Route.Day(null)
                } else if (sideways && stack.size > 1) stack.removeAt(stack.lastIndex)
                if (stack.lastOrNull() != to) stack += to
            },
            { opened = it },
        )
    }
    val onSync: () -> Unit = { if (session.state == SyncState.signin) signing = true else nav.go(Route.Settings) }
    // From a reminder.
    LaunchedEffect(session.goTo) {
        session.goTo?.let {
            opened = null
            nav.go(Route.Review(it))
            session.goTo = null
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).onFocusChanged { writingOnPage = it.hasFocus }) {
            PageStack(stack) { shown ->
                CompositionLocalProvider(
                    LocalPageEnd provides { if (shown != Route.Settings) SettingsBtn(session, onSync) }
                ) {
                    Column {
                        TroubleLine(session, onSync)
                        when (shown) {
                            is Route.Day -> DayPages(session, journal, shown.day ?: session.today, nav)
                            is Route.Month -> MonthPage(session, journal, shown.month ?: monthOf(session.today), nav)
                            Route.Future -> FuturePage(session, journal, nav)
                            Route.Topics -> CollectionsPage(session, journal, nav)
                            is Route.Topic -> TopicPage(session, journal, shown.id, nav)
                            Route.Reviews -> ReviewHome(session, journal, nav)
                            is Route.Review -> ReviewPage(session, journal, shown.id, nav)
                            is Route.Migrate -> MigratePage(session, journal, shown.month, nav)
                            Route.Settings -> SettingsPage(session, journal)
                        }
                    }
                }
            }
            NoticeBar(
                session,
                Modifier.align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            )
        }
        // A field on the page needs the room above the keyboard more than the logging box does.
        val to = target(route, journal, session.today)
        if (to != null && !(writingOnPage && WindowInsets.isImeVisible))
            Box(
                Modifier.align(Alignment.CenterHorizontally)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .widthIn(max = Size.column)
                    .padding(horizontal = Space.s)
                    .padding(bottom = Space.s)
            ) {
                CaptureBar(session, journal, to.log, draft, to.away)
            }
        // The keyboard needs the room more than the tabs do. A floating or real keyboard takes none, so keep clear of
        // the system bar too.
        if (WindowInsets.isImeVisible)
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.ime.union(WindowInsets.navigationBars)))
        else Tabs(route, nav)
    }
    opened?.let { ItemSheet(session, journal, it) { opened = null } }
    if (signing) Sheet({ signing = false }) { SignIn(session, again = true) { signing = false } }
}

@Composable
private fun Tabs(route: Route, nav: Nav) {
    val p = palette
    Column(
        Modifier.background(p.sheet)
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
        Row(Modifier.fillMaxWidth().height(60.dp)) {
            for (t in TABS) {
                val on = t.owns(route)
                Column(
                    Modifier.weight(1f)
                        .fillMaxHeight()
                        .clickable(role = Role.Tab) { nav.go(t.route) }
                        .semantics(mergeDescendants = true) { selected = on },
                    Arrangement.Center,
                    Alignment.CenterHorizontally,
                ) {
                    PathIcon(t.icon, color = if (on) p.pen else p.ink2)
                    Text(
                        t.name,
                        color = if (on) p.pen else p.ink2,
                        maxLines = 1,
                        softWrap = false,
                        autoSize = TextAutoSize.StepBased(9.sp, Type.small.fontSize, .5.sp),
                        style = if (on) Type.small.copy(fontWeight = Type.title.fontWeight) else Type.small,
                    )
                }
            }
        }
    }
}

/** Settings, on every page. Says with a dot when the server is out of reach or needs something. */
@Composable
private fun SettingsBtn(session: Session, onClick: () -> Unit) {
    val p = palette
    val offline = session.state == SyncState.offline
    Box {
        IconBtn(Icons.settings, "Settings. ${session.state.label}", onClick = onClick)
        if (offline || session.state.trouble)
            Box(
                Modifier.align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 4.dp)
                    .size(10.dp)
                    .background(if (offline) p.page else p.red, CircleShape)
                    .border(2.dp, if (offline) p.ink2 else p.red, CircleShape)
            )
    }
}

/** Sync has stopped until the person does something, which is the one state worth a line of its own. */
@Composable
private fun TroubleLine(session: Session, onClick: () -> Unit) {
    if (!session.state.trouble) return
    Text(
        session.state.label,
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.l, vertical = Space.s),
        color = palette.red,
        style = Type.small,
    )
}

@Composable
fun NoticeBar(session: Session, modifier: Modifier = Modifier) {
    val n = session.notice ?: return
    val p = palette
    LaunchedEffect(n) {
        delay(if (n.undo != null) 7000 else 4000)
        if (session.notice === n) session.notice = null
    }
    Row(
        modifier
            .padding(Space.m)
            .clip(RoundedCornerShape(Radius.control))
            .background(p.ink)
            .heightIn(min = 48.dp)
            .padding(horizontal = Space.l)
            .semantics { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(Space.l),
        Alignment.CenterVertically,
    ) {
        Text(n.text, Modifier.weight(1f, fill = false), color = p.page, style = Type.body)
        n.undo?.let { undo ->
            Text(
                "Undo",
                Modifier.clickable(role = Role.Button) {
                        undo()
                        session.notice = null
                    }
                    .padding(vertical = Space.m),
                color = p.page,
                style = Type.strong,
            )
        }
    }
}

/** Only the capture bar, above the keyboard. */
@Composable
fun QuickCapture(session: Session, start: String, onDone: () -> Unit) =
    DotbookTheme(session.look) {
        val journal = session.journal
        Box(
            Modifier.fillMaxSize()
                .clickable(
                    remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    null,
                    onClickLabel = "Close",
                    onClick = onDone,
                )
                .safeDrawingPadding(),
            Alignment.BottomCenter,
        ) {
            if (journal != null)
                Box(
                    Modifier.padding(Space.s)
                        .widthIn(max = Size.column)
                        .clip(RoundedCornerShape(Radius.sheet))
                        .background(palette.sheet)
                        .clickable(
                            remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            null,
                        ) {}
                        .padding(Space.m)
                ) {
                    CaptureBar(
                        session,
                        journal,
                        "d/" + session.today,
                        rememberDraft(start),
                        focus = true,
                        onDone = onDone,
                    )
                }
        }
    }

@Composable
fun SignIn(session: Session, again: Boolean = false, onDone: () -> Unit = {}) {
    var address by rememberSaveable { mutableStateOf(session.address) }
    var password by remember { mutableStateOf("") }
    var device by rememberSaveable { mutableStateOf(Session.phoneName) }
    var problem by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var blocked by remember { mutableStateOf(false) }
    fun connect() {
        scope.launch {
            var answered = false
            problem =
                withContext(Dispatchers.IO) {
                    try {
                        session.signIn(address, password, device)
                        ""
                    } catch (_: SignInNeeded) {
                        answered = true
                        "That password is not right."
                    } catch (_: TooManyTries) {
                        answered = true
                        "Too many tries. Wait half a minute, then try again."
                    } catch (e: java.net.UnknownHostException) {
                        "No server was found at that address."
                    } catch (e: java.net.ConnectException) {
                        "Nothing answered at that address. Check it, and the port if it has one."
                    } catch (e: java.net.SocketTimeoutException) {
                        "The server took too long to answer."
                    } catch (e: javax.net.ssl.SSLException) {
                        "The server's certificate could not be checked."
                    } catch (e: Exception) {
                        e.message ?: "The server did not answer."
                    }
                }
            blocked =
                problem.isNotEmpty() &&
                    !answered &&
                    withContext(Dispatchers.IO) { HomeNetwork.blocks(context, Http.cleanAddress(address)) }
            if (blocked) problem = BLOCKED
            busy = false
            if (problem.isEmpty()) onDone()
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { connect() }
    fun go() {
        if (address.isBlank() || password.isEmpty() || busy) return
        busy = true
        problem = ""
        blocked = false
        scope.launch {
            if (withContext(Dispatchers.IO) { HomeNetwork.blocks(context, Http.cleanAddress(address)) })
                ask.launch(HomeNetwork.PERMISSION)
            else connect()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Text(if (again) "Sign in again" else "Dotbook", style = if (again) Type.title else Type.display)
        if (!again)
            Text("Your journal lives on your own server. Enter its address to connect this phone.", style = Type.body)
        Column {
            Text("Server address", Modifier.padding(bottom = Space.xs), style = Type.body)
            Field(
                address,
                { address = it },
                "Server address",
                hint = "journal.example.com",
                options =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Next,
                    ),
            )
            if (address.trim().startsWith("http://", ignoreCase = true))
                Quiet(
                    "Without https, others on the network could read your journal and password.",
                    Modifier.padding(top = Space.xs),
                    palette.red,
                )
        }
        Column {
            Text("Password", Modifier.padding(bottom = Space.xs), style = Type.body)
            Field(
                password,
                { password = it },
                "Password",
                Modifier.semantics { contentType = androidx.compose.ui.autofill.ContentType.Password },
                secret = true,
                options = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                actions = androidx.compose.foundation.text.KeyboardActions(onGo = { go() }),
            )
        }
        Column {
            Text("Name this device", Modifier.padding(bottom = Space.xs), style = Type.body)
            Field(device, { device = it.take(60) }, "Name this device")
        }
        if (problem.isNotEmpty())
            Text(
                problem,
                Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                color = palette.red,
                style = Type.body,
            )
        if (blocked) Btn("Open Android settings", Modifier.fillMaxWidth()) { HomeNetwork.openSettings(context) }
        Btn(
            if (busy) "Signing in" else "Sign in",
            Modifier.fillMaxWidth(),
            primary = true,
            enabled = !busy,
            onClick = ::go,
        )
    }
}

private const val BLOCKED =
    "Android is keeping Dotbook off your home network. In Android's settings for Dotbook, open Permissions and allow Nearby devices."
private val SYNC_TEXT =
    mapOf(
        SyncState.synced to "Everything is on the server.",
        SyncState.syncing to "Syncing now.",
        SyncState.offline to "The server is out of reach. Changes are saved here and will be sent.",
        SyncState.signin to "This device needs to sign in again. Changes are saved here.",
        SyncState.refused to "The server refused a change. Update the server, then try again.",
        SyncState.blocked to
            "Android is keeping Dotbook off your home network, where your server is. Changes are saved here.",
    )

private class DeviceRow(val id: String, val name: String, val seen: Long)

@Composable
fun SettingsPage(session: Session, journal: Journal) {
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<DeviceRow>?>(null) }
    var me by remember { mutableStateOf("") }
    var server by remember { mutableStateOf("") }
    var leaving by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // After two refusals Android no longer shows the question, so its settings are the only way left.
    val ask =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) session.syncNow() else HomeNetwork.openSettings(context)
        }
    suspend fun load() =
        withContext(Dispatchers.IO) {
            runCatching {
                val o = session.http.call("GET", "/api/devices")
                val v = session.http.call("GET", "/api/me").text("version")
                withContext(Dispatchers.Main) {
                    me = o.text("this")
                    devices =
                        o["devices"]!!
                            .jsonArray
                            .map { it.jsonObject }
                            .map { DeviceRow(it.text("id"), it.text("name"), it["seen"]!!.jsonPrimitive.long) }
                    server = v
                }
            }
        }
    LaunchedEffect(session.state) { load() }
    val waiting = journal.store.waiting
    fun changes(verb: Pair<String, String>) =
        if (waiting == 1) "1 change ${verb.first}" else "$waiting changes ${verb.second}"
    PageFrame(session, journal) {
        Title("Settings")
        Panel("Sync") {
            Row(Modifier.padding(vertical = Space.m), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
                Text(
                    SYNC_TEXT[session.state]!! + if (waiting > 0) " ${changes("waiting" to "waiting")}." else "",
                    Modifier.weight(1f),
                    style = Type.body,
                )
                if (session.state == SyncState.blocked)
                    Btn("Allow access", primary = true) { ask.launch(HomeNetwork.PERMISSION) }
                else Btn("Sync now") { session.syncNow() }
            }
        }
        Panel("Look", "Only on this phone.") {
            val look = session.look
            Setting("Theme", look.theme, Theme.entries.map { it to it.label }) {
                session.lookLike(look.copy(theme = it))
            }
            Hairline()
            Setting("Text size", look.size, TextSize.entries.map { it to it.label }) {
                session.lookLike(look.copy(size = it))
            }
            Hairline()
            Setting("Paper", look.dots, listOf(true to "Dots", false to "Plain")) {
                session.lookLike(look.copy(dots = it))
            }
        }
        Panel("Journal", "The same on all your devices.") {
            Setting("Week starts on", journal.firstWeekday, listOf(6 to "Saturday", 0 to "Sunday", 1 to "Monday")) {
                journal.setFirstWeekday(it)
            }
            Hairline()
            Setting("Times", journal.hours24, listOf(false to "3:30 PM", true to "15:30")) { journal.setHours24(it) }
        }
        ReminderSettings(session)
        Panel("Devices") {
            if (devices == null) Quiet("Shown when the server is in reach.", Modifier.padding(vertical = Space.m))
            devices.orEmpty().forEachIndexed { n, d ->
                if (n > 0) Hairline()
                Row(Modifier.padding(vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.name, style = Type.body)
                        Quiet(
                            if (d.id == me) "This device"
                            else "Last seen " + dayLabel(session.dayOf(d.seen), session.today)
                        )
                    }
                    if (d.id != me)
                        Btn("Sign out") {
                            scope.launch {
                                val ok =
                                    withContext(Dispatchers.IO) {
                                        runCatching { session.http.call("DELETE", "/api/devices/${d.id}") }.isSuccess
                                    }
                                session.say(
                                    if (ok) "${d.name} was signed out"
                                    else "That did not work. Try again when you are online."
                                )
                                load()
                            }
                        }
                }
            }
        }
        Btn("Sign out of this phone", Modifier.padding(top = Space.xl).fillMaxWidth(), danger = true) { leaving = true }
        Column(Modifier.padding(top = Space.m).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (session.address.isNotEmpty()) Quiet(session.address)
            Quiet("App ${BuildConfig.VERSION_NAME}" + if (server.isNotEmpty()) ", server $server" else "")
        }
    }
    if (leaving)
        Sheet({ leaving = false }) {
            Text("Sign out of this phone?", style = Type.title)
            Text(
                if (waiting > 0) "${changes("has" to "have")} not reached the server and will be lost."
                else "The copy on this phone is erased. The server keeps everything.",
                Modifier.padding(vertical = Space.m),
                style = Type.body,
            )
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s, Alignment.End)) {
                Btn("Cancel") { leaving = false }
                Btn("Sign out", danger = true) { session.signOut() }
            }
        }
}
