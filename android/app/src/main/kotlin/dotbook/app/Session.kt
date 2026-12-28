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

    /** The journal is encrypted, and this phone has no key. */
    locked("Locked"),

    /** This phone has a key, but the journal isn't encrypted. */
    opened("Encryption is off"),
    blocked("No network access"),

    /** The journal is only on this phone. */
    alone("Only on this phone");

    /** Nothing syncs until the person does something about it. */
    val trouble
        get() = this != synced && this != syncing && this != offline && this != alone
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

/** How the app looks on this phone, or a widget. */
data class Look(
    val theme: Theme = Theme.auto,
    val size: TextSize = TextSize.normal,
    val dots: Boolean = true,
    val compact: Boolean = false,
)

/** This phone has the journal of [username], which is empty when the account has no name yet. */
class OtherAccount(val username: String) : java.io.IOException("another account")

/** Signed in, but the journal on this phone hasn't been added to the one that the account has. */
class Joining(val username: String, internal val finish: () -> Unit, internal val leave: () -> Unit)

/** The link that the browser comes back with: a [ticket], or an [error]. [key] is a box from a [Handoff]. */
class Back(val ticket: String, val error: String, val key: String = "")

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

/** Whose journal this is, the journal itself, and what the screens watch. */
class Session(
    private val context: Context,
    private val file: String = SqlDisk.FILE,
    private val box: KeyBox = PhoneKeyBox,
) {
    /** Goes along in Android's backup, with the journal. See res/xml/backup.xml. */
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)

    /**
     * What another phone must not get: the sign-in, the key, and this phone's name in the stamps of its edits. After a
     * backup was restored this is empty, and the person signs in again.
     */
    private val own = context.getSharedPreferences("phone", Context.MODE_PRIVATE)

    init {
        // Versions before Android's backup had it all in one file.
        if (prefs.contains(TOKEN)) {
            own.edit(commit = true) {
                for (k in OWN) prefs.getString(k, null)?.let { putString(k, it) }
                putBoolean(PLANNED, true)
            }
            prefs.edit(commit = true) {
                putString(HOME, SERVER)
                if (prefs.contains(KEY)) putBoolean(HAD_KEY, true)
                for (k in OWN) remove(k)
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var version by mutableIntStateOf(0)
    private var disk: SqlDisk? = null
    private var syncer: Syncer? = null

    /** null until the local copy has been read. */
    var journal by mutableStateOf<Journal?>(null)
        private set

    /** Whether this phone has a journal, with or without a server. */
    var hasJournal by mutableStateOf(prefs.contains(HOME))
        private set

    /** The journal is only on this phone. */
    var alone by mutableStateOf(prefs.getString(HOME, null) == PHONE)
        private set

    var today by mutableStateOf(LocalDate.now().toString())
    var state by mutableStateOf(if (alone) SyncState.alone else SyncState.syncing)
        private set

    /** When this phone and the server last had the same journal. 0 before the first time. */
    var syncedAt by mutableLongStateOf(prefs.getLong(SYNCED, 0))
        internal set

    var notice by mutableStateOf<Notice?>(null)
    /** Each phone has its own. Kept when signing out. */
    var look by mutableStateOf(savedLook())
        private set

    /** When to remind about reviews. null until the person has chosen. Each phone has its own. */
    var remind by mutableStateOf(prefs.getString(REMIND, null)?.let { r -> Remind.entries.find { it.name == r } })
        private set

    /** Whether Android lets the reminders through. */
    var canNotify by mutableStateOf(Reminders.allowed(context))
        private set

    /** A review that a reminder was tapped for, until the screens have opened it. */
    var goTo by mutableStateOf<String?>(null)

    /** An entry that was pressed on the home screen, until the screens have opened it. Empty for only today's page. */
    var goToItem by mutableStateOf<String?>(null)

    /** The habits widget was pressed, and the screens have not shown the habits yet. */
    var goToHabits by mutableStateOf(false)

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
                    prefs.getBoolean(SEALED, false),
                    prefs.getLong(SHELVED, 0),
                )
            }
        )
        internal set

    val http
        get() = Http(address, own.getString(TOKEN, "").orEmpty())

    fun say(text: String, undo: Undo? = null) {
        notice = Notice(text, undo)
    }

    fun dayOf(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().toString()

    private fun savedLook(of: String = "") =
        Look(
            Theme.entries.find { it.name == prefs.getString(of + THEME, null) } ?: Theme.auto,
            TextSize.entries.find { it.name == prefs.getString(of + TEXT_SIZE, null) } ?: TextSize.normal,
            prefs.getBoolean(of + DOTS, true),
            prefs.getBoolean(of + COMPACT, false),
        )

    private fun save(choice: Look, of: String = "") = prefs.edit {
        putString(of + THEME, choice.theme.name)
        putString(of + TEXT_SIZE, choice.size.name)
        putBoolean(of + DOTS, choice.dots)
        putBoolean(of + COMPACT, choice.compact)
    }

    fun lookLike(choice: Look) {
        save(choice)
        look = choice
    }

    /** Each widget has a look of its own, whatever the app's is. */
    fun widgetLook(id: Int) = savedLook("widget$id.")

    fun widgetLooksLike(id: Int, choice: Look) {
        save(choice, "widget$id.")
        HomePage.refreshAll(context, this)
    }

    fun widgetIsGone(id: Int) = prefs.edit {
        for (key in listOf(THEME, TEXT_SIZE, DOTS, COMPACT)) remove("widget$id.$key")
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
        if (!hasJournal || !choice.isTime(now) || !Reminders.allowed(context)) return
        val due = (journal ?: load()).reviewsToRemind(choice.dayFor(now))
        val told = prefs.getStringSet(REMINDED, null).orEmpty()
        due.filter { it !in told }.forEach { Reminders.show(context, it) }
        prefs.edit { putStringSet(REMINDED, due.toSet()) }
    }

    /** Takes back reminders for reviews that were done since, here or on another device. */
    fun tidyReminders() {
        if (hasJournal) (journal ?: loaded)?.let { j -> Reminders.clear(context) { j.review(it).done != null } }
    }

    private var opening: Thread? = null

    fun open() {
        if (!hasJournal || journal != null || opening != null) return
        planOnce()
        opening =
            thread(name = "open") {
                val j = load()
                main.post {
                    opening = null
                    use(j)
                }
            }
    }

    /** Android's backup brings the journal and the choices to a new phone, but not the work that was planned. */
    private fun planOnce() {
        if (own.getBoolean(PLANNED, false)) return
        if (!alone) SyncWork.regularly(context)
        remind?.let { Reminders.plan(context, it) }
        own.edit { putBoolean(PLANNED, true) }
    }

    /** What the stamps of edits made here end in. A phone that isn't signed in makes up a name. */
    private fun deviceName(): String =
        own.getString(DEVICE, null) ?: randomId().also { own.edit(commit = true) { putString(DEVICE, it) } }

    /** The screens and the background work share one store, whichever asks first. */
    @Volatile private var loaded: Journal? = null

    @Synchronized
    private fun load(): Journal =
        loaded
            ?: run {
                val d = SqlDisk(context, file).also { disk = it }
                Journal(Store(Clock(deviceName()), d, alone)).also {
                    loaded = it
                    it.store.subscribe { HomePage.refreshAll(context, this) }
                }
            }

    /** null when there is none. Runs in the background. */
    fun journalNow(): Journal? = if (hasJournal) journal ?: load() else null

    /** From the home screen. Runs in the background. */
    fun setDone(id: String, done: Boolean) {
        val j = journalNow() ?: return
        if (j.item(id)?.kind != Kind.task) return // deleted or changed since the widget was drawn
        j.setDone(id, done)
        SyncWork.soon(context, onlyIf = !visible && !alone)
    }

    /** From the home screen, as [setDone]. */
    fun tickHabit(id: String, day: String, on: Boolean) {
        val j = journalNow() ?: return
        if (j.habits().none { it.id == id } || j.ticked(id, day) == on) return // removed or ticked meanwhile
        j.tick(id, day, on)
        SyncWork.soon(context, onlyIf = !visible && !alone)
    }

    private fun use(j: Journal) {
        if (journal != null || !hasJournal) return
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
        hasJournal = true
        alone = state == SyncState.alone
        this.today = today
        this.state = state
        use(j)
    }

    // ---- sync ----

    @Volatile private var visible = false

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
        if (alone) {
            thread { eraseOld(j) }
            return
        }
        if (syncer != null || address.isEmpty()) return
        syncer =
            Syncer(j.store, Door(http), ::met) { s ->
                    if (s == SyncState.synced) eraseOld(j)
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
        main.post { if (hasJournal) syncedAt = now }
    }

    fun syncNow() {
        syncer?.nudge()
    }

    /** One exchange from the background. Returns false when it should be tried again. */
    fun syncOnce(): Boolean {
        if (!hasJournal || alone) return true
        val j = journal ?: load()
        return try {
            exchange(j.store, Door(http))
            met()
            eraseOld(j)
            true
        } catch (_: SignInNeeded) {
            true
        } catch (e: Refused) {
            e.reason == "sealed" || e.reason == "not_sealed" // waits for the person
        } catch (_: Exception) {
            false
        }
    }

    // ---- an encrypted journal ----

    /** The key of the journal, on a phone that has opened it. */
    @Volatile private var key: ByteArray? = own.getString(KEY, null)?.let(box::open)

    /**
     * There was a key, and this phone can't open it any more, or got the journal from a backup. Until the person
     * unlocks it again, nothing is sent.
     */
    @Volatile private var lost = prefs.getBoolean(HAD_KEY, false) && key == null
    private var wrong: ByteArray? = null // a key that the server didn't take, so that it isn't sent again

    val hasKey
        get() = key != null

    private fun keep(k: ByteArray?) {
        val closed = k?.let(box::close)
        prefs.edit(commit = true) { if (closed == null) remove(HAD_KEY) else putBoolean(HAD_KEY, true) }
        own.edit(commit = true) { if (closed == null) remove(KEY) else putString(KEY, closed) }
        key = k
        lost = false
    }

    /** Encrypts for as long as this phone has a key, whatever the server says about the journal. */
    inner class Door(private val http: Http) : Link {
        override fun sync(meta: Meta, changes: List<Pending>, proof: String): SyncReply {
            if (!own.contains(TOKEN)) throw SignInNeeded() // from a backup
            if (lost) throw Refused("sealed")
            fun send() = (key?.let { SealedLink(http, Seal(it)) } ?: http).sync(meta, changes)
            return try {
                send()
            } catch (e: Refused) {
                val k = key
                if (e.reason != "sealed" || k == null || k === wrong) throw e
                try {
                    http.prove(k) // this phone signed in again
                } catch (_: SignInNeeded) {
                    wrong = k
                    throw e
                }
                send()
            }
        }

        override fun wait(meta: Meta) = http.wait(meta)

        fun letGo() = http.letGo()
    }

    /**
     * Opens the journal with its password or the recovery code. [next] is a password to lock it with from now on: the
     * account's, where it has one.
     */
    fun unlock(password: String?, code: String, next: String? = null) {
        val link = http
        val got = if (password != null) link.keyByPassword(password) else link.keyByCode(code)
        if (next != null)
            link.relock(got, if (password != null) By.password else By.recovery, next, kdfForJournal(link))
        link.prove(got.key)
        keep(got.key)
        syncer?.nudge()
    }

    /** The journal has the account's password, or one of its own if the account has none. */
    private fun kdfForJournal(link: Http) = account?.takeIf { it.password }?.let { link.kdfOf(it.username) } ?: newKdf()

    /** Goes on without encryption, after it was turned off on another device. */
    fun dropKey() {
        keep(null)
        syncer?.nudge()
    }

    /**
     * Checks a password before the person is shown a code to write down. For a [newKey] it is the one that signs in.
     */
    fun checkPassword(password: String, newKey: Boolean = false) {
        val me = account ?: return
        if (me.sealed && !(newKey && me.password)) http.keyByPassword(password)
        else if (me.password) http.checkPassword(me.username, password)
    }

    /**
     * [password] is the account's, or for an account without one a password for the journal. A journal that is
     * encrypted already gets a new key.
     */
    fun encrypt(password: String, code: String) = replace { link, store ->
        val own = account?.let { it.sealed && !it.password } == true
        val new = NewKey(newJournalKey(), password, code, kdfForJournal(link))
        link.move(store, Door(link), if (own) link.keyByPassword(password).secret else new.secret(), new)
        keep(new.key)
    }

    fun decrypt(password: String) = replace { link, store ->
        link.move(store, Door(link), link.keyByPassword(password).secret, null)
        keep(null)
    }

    /** Goes on with an empty journal when nothing opens the encrypted one. The server keeps that for a month. */
    fun startAgain(password: String) = replace { link, _ ->
        link.shelve(account?.takeIf { it.password }?.let { link.secretFor(it.username, password) }.orEmpty())
        keep(null)
    }

    /** Goes back to it with its recovery code, and locks it with [password]. */
    fun bringBack(code: String, password: String) {
        val got = http.shelvedKey(code)
        replace { link, store ->
            link.unshelve(store, Door(link), got, password, kdfForJournal(link))
            keep(got.key)
        }
    }

    /** Runs something that replaces the journal on the server, with the usual sync out of the way. */
    private fun replace(work: (Http, Store) -> Unit) {
        val store = (journal ?: load()).store
        main.post {
            syncer?.stop()
            syncer = null
        }
        try {
            work(http, store)
        } finally {
            whoAmI()
            main.post { if (visible) startSync() }
        }
    }

    fun changePassword(username: String, current: String, password: String, keep: Boolean) {
        val link = http
        // The same password opens the journal, unless it was reset since.
        val k = if (account?.sealed == true && !link.keyInfo().own) link.keyByPassword(current).key else null
        link.changePassword(username, current, password, keep, k)
    }

    private var erased = ""

    /** The server does this, unless it can't tell what was deleted from an encrypted journal, or there is none. */
    @Synchronized
    private fun eraseOld(j: Journal) {
        val now = LocalDate.now().toString()
        if ((key == null && !alone) || erased == now) return
        erased = now
        j.erase(System.currentTimeMillis() - 30L * 24 * 3600 * 1000)
    }

    // ---- files ----

    /** Writes all of the journal to a file that the person chose. Runs in the background, like [readFile]. */
    fun saveTo(file: android.net.Uri) {
        val text = export((journal ?: load()).store)
        // "wt" also empties a file that was there and is longer.
        (context.contentResolver.openOutputStream(file, "wt") ?: throw java.io.IOException("no file")).use {
            it.write(text.toByteArray())
        }
    }

    fun readFile(file: android.net.Uri): List<Rec> {
        val bytes =
            (context.contentResolver.openInputStream(file) ?: throw java.io.IOException("no file")).use { from ->
                val out = java.io.ByteArrayOutputStream()
                val piece = ByteArray(1 shl 16)
                while (true) {
                    val n = from.read(piece)
                    if (n < 0) break
                    out.write(piece, 0, n)
                    if (out.size() > BIGGEST_FILE) throw NotAnExport()
                }
                out.toByteArray()
            }
        return readExport(bytes.decodeToString())
    }

    /** Android leaves an app out of its backup, without a word, when it has more than this. */
    fun tooBigForBackup(): Boolean =
        listOf(file, "$file-wal").sumOf { context.getDatabasePath(it).length() } > ANDROID_BACKUP

    // ---- starting and ending ----

    /** A journal without a server. */
    fun startAlone() {
        if (hasJournal) return
        doneWithProvider()
        prefs.edit(commit = true) { putString(HOME, PHONE) }
        alone = true
        hasJournal = true
        state = SyncState.alone
        open()
        remind?.let { Reminders.plan(context, it) }
        HomePage.refreshAll(context, this)
    }

    /** Asks the server whose journal this is. Runs off the main thread, like all of these. */
    fun whoAmI() {
        runCatching { http.whoAmI() }.getOrNull()?.let(::remember)
    }

    private fun remember(a: Account) {
        if (!own.contains(TOKEN)) return // signed out meanwhile
        prefs.edit(commit = true) {
            putString(ACCOUNT, a.id)
            putString(USERNAME, a.username)
            putBoolean(ADMIN, a.admin)
            putBoolean(PASSWORD, a.password)
            putBoolean(SEALED, a.sealed)
            putLong(SHELVED, a.shelved)
        }
        main.post {
            if (!hasJournal) return@post
            account = a
            HomePage.refreshAll(context, this)
        }
    }

    /** Without a username, for a server from before accounts. */
    fun signIn(address: String, username: String?, password: String, device: String) =
        enter(Http(address), password) {
            if (username == null) it.signInWithServerPassword(password, device)
            else it.signIn(username, password, device)
        }

    fun claim(address: String, serverPassword: String, username: String, password: String, device: String) {
        val base = Http.cleanAddress(address)
        enter(if (hasJournal && base == this.address) http else Http(base)) {
            it.claim(serverPassword, username, password, device)
        }
    }

    /** Set when the browser has come back from the sign-in provider, until the screens are done with it. */
    var back by mutableStateOf<Back?>(null)
        private set

    /** The server that the sign-in provider was opened for. */
    val backFor: String
        get() = own.getString(PROOF_FOR, "").orEmpty()

    /** Starts signing in at the provider, and returns the page to open. Android may stop the app meanwhile. */
    fun toProvider(address: String): String = toBrowser(address, null)

    /** The same for a passkey. It also opens an encrypted journal, if it was allowed to. */
    fun toPasskey(address: String): String = toBrowser(address, Handoff.start())

    private fun toBrowser(address: String, handoff: Handoff?): String {
        val proof = newProof()
        val link = Http(address)
        val name = context.packageName
        val page = if (handoff == null) link.providerPage(name, proof) else link.passkeyPage(name, proof, handoff)
        own.edit(commit = true) {
            if (handoff == null) remove(HANDOFF) else putString(HANDOFF, box.close(handoff.toBytes()))
            putString(PROOF, proof)
            putString(PROOF_FOR, link.base)
        }
        return page
    }

    /** Any app or page can open such a link, so it counts only while a sign-in is under way. */
    fun cameBack(link: android.net.Uri) {
        if (link.scheme != context.packageName || link.path != "/provider" || !own.contains(PROOF)) return
        fun sent(name: String) = link.getQueryParameter(name).orEmpty()
        back = Back(sent("ticket"), sent("error"), sent("key"))
    }

    fun doneWithProvider() {
        own.edit {
            remove(PROOF)
            remove(PROOF_FOR)
            remove(HANDOFF)
        }
        back = null
    }

    /** Returns a suggestion for a username when there is no account yet, and null once signed in. */
    fun fromProvider(ticket: String, device: String, username: String = ""): String? {
        val link = Http(backFor)
        return when (val a = link.fromProvider(ticket, own.getString(PROOF, "").orEmpty(), device, username)) {
            is NewHere -> a.suggestion
            is SignedIn -> {
                val handoff = own.getString(HANDOFF, null)
                val k = handoff?.let(box::open)?.let(Handoff::from)?.open(back?.key.orEmpty())
                enter(link, journalKey = k) { a }
                if (handoff != null && a.account?.sealed == true && key == null && !alone)
                    say("That passkey can sign in, but was not allowed to open your journal.")
                null
            }
        }
    }

    private fun enter(
        link: Http,
        password: String? = null,
        journalKey: ByteArray? = null,
        by: (Http) -> SignedIn,
    ) {
        val s = by(link)
        val a = s.account
        val had = account
        // Signing in to another account over a journal that is here would send that journal to it.
        val joins = alone
        if (hasJournal && !joins && !(if (a != null) a.mayTakeOver(had) else had == null || had.admin)) {
            runCatching { Http(link.base, s.token).signOut() }
            throw OtherAccount(had?.username.orEmpty())
        }
        if (joins && Http(link.base, s.token).wait(Meta(cursor = -1)) > 0) {
            val ask =
                Joining(
                    a?.username.orEmpty(),
                    { settle(link, s, password, journalKey, true) },
                    { runCatching { Http(link.base, s.token).signOut() } },
                )
            main.post { joining = ask }
        } else settle(link, s, password, journalKey, joins)
    }

    /** Set when the account has a journal already, until the person has said whether to add this phone's to it. */
    var joining by mutableStateOf<Joining?>(null)
        private set

    /** Runs in the background. */
    fun join(yes: Boolean) {
        val j = joining ?: return
        main.post { joining = null }
        if (yes) j.finish() else j.leave()
    }

    private fun settle(link: Http, s: SignedIn, password: String?, journalKey: ByteArray?, joins: Boolean) {
        val a = s.account
        val before = http.takeIf { hasJournal && !joins && address == link.base }
        if (joins) (journal ?: load()).store.join()
        own.edit(commit = true) {
            putString(TOKEN, s.token)
            putString(DEVICE, s.device)
            putBoolean(PLANNED, true)
        }
        prefs.edit(commit = true) {
            putString(ADDRESS, link.base)
            putString(HOME, SERVER)
        }
        if (a?.sealed == true)
            runCatching {
                val now = http
                val k = journalKey ?: password?.takeIf { !now.keyInfo().own }?.let { now.keyByPassword(it).key }
                if (k != null) {
                    now.prove(k)
                    keep(k)
                }
            } // if not, the app asks for the password again
        main.post {
            hasJournal = true
            alone = false
            state = SyncState.syncing
            syncer?.stop()
            syncer = null
            if (journal == null) open() else startSync()
            SyncWork.regularly(context)
            // Or this phone would be in the list of devices twice.
            before?.let { thread { runCatching { it.signOut() } } }
            remind?.let { Reminders.plan(context, it) }
        }
        a?.let(::remember)
    }

    /**
     * Deletes the account on the server. To [keep] the journal here, all of it has to be here first, because the
     * server's copy goes too.
     */
    fun deleteAccount(password: String, keep: Boolean) {
        val me = account ?: return
        val link = http
        if (keep) exchange((journal ?: load()).store, Door(link))
        link.leave(me, password)
        if (keep) goOnAlone() else main.post { signOut() }
    }

    /** Takes back that the account was deleted. */
    fun stay(address: String, left: Leaving, password: String?, device: String) =
        enter(Http(address), password?.ifEmpty { null }) { it.stay(left, device) }

    /** Whether the journal here is the one of an account that was deleted. */
    fun has(left: Leaving) = hasJournal && !alone && account?.id == left.account

    /** What is on this phone stays, if it has the journal of that account. */
    fun eraseNow(address: String, left: Leaving) {
        Http(address).eraseNow(left)
        if (has(left)) goOnAlone()
    }

    private fun goOnAlone() {
        prefs.edit(commit = true) {
            putString(HOME, PHONE)
            forgetAccount()
        }
        own.edit(commit = true) {
            remove(TOKEN)
            remove(KEY)
        }
        key = null
        lost = false
        (journal ?: load()).store.part()
        main.post {
            syncer?.stop()
            syncer = null
            SyncWork.stop(context)
            account = null
            syncedAt = 0
            alone = true
            state = SyncState.alone
        }
    }

    private fun android.content.SharedPreferences.Editor.forgetAccount() {
        for (k in listOf(HAD_KEY, SYNCED, ACCOUNT, USERNAME, ADMIN, PASSWORD, SEALED, SHELVED)) remove(k)
    }

    /** Also erases the journal from this phone. Without a server that is all there is of it. */
    fun signOut() {
        val link = http
        if (!alone) thread { runCatching { link.signOut() } }
        syncer?.stop()
        syncer = null
        SyncWork.stop(context)
        Reminders.plan(context, Remind.off)
        Reminders.clear(context) { true }
        goTo = null
        goToItem = null
        goToHabits = false
        own.edit(commit = true) {
            remove(TOKEN)
            remove(DEVICE)
            remove(KEY)
        }
        prefs.edit(commit = true) {
            remove(HOME)
            remove(REMINDED)
            forgetAccount()
        }
        key = null
        lost = false
        disk?.close()
        context.deleteDatabase(file)
        journal = null
        loaded = null
        hasJournal = false
        alone = false
        erased = ""
        account = null
        syncedAt = 0
        HomePage.refreshAll(context, this)
    }

    companion object {
        private const val HOME = "home"
        private const val PHONE = "phone"
        private const val SERVER = "server"
        private const val PLANNED = "planned"
        private const val HAD_KEY = "hadKey"
        private const val ADDRESS = "address"
        private const val TOKEN = "token"
        private const val DEVICE = "device"
        private const val ACCOUNT = "account"
        private const val USERNAME = "username"
        private const val ADMIN = "admin"
        private const val PASSWORD = "password"
        private const val SEALED = "sealed"
        private const val SHELVED = "shelved"
        private const val KEY = "key"
        private const val PROOF = "proof"
        private const val PROOF_FOR = "proofFor"
        private const val HANDOFF = "handoff"
        private const val THEME = "theme"
        private const val TEXT_SIZE = "textSize"
        private const val DOTS = "dots"
        private const val COMPACT = "compact"
        private const val REMIND = "remind"
        private const val REMINDED = "reminded"
        private const val SYNCED = "synced"
        private val OWN = listOf(TOKEN, DEVICE, KEY, PROOF, PROOF_FOR, HANDOFF)
        private const val BIGGEST_FILE = 100 shl 20
        private const val ANDROID_BACKUP = 25L shl 20
        val phoneName: String
            get() = Build.MODEL ?: "Android phone"
    }
}

/** While the app is on screen: sends changes at once and hears about others within a second or so. */
class Syncer(
    private val store: Store,
    private val link: Session.Door,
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
                    val before = store.meta
                    val same = link.wait(before) == before.cursor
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
                    is Refused ->
                        when (e.reason) {
                            "full" -> SyncState.full
                            "sealed" -> SyncState.locked
                            "not_sealed" -> SyncState.opened
                            else -> SyncState.refused
                        }
                    else -> SyncState.offline
                }
            )
            val wait = minOf(60, 2 shl minOf(fails++, 5)).toLong()
            runCatching { pushes.schedule(::run, wait, java.util.concurrent.TimeUnit.SECONDS) }
        }
    }
}
