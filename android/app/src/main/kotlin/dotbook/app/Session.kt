package dotbook.app

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dotbook.core.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Executors
import kotlin.concurrent.thread

enum class SyncState(val label: String) {
    synced("Synced"),
    syncing("Syncing"),
    offline("Offline"),
    signin("Sign in again"),
    refused("Sync problem"),
    full("Journal is full"),
    blocked("No network access");

    /** Nothing syncs until the person does something about it. */
    val trouble
        get() = this == signin || this == refused || this == full || this == blocked
}

enum class Theme(val label: String) {
    auto("Auto"),
    light("Light"),
    dark("Dark"),
}

enum class TextSize(val label: String, val scale: Float) {
    small("Small", .9f),
    normal("Normal", 1f),
    large("Large", 1.15f),
}

/** How the app looks on this phone. */
data class Look(
    val theme: Theme = Theme.auto,
    val size: TextSize = TextSize.normal,
    val dots: Boolean = true,
    val compact: Boolean = false,
)

/** This phone has the journal of [username], which is empty when the account has no name yet. */
class OtherAccount(val username: String) : java.io.IOException("another account")

/** The link that the sign-in provider's page ends with: a [ticket], or an [error]. */
class Back(val ticket: String, val error: String)

class Notice(val text: String, val undo: Undo?)

class App : Application() {
    val session by lazy { Session(this) }

    override fun onCreate() {
        super.onCreate()
        session.open()
    }
}

val Context.session
    get() = (applicationContext as App).session

/** Who is signed in, their journal, and what the screens watch. */
class Session(private val context: Context, private val file: String = SqlDisk.FILE) {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private var version by mutableIntStateOf(0)
    private var disk: SqlDisk? = null
    private var syncer: Syncer? = null

    /** null until the local copy has been read. */
    var journal by mutableStateOf<Journal?>(null)
        private set

    var signedIn by mutableStateOf(prefs.contains(TOKEN))
        private set

    var today by mutableStateOf(LocalDate.now().toString())
    var state by mutableStateOf(SyncState.syncing)
        private set

    /** When this phone and the server last had the same journal. 0 before the first time. */
    var syncedAt by mutableLongStateOf(prefs.getLong(SYNCED, 0))
        internal set

    var notice by mutableStateOf<Notice?>(null)
    /** Each phone has its own. Kept when signing out. */
    var look by
        mutableStateOf(
            Look(
                Theme.entries.find { it.name == prefs.getString(THEME, null) } ?: Theme.auto,
                TextSize.entries.find { it.name == prefs.getString(TEXT_SIZE, null) } ?: TextSize.normal,
                prefs.getBoolean(DOTS, true),
                prefs.getBoolean(COMPACT, false),
            )
        )
        private set

    /** When to remind about reviews. null until the person has chosen. Each phone has its own. */
    var remind by mutableStateOf(prefs.getString(REMIND, null)?.let { r -> Remind.entries.find { it.name == r } })
        private set

    /** Whether Android lets the reminders through. */
    var canNotify by mutableStateOf(Reminders.allowed(context))
        private set

    /** A review that a reminder was tapped for, until the screens have opened it. */
    var goTo by mutableStateOf<String?>(null)
    val address: String
        get() = prefs.getString(ADDRESS, "").orEmpty()

    /** Whose journal this is. null when a server from before accounts was the last one that answered. */
    var account by
        mutableStateOf(
            prefs.getString(ACCOUNT, null)?.let {
                Account(
                    it,
                    prefs.getString(USERNAME, "").orEmpty(),
                    prefs.getBoolean(ADMIN, false),
                    prefs.getBoolean(PASSWORD, true),
                )
            }
        )
        internal set

    val http
        get() = Http(address, prefs.getString(TOKEN, "").orEmpty())

    fun say(text: String, undo: Undo? = null) {
        notice = Notice(text, undo)
    }

    fun dayOf(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().toString()

    fun lookLike(choice: Look) {
        prefs.edit {
            putString(THEME, choice.theme.name)
            putString(TEXT_SIZE, choice.size.name)
            putBoolean(DOTS, choice.dots)
            putBoolean(COMPACT, choice.compact)
        }
        look = choice
    }

    fun remindAt(choice: Remind) {
        prefs.edit { putString(REMIND, choice.name) }
        remind = choice
        Reminders.plan(context, choice)
        checkNotify()
    }

    fun checkNotify() {
        canNotify = Reminders.allowed(context)
    }

    /** Shows the reminders that are due, each only once. Runs in the background. */
    fun remindOnce(now: LocalDateTime) {
        val choice = remind ?: return
        if (!signedIn || !choice.isTime(now) || !Reminders.allowed(context)) return
        val due = (journal ?: load()).reviewsToRemind(choice.dayFor(now))
        val told = prefs.getStringSet(REMINDED, null).orEmpty()
        due.filter { it !in told }.forEach { Reminders.show(context, it) }
        prefs.edit { putStringSet(REMINDED, due.toSet()) }
    }

    /** Takes back reminders for reviews that were done since, here or on another device. */
    fun tidyReminders() {
        if (signedIn) (journal ?: loaded)?.let { j -> Reminders.clear(context) { j.review(it).done != null } }
    }

    private var opening: Thread? = null

    fun open() {
        if (!signedIn || journal != null || opening != null) return
        opening =
            thread(name = "open") {
                val j = load()
                main.post {
                    opening = null
                    use(j)
                }
            }
    }

    /** The screens and the background work share one store, whichever asks first. */
    @Volatile private var loaded: Journal? = null

    @Synchronized
    private fun load(): Journal =
        loaded
            ?: run {
                val d = SqlDisk(context, file).also { disk = it }
                Journal(Store(Clock(prefs.getString(DEVICE, "new")!!), d)).also { loaded = it }
            }

    private fun use(j: Journal) {
        if (journal != null || !signedIn) return
        // Reading this number while drawing makes the drawing depend on it.
        j.onRead = { version }
        j.store.subscribe { mine ->
            if (Looper.myLooper() == Looper.getMainLooper()) version++ else main.post { version++ }
            if (mine) syncer?.nudge()
        }
        journal = j
        if (visible) startSync()
    }

    /** For tests and previews. */
    fun useForTest(j: Journal, today: String, state: SyncState = SyncState.synced) {
        signedIn = true
        this.today = today
        this.state = state
        use(j)
    }

    // ---- sync ----

    private var visible = false

    fun shown() {
        visible = true
        today = LocalDate.now().toString()
        checkNotify()
        startSync()
    }

    fun hidden() {
        visible = false
        syncer?.stop()
        syncer = null
        tidyReminders()
        SyncWork.soon(context, onlyIf = (journal?.store?.waiting ?: 0) > 0)
    }

    private fun startSync() {
        val j = journal ?: return
        if (syncer != null || address.isEmpty()) return
        syncer =
            Syncer(j.store, http, ::met) { s ->
                    val now =
                        if (s == SyncState.offline && HomeNetwork.blocks(context, address)) SyncState.blocked else s
                    main.post { state = now }
                }
                .also { it.start() }
        if (account?.username.isNullOrEmpty()) thread { whoAmI() }
    }

    /** This phone and the server have the same journal now. Called off the main thread. */
    private fun met() {
        val now = System.currentTimeMillis()
        prefs.edit { putLong(SYNCED, now) }
        main.post { if (signedIn) syncedAt = now }
    }

    fun syncNow() {
        syncer?.nudge()
    }

    /** One exchange from the background. Returns false when it should be tried again. */
    fun syncOnce(): Boolean {
        if (!signedIn) return true
        val store = (journal ?: load()).store
        return try {
            exchange(store, http)
            met()
            true
        } catch (_: SignInNeeded) {
            true
        } catch (_: Exception) {
            false
        }
    }

    // ---- signing in and out ----

    /** Asks the server whose journal this is. Runs off the main thread, like all of these. */
    fun whoAmI() {
        runCatching { http.whoAmI() }.getOrNull()?.let(::remember)
    }

    private fun remember(a: Account) {
        if (!prefs.contains(TOKEN)) return // signed out meanwhile
        prefs.edit(commit = true) {
            putString(ACCOUNT, a.id)
            putString(USERNAME, a.username)
            putBoolean(ADMIN, a.admin)
            putBoolean(PASSWORD, a.password)
        }
        main.post { if (signedIn) account = a }
    }

    /** Without a username, for a server from before accounts. */
    fun signIn(address: String, username: String?, password: String, device: String) =
        enter(Http(address)) {
            if (username == null) it.signInWithServerPassword(password, device)
            else it.signIn(username, password, device)
        }

    fun claim(address: String, serverPassword: String, username: String, password: String, device: String) {
        val base = Http.cleanAddress(address)
        enter(if (signedIn && base == this.address) http else Http(base)) {
            it.claim(serverPassword, username, password, device)
        }
    }

    /** Set when the browser has come back from the sign-in provider, until the screens are done with it. */
    var back by mutableStateOf<Back?>(null)
        private set

    /** The server that the sign-in provider was opened for. */
    val backFor: String
        get() = prefs.getString(PROOF_FOR, "").orEmpty()

    /** Starts signing in at the provider, and returns the page to open. Android may stop the app meanwhile. */
    fun toProvider(address: String): String {
        val proof = newProof()
        val link = Http(address)
        val page = link.providerPage(context.packageName, proof)
        prefs.edit(commit = true) {
            putString(PROOF, proof)
            putString(PROOF_FOR, link.base)
        }
        return page
    }

    /** Any app or page can open such a link, so it counts only while a sign-in is under way. */
    fun cameBack(link: android.net.Uri) {
        if (link.scheme != context.packageName || link.path != "/provider" || !prefs.contains(PROOF)) return
        back = Back(link.getQueryParameter("ticket").orEmpty(), link.getQueryParameter("error").orEmpty())
    }

    fun doneWithProvider() {
        prefs.edit {
            remove(PROOF)
            remove(PROOF_FOR)
        }
        back = null
    }

    /** Returns a suggestion for a username when there is no account yet, and null once signed in. */
    fun fromProvider(ticket: String, device: String, username: String = ""): String? {
        val link = Http(backFor)
        return when (val a = link.fromProvider(ticket, prefs.getString(PROOF, "").orEmpty(), device, username)) {
            is NewHere -> a.suggestion
            is SignedIn -> {
                enter(link) { a }
                null
            }
        }
    }

    private fun enter(link: Http, by: (Http) -> SignedIn) {
        val s = by(link)
        val a = s.account
        val had = account
        // Signing in to another account over a journal that is here would send that journal to it.
        if (signedIn && !(if (a != null) a.mayTakeOver(had) else had == null || had.admin)) {
            runCatching { Http(link.base, s.token).signOut() }
            throw OtherAccount(had?.username.orEmpty())
        }
        prefs.edit(commit = true) {
            putString(ADDRESS, link.base)
            putString(TOKEN, s.token)
            putString(DEVICE, s.device)
        }
        main.post {
            signedIn = true
            state = SyncState.syncing
            syncer?.stop()
            syncer = null
            if (journal == null) open() else startSync()
            SyncWork.regularly(context)
            remind?.let { Reminders.plan(context, it) }
        }
        a?.let(::remember)
    }

    fun signOut() {
        val link = http
        thread { runCatching { link.signOut() } }
        syncer?.stop()
        syncer = null
        SyncWork.stop(context)
        Reminders.plan(context, Remind.off)
        Reminders.clear(context) { true }
        goTo = null
        prefs.edit(commit = true) {
            remove(TOKEN)
            remove(DEVICE)
            remove(REMINDED)
            remove(SYNCED)
            remove(ACCOUNT)
            remove(USERNAME)
            remove(ADMIN)
            remove(PASSWORD)
        }
        disk?.close()
        context.deleteDatabase(file)
        journal = null
        loaded = null
        signedIn = false
        account = null
        syncedAt = 0
    }

    companion object {
        private const val ADDRESS = "address"
        private const val TOKEN = "token"
        private const val DEVICE = "device"
        private const val ACCOUNT = "account"
        private const val USERNAME = "username"
        private const val ADMIN = "admin"
        private const val PASSWORD = "password"
        private const val PROOF = "proof"
        private const val PROOF_FOR = "proofFor"
        private const val THEME = "theme"
        private const val TEXT_SIZE = "textSize"
        private const val DOTS = "dots"
        private const val COMPACT = "compact"
        private const val REMIND = "remind"
        private const val REMINDED = "reminded"
        private const val SYNCED = "synced"
        val phoneName: String
            get() = Build.MODEL ?: "Android phone"
    }
}

/** While the app is on screen: sends changes at once and hears about others within a second or so. */
class Syncer(
    private val store: Store,
    private val link: Http,
    private val met: () -> Unit,
    private val changed: (SyncState) -> Unit,
) {
    private val pushes = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var stopped = false
    @Volatile private var ok = false
    private var fails = 0
    private lateinit var listener: Thread

    fun start() {
        pushes.execute(::run)
        listener =
            thread(name = "listen") {
                while (!stopped) try {
                    if (!ok) {
                        Thread.sleep(1000)
                        continue
                    }
                    val before = store.meta.cursor
                    val same = link.wait(before) == before
                    if (stopped) continue
                    if (!same) pushes.submit(::run).get() else if (store.waiting == 0) met()
                } catch (_: InterruptedException) {
                    return@thread
                } catch (_: Exception) {
                    ok = false
                    if (!stopped) nudge()
                }
            }
    }

    fun nudge() {
        if (!stopped) runCatching { pushes.schedule(::run, 200, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    fun stop() {
        stopped = true
        listener.interrupt()
        thread { link.letGo() }
        pushes.shutdown()
    }

    private fun run() {
        if (stopped) return
        try {
            if (store.waiting > 0) changed(SyncState.syncing)
            exchange(store, link)
            fails = 0
            ok = true
            met()
            changed(SyncState.synced)
        } catch (e: Exception) {
            ok = false
            if (stopped) return
            changed(
                when (e) {
                    is SignInNeeded -> SyncState.signin
                    is Refused -> if (e.reason == "full") SyncState.full else SyncState.refused
                    else -> SyncState.offline
                }
            )
            val wait = minOf(60, 2 shl minOf(fails++, 5)).toLong()
            runCatching { pushes.schedule(::run, wait, java.util.concurrent.TimeUnit.SECONDS) }
        }
    }
}
