package dotbook

import android.app.Application
import android.net.Uri
import android.os.Looper
import dotbook.app.KeyBox
import dotbook.app.OtherAccount
import dotbook.app.Session
import dotbook.app.SqlDisk
import dotbook.app.SyncState
import dotbook.core.*
import java.io.File
import java.net.URI
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The app's own database and sign-in, against the real server. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class PhoneTest {
    private val address = "http://127.0.0.1:18451"
    private val app
        get() = RuntimeEnvironment.getApplication()

    private lateinit var server: Process
    private val dir = kotlin.io.path.createTempDirectory("dotbook").toFile()

    @Before
    fun start() {
        val bin = File("../../build/dotbook")
        check(bin.exists()) { "build the server first: (cd server && go build -o ../build/dotbook .)" }
        server =
            ProcessBuilder(bin.path)
                .apply {
                    environment() +=
                        mapOf(
                            "DOTBOOK_DATA" to dir.path,
                            "DOTBOOK_PASSWORD" to "a long password",
                            "DOTBOOK_ADDR" to "127.0.0.1:18451",
                            "DOTBOOK_URL" to address,
                            "DOTBOOK_OIDC_ISSUER" to "http://127.0.0.1:18452",
                            "DOTBOOK_OIDC_CLIENT_ID" to "dotbook",
                            "DOTBOOK_OIDC_CLIENT_SECRET" to "x",
                            "DOTBOOK_OIDC_NAME" to "Homelab",
                        )
                    redirectErrorStream(true).redirectOutput(File(dir, "log"))
                }
                .start()
        until("server") { runCatching { URI("$address/healthz").toURL().readText() }.isSuccess }
        if (!androidx.work.WorkManager.isInitialized())
            androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build())
    }

    @After
    fun stop() {
        server.destroy()
        server.waitFor()
        dir.deleteRecursively()
    }

    private fun until(what: String, ok: () -> Boolean) {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ok()) return
            Thread.sleep(30)
        }
        fail("still waiting for $what")
    }

    @Test
    fun databaseKeepsEverything() {
        val first = Journal(Store(Clock("one"), SqlDisk(app, "a.db"))).also(Demo::fill)
        val again = Journal(Store(Clock("one"), SqlDisk(app, "a.db")))
        assertEquals(first.items().toSet(), again.items().toSet())
        assertEquals(first.store.waiting, again.store.waiting)
        val before = first.store.clock.next().take(9) // read first, or the next millisecond may begin in between
        assertTrue(again.store.clock.next() > before)
    }

    @Test
    fun aLateSyncDoesNotBringTheJournalBackAfterSignOut() {
        val disk = SqlDisk(app, "b.db")
        val journal = Journal(Store(Clock("one"), disk))
        disk.close()
        app.deleteDatabase("b.db")
        journal.also(Demo::fill)
        assertFalse(app.getDatabasePath("b.db").exists())
    }

    @Test
    fun signInLogOfflineAndCatchUp() {
        val phone = Session(app)
        phone.shown()
        phone.signIn(address, null, "a long password", "Test phone")
        until("the journal") { phone.journal != null && phone.state == SyncState.synced }
        val page = "d/" + phone.today
        phone.journal!!.add(Captured("From the phone"), Kind.task, page, phone.today)
        until("the push") { phone.journal!!.store.waiting == 0 }

        val laptop = Http(address, Http(address).signInWithServerPassword("a long password", "Laptop").token)
        val other = Journal(Store(Clock("laptop"), MemoryDisk()))
        exchange(other.store, laptop)
        assertEquals(listOf("From the phone"), other.items().map { it.text })
        other.setDone(other.items()[0].id, true)
        exchange(other.store, laptop)
        until("the news from the laptop") { phone.journal!!.items()[0].done != null }

        phone.hidden()
        phone.journal!!.add(Captured("Written with the app closed to the network"), Kind.note, page, phone.today)
        assertEquals(1, phone.journal!!.store.waiting)
        assertTrue(phone.syncOnce()) // what the background job does
        exchange(other.store, laptop)
        assertEquals(2, other.items().size)
        phone.signOut()
        until("sign-out") { !phone.hasJournal && phone.journal == null }
    }

    @Test
    fun aloneWithoutAServer() {
        server.destroy()
        val phone = Session(app)
        phone.shown()
        phone.startAlone()
        until("the journal") { phone.journal != null }
        assertEquals(SyncState.alone, phone.state)
        val page = "d/" + phone.today
        val id = phone.journal!!.add(Captured("Only here"), Kind.task, page, phone.today).id
        phone.hidden()
        assertTrue("nothing to try again", phone.syncOnce())
        assertEquals(0, phone.journal!!.store.waiting)

        val later = Session(app) // the app was closed
        assertTrue(later.hasJournal && later.alone)
        assertEquals(SyncState.alone, later.state)
        assertEquals("Only here", later.journalNow()!!.item(id)!!.text)
        later.signOut()
        assertFalse(Session(app).hasJournal)
        assertFalse(app.getDatabasePath(SqlDisk.FILE).exists())
    }

    private fun alonePhone(entry: String) =
        Session(app).also { phone ->
            phone.shown()
            phone.startAlone()
            until("the journal") { phone.journal != null }
            phone.journal!!.add(Captured(entry), Kind.note, "d/" + phone.today, phone.today)
        }

    private fun onTheServer(): Journal {
        val link = Http(address, Http(address).signInWithServerPassword("a long password", "Laptop").token)
        return Journal(Store(Clock("laptop"), MemoryDisk())).also { exchange(it.store, link) }
    }

    @Test
    fun turnOnSync() {
        val phone = alonePhone("Written alone")
        phone.signIn(address, null, "a long password", "Test phone")
        until("the push") { phone.state == SyncState.synced && phone.journal!!.store.waiting == 0 }
        assertNull(phone.joining)
        assertFalse(phone.alone)
        assertEquals(listOf("Written alone"), onTheServer().items().map { it.text })
        phone.journal!!.add(Captured("Afterwards"), Kind.note, "d/" + phone.today, phone.today)
        until("the next push") { phone.journal!!.store.waiting == 0 }
        assertEquals(2, onTheServer().items().size)
        phone.hidden()
        val later = Session(app)
        assertFalse(later.alone)
        assertEquals(2, later.journalNow()!!.items().size)
        later.signOut()
    }

    /** Two journals become one, but only when the person says so. */
    @Test
    fun turnOnSyncInAnAccountWithAJournal() {
        val laptop = Http(address, Http(address).signInWithServerPassword("a long password", "Laptop").token)
        val there = Journal(Store(Clock("laptop"), MemoryDisk()))
        there.add(Captured("On the server"), Kind.note, "d/2026-12-25", "2026-12-25")
        there.answer("w2026-12-21", 0, "From the laptop")
        exchange(there.store, laptop)

        val phone = alonePhone("Written alone")
        phone.journal!!.answer("w2026-12-21", 0, "From the phone")
        phone.signIn(address, null, "a long password", "Test phone")
        until("the question") { phone.joining != null }
        assertTrue(phone.alone)
        phone.join(false)
        until("the answer") { phone.joining == null }
        assertEquals("nothing was sent", listOf("On the server"), onTheServer().items().map { it.text })
        assertEquals(listOf("Written alone"), phone.journal!!.items().map { it.text })

        phone.signIn(address, null, "a long password", "Test phone")
        until("the question again") { phone.joining != null }
        phone.join(true)
        until("the push") { phone.state == SyncState.synced && phone.journal!!.store.waiting == 0 }
        val both = setOf("On the server", "Written alone")
        assertEquals(both, phone.journal!!.items().map { it.text }.toSet())
        assertEquals(both, onTheServer().items().map { it.text }.toSet())
        assertEquals("neither answer is lost", 1, onTheServer().conflicts().size)
        phone.signOut()
    }

    /** Makes an account that isn't the admin's. */
    private fun dana() {
        fun login(b: JsonObjectBuilder) {
            val kdf = Kdf("argon2id", 19456, 2, 1, "ab".repeat(16))
            b.put("kdf", kdf.toJson())
            b.put("secret", signInSecret("the password of dana", kdf))
        }
        val admin = Http(address).claim("a long password", "robin", "my own password", "Laptop").token
        val code =
            Http(address, admin).call("POST", "/api/admin/invites", buildJsonObject { put("note", "") }).text("code")
        Http(address)
            .call(
                "POST",
                "/api/join",
                buildJsonObject {
                    put("code", code)
                    put("username", "dana")
                    login(this)
                },
            )
    }

    private fun danasPhone(): Session {
        dana()
        val phone = Session(app)
        phone.shown()
        phone.signIn(address, "dana", "the password of dana", "Phone")
        until("the journal") { phone.journal != null && phone.state == SyncState.synced && phone.account != null }
        phone.journal!!.add(Captured("Mine"), Kind.note, "d/" + phone.today, phone.today)
        until("the push") { phone.journal!!.store.waiting == 0 }
        return phone
    }

    @Test
    fun deleteTheAccountAndKeepTheJournal() {
        val phone = danasPhone()
        assertThrows(SignInNeeded::class.java) { phone.deleteAccount("a guess", true) }
        assertFalse(phone.alone)
        phone.deleteAccount("the password of dana", true)
        until("the end of sync") { phone.alone && phone.state == SyncState.alone }
        assertNull(phone.account)
        assertEquals(0, phone.journal!!.store.waiting)
        phone.journal!!.add(Captured("Afterwards"), Kind.note, "d/" + phone.today, phone.today)
        phone.hidden()

        // Taken back, from the same phone. Nothing is there twice.
        val later = Session(app)
        later.shown()
        later.open()
        until("the journal") { later.journal != null }
        val left = assertThrows(Leaving::class.java) { later.signIn(address, "dana", "the password of dana", "Phone") }
        assertFalse(later.has(left))
        later.stay(address, left, "the password of dana", "Phone")
        until("the question") { later.joining != null }
        later.join(true)
        until("a sync") { later.state == SyncState.synced && later.journal!!.store.waiting == 0 }
        assertEquals(setOf("Mine", "Afterwards"), later.journal!!.items().map { it.text }.toSet())
        assertEquals(2, later.journal!!.items().size)
        assertEquals(emptyList<Conflict>(), later.journal!!.conflicts())
        later.signOut()
    }

    @Test
    fun deleteTheAccountAndTheJournal() {
        val phone = danasPhone()
        phone.deleteAccount("the password of dana", false)
        until("the end") { !phone.hasJournal && phone.journal == null }
        assertFalse(app.getDatabasePath(SqlDisk.FILE).exists())
    }

    /** On another device of the account, which still has the journal. */
    @Test
    fun eraseTheAccountAtOnce() {
        val phone = danasPhone()
        Http(address, Http(address).signIn("dana", "the password of dana", "Laptop").token)
            .leave(phone.account!!, "the password of dana")
        phone.journal!!.add(Captured("Too late"), Kind.note, "d/" + phone.today, phone.today)
        until("the end of the sign-in") { phone.state == SyncState.signin }
        val left = assertThrows(Leaving::class.java) { phone.signIn(address, "dana", "the password of dana", "Phone") }
        assertTrue(phone.has(left))
        phone.eraseNow(address, left)
        until("the end of sync") { phone.alone }
        assertEquals(2, phone.journal!!.items().size)
        assertThrows(SignInNeeded::class.java) { phone.signIn(address, "dana", "the password of dana", "Phone") }
        phone.signOut()
    }

    /** What Android's backup leaves out, see res/xml/backup.xml. */
    private fun asOnANewPhone() = app.getSharedPreferences("phone", 0).edit().clear().commit()

    @Test
    fun aBackupBringsTheJournalButNotTheSignIn() {
        val old = Session(app)
        old.shown()
        old.signIn(address, null, "a long password", "Old phone")
        until("the journal") { old.journal != null && old.state == SyncState.synced }
        old.journal!!.add(Captured("Before the backup"), Kind.note, "d/" + old.today, old.today)
        until("the push") { old.journal!!.store.waiting == 0 }
        old.hidden()
        val name = old.journal!!.store.clock.node
        assertFalse(app.getSharedPreferences("session", 0).all.keys.any { it in setOf("token", "device", "key") })

        asOnANewPhone()
        val new = Session(app)
        new.shown()
        new.open()
        until("the question to sign in") { new.state == SyncState.signin }
        assertEquals(listOf("Before the backup"), new.journal!!.items().map { it.text })
        assertNotEquals("two phones never share a name", name, new.journal!!.store.clock.node)
        new.journal!!.add(Captured("Before signing in"), Kind.note, "d/" + new.today, new.today)
        new.signIn(address, null, "a long password", "New phone")
        until("the push") { new.state == SyncState.synced && new.journal!!.store.waiting == 0 }
        new.signOut()
    }

    /** The restored phone knows that there was a key, so it never sends plain text. */
    @Test
    fun aBackupOfAnEncryptedJournalStaysClosed() {
        app.getSharedPreferences("session", 0).edit().putString("home", "server").putBoolean("hadKey", true).commit()
        app.getSharedPreferences("phone", 0).edit().putString("token", "x").putString("device", "abcdef").commit()
        val phone = Session(app)
        val e =
            assertThrows(Refused::class.java) {
                phone.Door(Http(address, "x")).sync(Meta(), emptyList(), "")
            }
        assertEquals("sealed", e.reason)
    }

    @Test
    fun anUpdatedAppStaysSignedIn() {
        val token = Http(address).signInWithServerPassword("a long password", "Phone")
        app.getSharedPreferences("session", 0)
            .edit()
            .putString("address", address)
            .putString("token", token.token)
            .putString("device", token.device)
            .commit()
        val phone = Session(app)
        assertTrue(phone.hasJournal && !phone.alone)
        assertNull(app.getSharedPreferences("session", 0).getString("token", null))
        phone.shown()
        phone.open()
        until("a sync") { phone.state == SyncState.synced }
        assertEquals(token.device, phone.journal!!.store.clock.node)
        phone.signOut()
    }

    @Test
    fun exportAndImport() {
        val phone = Session(app)
        phone.startAlone()
        until("the journal") { phone.journal != null }
        phone.journal!!.add(Captured("Keep me"), Kind.note, "d/" + phone.today, phone.today)
        val file = Uri.fromFile(File(dir, "export.json").apply { writeText("x".repeat(100_000)) })
        phone.saveTo(file)
        phone.signOut()
        val again = Session(app)
        again.startAlone()
        until("the journal") { again.journal != null }
        assertEquals(1, again.journal!!.store.bring(again.readFile(file)))
        assertEquals(listOf("Keep me"), again.journal!!.items().map { it.text })
        again.signOut()
    }

    /** Plays a sign-in provider where everyone is dana. */
    private fun provider(): com.sun.net.httpserver.HttpServer {
        val issuer = "http://127.0.0.1:18452"
        val keys = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val public = keys.public as java.security.interfaces.RSAPublicKey
        fun b64(b: ByteArray) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        fun number(n: java.math.BigInteger) = b64(n.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 18452), 0)
        fun answer(path: String, json: () -> String) =
            server.createContext(path) { x ->
                val out = json().toByteArray()
                x.responseHeaders["Content-Type"] = "application/json"
                x.sendResponseHeaders(200, out.size.toLong())
                x.responseBody.use { it.write(out) }
            }
        answer("/.well-known/openid-configuration") {
            """{"issuer":"$issuer","authorization_endpoint":"$issuer/authorize","token_endpoint":"$issuer/token","jwks_uri":"$issuer/keys","id_token_signing_alg_values_supported":["RS256"]}"""
        }
        answer("/keys") {
            """{"keys":[{"kty":"RSA","kid":"1","alg":"RS256","use":"sig","n":"${number(public.modulus)}","e":"${number(public.publicExponent)}"}]}"""
        }
        answer("/token") {
            val now = System.currentTimeMillis() / 1000
            val text =
                b64("""{"alg":"RS256","kid":"1"}""".toByteArray()) +
                    "." +
                    b64(
                        """{"iss":"$issuer","aud":"dotbook","sub":"7","iat":$now,"exp":${now + 60},"nonce":"$nonce","preferred_username":"dana"}"""
                            .toByteArray()
                    )
            val sign = java.security.Signature.getInstance("SHA256withRSA")
            sign.initSign(keys.private)
            sign.update(text.toByteArray())
            """{"access_token":"x","token_type":"Bearer","id_token":"$text.${b64(sign.sign())}"}"""
        }
        server.start()
        return server
    }

    private var nonce = ""

    /** What the browser does between the provider's page and the app. Returns the link that opens the app. */
    private fun browse(page: String): android.net.Uri {
        val at = android.net.Uri.parse(page)
        nonce = at.getQueryParameter("nonce")!!
        val state = android.net.Uri.encode(at.getQueryParameter("state"))
        val html = URI("$address/api/provider/callback?code=x&state=$state").toURL().readText()
        return android.net.Uri.parse(Regex("href=\"([^\"]+)\"").find(html)!!.groupValues[1])
    }

    @Test
    fun signInAtTheProvider() {
        val provider = provider()
        try {
            assertEquals("Homelab", Http(address).about()!!.provider)
            val admin = Http(address).claim("a long password", "robin", "my own password", "Laptop")
            Http(address, admin.token)
                .call(
                    "POST",
                    "/api/admin/provider",
                    kotlinx.serialization.json.Json.parseToJsonElement("""{"on":true}"""),
                )

            val phone = Session(app)
            phone.shown()
            phone.cameBack(android.net.Uri.parse("${app.packageName}:/provider?ticket=made-up"))
            assertNull("nothing was asked for", phone.back)

            phone.cameBack(browse(phone.toProvider(address)))
            assertEquals("dana", phone.fromProvider(phone.back!!.ticket, "Phone"))
            assertEquals(
                "taken",
                assertThrows(Refused::class.java) { phone.fromProvider(phone.back!!.ticket, "Phone", "robin") }.reason,
            )
            // Android may have stopped the app while the browser was open.
            val restarted = Session(app)
            restarted.cameBack(
                android.net.Uri.parse(
                    "${app.packageName}:/provider?ticket=" + android.net.Uri.encode(phone.back!!.ticket)
                )
            )
            restarted.shown()
            assertNull(restarted.fromProvider(restarted.back!!.ticket, "Phone", "dana"))
            restarted.doneWithProvider()
            until("the journal") { restarted.journal != null && restarted.state == SyncState.synced }
            assertEquals("dana", restarted.account!!.username)
            assertFalse(restarted.account!!.password)
            assertEquals(restarted.account, Session(app).account)

            // The phone has robin's journal, which must not end up with dana.
            restarted.account = Account("someone", "robin", false)
            restarted.cameBack(browse(restarted.toProvider(address)))
            assertThrows(OtherAccount::class.java) { restarted.fromProvider(restarted.back!!.ticket, "Phone") }

            // Another phone can't use the ticket, because it lacks the proof.
            val ticket = browse(restarted.toProvider(address)).getQueryParameter("ticket")!!
            assertThrows(SignInNeeded::class.java) { Http(address).fromProvider(ticket, newProof(), "Thief") }
            restarted.signOut()
        } finally {
            provider.stop(0)
        }
    }

    @Test
    fun accountOnThePhone() {
        val phone = Session(app)
        phone.shown()
        phone.signIn(address, null, "a long password", "Test phone")
        until("the account") { phone.account?.username == "" && phone.state == SyncState.synced }
        val page = "d/" + phone.today
        phone.journal!!.add(Captured("Written before the account had a name"), Kind.task, page, phone.today)
        until("the push") { phone.journal!!.store.waiting == 0 }

        // Setting it up keeps this phone and the others signed in.
        val laptop = Http(address, Http(address).signInWithServerPassword("a long password", "Laptop").token)
        assertThrows(SignInNeeded::class.java) {
            phone.claim(address, "not it", "Robin", "my own password", "Test phone")
        }
        assertEquals(
            "bad_login",
            assertThrows(Refused::class.java) {
                    phone.claim(address, "a long password", "no spaces", "my own password", "Test phone")
                }
                .reason,
        )
        phone.claim(address, "a long password", "Robin", "my own password", "Test phone")
        until("the name") { phone.account?.username == "robin" }
        assertEquals("robin", laptop.whoAmI()?.username)
        assertEquals(
            "username_needed",
            assertThrows(SignInNeeded::class.java) {
                    Http(address).signInWithServerPassword("a long password", "Old app")
                }
                .reason,
        )

        // A new password signs this phone out when another device sets it. What it writes waits for the next sign-in.
        assertEquals(
            "wrong_password",
            assertThrows(SignInNeeded::class.java) {
                    laptop.changePassword("robin", "not it", "a second password", false)
                }
                .reason,
        )
        laptop.changePassword("robin", "my own password", "a second password", false)
        phone.journal!!.add(Captured("Written while signed out"), Kind.task, page, phone.today)
        until("being signed out") { phone.state == SyncState.signin }
        assertThrows(SignInNeeded::class.java) { phone.signIn(address, "robin", "my own password", "Test phone") }

        // The phone has robin's journal, which must not end up in another account.
        val robin = phone.account!!
        phone.account = Account("someone", "dana", false)
        assertEquals(
            "dana",
            assertThrows(OtherAccount::class.java) { phone.signIn(address, "robin", "a second password", "Test phone") }
                .username,
        )
        phone.account = robin
        phone.signIn(address, "robin", "a second password", "Test phone")
        until("the catch-up") { phone.state == SyncState.synced && phone.journal!!.store.waiting == 0 }
        val other = Journal(Store(Clock("laptop"), MemoryDisk()))
        exchange(other.store, laptop)
        assertEquals(2, other.items().size)
        assertEquals(robin, Session(app).account)
        phone.signOut()
        assertNull(phone.account)
        assertNull(Session(app).account)
    }

    /** Robolectric has no hardware to keep a key in. */
    private object OpenBox : KeyBox {
        override fun close(key: ByteArray) = key.toHexString()

        override fun open(box: String) = box.hexToByteArray()
    }

    private val own = "violet kettle harbor sunrise"

    @Test
    fun encryptedJournal() {
        val phone = Session(app, box = OpenBox)
        phone.shown()
        phone.claim(address, "a long password", "robin", own, "Test phone")
        until("the journal") { phone.journal != null && phone.state == SyncState.synced }
        val page = "d/" + phone.today
        phone.journal!!.add(Captured("Only for my own eyes"), Kind.note, page, phone.today)
        until("the push") { phone.journal!!.store.waiting == 0 }

        assertThrows(SignInNeeded::class.java) { phone.checkPassword("not it") }
        phone.checkPassword(own)
        val code = newRecoveryCode()
        phone.encrypt(own, code)
        until("encryption") { phone.account?.sealed == true && phone.state == SyncState.synced }
        val seen = phone.http.call("GET", "/api/export").toString()
        assertTrue(seen, "\"type\":\"x\"" in seen && "my own eyes" !in seen)
        assertEquals(1, phone.journal!!.items().size)

        // Another device needs the password, and then sees everything. This phone hears from it at once.
        val laptop = Http(address, Http(address).signIn("robin", own, "Laptop").token)
        val other = Journal(Store(Clock("laptop"), MemoryDisk()))
        assertEquals("sealed", assertThrows(Refused::class.java) { exchange(other.store, laptop) }.reason)
        val key = laptop.keyByPassword(own).key
        laptop.prove(key)
        val link = SealedLink(laptop, Seal(key))
        exchange(other.store, link)
        assertEquals(listOf("Only for my own eyes"), other.items().map { it.text })
        other.add(Captured("From the laptop"), Kind.note, page, phone.today)
        exchange(other.store, link)
        until("the news from the laptop") { phone.journal!!.items().size == 2 }

        // The app finds its key again after a restart. A new password goes on opening the journal.
        val again = Session(app, "again.db", OpenBox)
        assertTrue(again.syncOnce())
        phone.changePassword("robin", own, "copper lantern orchard window", true)
        assertArrayEquals(key, laptop.keyByPassword("copper lantern orchard window").key)
        assertArrayEquals(key, laptop.keyByCode(code).key)

        // Signing in on a phone opens the journal with the same password.
        phone.signOut()
        until("sign-out") { phone.journal == null }
        phone.signIn(address, "robin", "copper lantern orchard window", "Test phone")
        until("the journal again") { phone.journal?.items()?.size == 2 && phone.state == SyncState.synced }

        // Turned off elsewhere: nothing leaves this phone until the person agrees.
        laptop.move(other.store, link, laptop.keyByPassword("copper lantern orchard window").secret, null)
        phone.journal!!.add(Captured("Not for the server"), Kind.note, page, phone.today)
        until("the question") { phone.state == SyncState.opened }
        assertFalse("Not for the server" in laptop.call("GET", "/api/export").toString())
        phone.dropKey()
        until("the push") { phone.state == SyncState.synced && phone.journal!!.store.waiting == 0 }
        phone.encrypt("copper lantern orchard window", newRecoveryCode())
        until("encryption") { phone.account?.sealed == true && phone.state == SyncState.synced }
        phone.decrypt("copper lantern orchard window")
        until("decryption") { phone.account?.sealed == false && phone.state == SyncState.synced }
        exchange(other.store, laptop)
        assertEquals(3, other.items().size)
        phone.signOut()
    }

    @Test
    fun anEncryptedJournalOpensOnlyWithItsKey() {
        val phone = Session(app, "locked.db", OpenBox)
        phone.shown()
        phone.claim(address, "a long password", "robin", own, "Test phone")
        until("the account") { phone.account != null && phone.state == SyncState.synced }
        val laptop = Http(address, Http(address).signIn("robin", own, "Laptop").token)
        val code = newRecoveryCode()
        val key = NewKey(newJournalKey(), own, code, laptop.kdfOf("robin"))
        laptop.move(Store(Clock("laptop"), MemoryDisk()), laptop, key.secret(), key)
        phone.journal!!.add(Captured("Written while locked"), Kind.note, "d/" + phone.today, phone.today)
        until("the lock") { phone.state == SyncState.locked }
        assertTrue(phone.syncOnce()) // the background job doesn't keep trying
        assertThrows(SignInNeeded::class.java) { phone.unlock("not it", "") }
        assertThrows(Mistyped::class.java) { phone.unlock(null, "1234") }
        phone.unlock(null, code)
        until("the push") { phone.state == SyncState.synced && phone.journal!!.store.waiting == 0 }

        // A key that this phone can't read any more doesn't make it go on without encryption.
        val moved =
            object : KeyBox {
                override fun close(key: ByteArray) = ""

                override fun open(box: String): ByteArray? = null
            }
        val restored = Session(app, "locked.db", moved)
        val e = assertThrows(Refused::class.java) { restored.Door(restored.http).sync(Meta(), emptyList()) }
        assertEquals("sealed", e.reason)
        phone.signOut()
    }

    @Test
    fun newKeyAndNoKey() {
        val phone = Session(app, "again.db", OpenBox)
        phone.shown()
        phone.claim(address, "a long password", "robin", own, "Test phone")
        until("the account") { phone.account != null && phone.state == SyncState.synced }
        val page = "d/" + phone.today
        phone.journal!!.add(Captured("Before the loss"), Kind.note, page, phone.today)
        phone.encrypt(own, newRecoveryCode())
        until("encryption") { phone.account?.sealed == true && phone.state == SyncState.synced }
        val laptop = Http(address, Http(address).signIn("robin", own, "Laptop").token)
        val old = laptop.keyByPassword(own).key
        laptop.prove(old)

        // The laptop is stolen. The new key shuts it out.
        phone.checkPassword(own, newKey = true)
        val code = newRecoveryCode()
        phone.encrypt(own, code)
        until("the new key") { phone.state == SyncState.synced }
        val stolen = Journal(Store(Clock("laptop"), MemoryDisk()))
        assertEquals("sealed", assertThrows(Refused::class.java) { exchange(stolen.store, laptop) }.reason)
        assertThrows(SignInNeeded::class.java) { laptop.prove(old) }

        // Nothing opens the journal any more: go on without it, until the code turns up.
        phone.signOut()
        until("sign-out") { phone.journal == null }
        val other = Session(app, "other.db", OpenBox)
        other.shown()
        val changed = "granite pepper meadow whistle"
        reset("robin", changed)
        other.signIn(address, "robin", changed, "Other phone")
        until("the lock") { other.state == SyncState.locked }
        other.startAgain(changed)
        until("an empty journal") { other.state == SyncState.synced && (other.account?.shelved ?: 0) > 0 }
        assertEquals(0, other.journal!!.items().size)
        other.journal!!.add(Captured("In the empty journal"), Kind.note, page, other.today)
        assertThrows(SignInNeeded::class.java) { other.bringBack(newRecoveryCode(), changed) }
        other.bringBack(code, changed)
        until("both journals") {
            other.state == SyncState.synced && other.journal!!.items().size == 2 && other.journal!!.store.waiting == 0
        }
        until("the account") { other.account?.sealed == true && other.account?.shelved == 0L }
        other.signOut()
    }

    /** What the link from the server's reset command does in the browser. */
    private fun reset(username: String, password: String) {
        val command =
            ProcessBuilder(File("../../build/dotbook").path, "reset", username)
                .apply { environment() += mapOf("DOTBOOK_DATA" to dir.path, "DOTBOOK_URL" to address) }
                .start()
        val said = command.inputStream.bufferedReader().readText()
        val kdf = newKdf()
        Http(address)
            .call(
                "POST",
                "/api/reset",
                buildJsonObject {
                    put("code", Regex("#([0-9A-Za-z_-]+)").find(said)!!.groupValues[1])
                    put("kdf", kdf.toJson())
                    put("secret", signInSecret(password, kdf))
                    put("device", "Browser")
                },
            )
    }

    /** A browser on this phone that has a passkey. */
    private inner class Browser(private val http: Http, private val journalKey: ByteArray) {
        private val keys =
            KeyPairGenerator.getInstance("EC")
                .apply { initialize(java.security.spec.ECGenParameterSpec("secp256r1")) }
                .generateKeyPair()
        private val id = ByteArray(16) { it.toByte() }
        private val code = Base64.getUrlEncoder().withoutPadding()
        private val plain = Base64.getEncoder()

        private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

        private fun JsonObjectBuilder.answer(kind: String, challenge: String, flags: Int, more: ByteArray): ByteArray {
            val client = """{"type":"$kind","challenge":"$challenge","origin":"$address"}""".toByteArray()
            val data = sha("127.0.0.1".toByteArray()) + byteArrayOf(flags.toByte(), 0, 0, 0, 0) + more
            put("challenge", challenge)
            put("id", code.encodeToString(id))
            put("client", plain.encodeToString(client))
            put("data", plain.encodeToString(data))
            return data + sha(client)
        }

        fun addPasskey(username: String, password: String) {
            val current = buildJsonObject { put("current", http.secretFor(username, password)) }
            val challenge = http.call("POST", "/api/passkeys/new", current)["challenge"]!!.jsonPrimitive.content
            http.call(
                "POST",
                "/api/passkeys",
                buildJsonObject {
                    answer("webauthn.create", challenge, 0x45, ByteArray(16) + byteArrayOf(0, 16) + id)
                    put("name", "Phone")
                    put("key", plain.encodeToString(keys.public.encoded))
                },
            )
        }

        /** Does what the page does, and returns the link to the app. */
        fun open(page: String): Uri {
            val sent = Uri.parse("x:/?" + page.substringAfter('#'))
            val out =
                Http(address)
                    .call(
                        "POST",
                        "/api/passkey/finish",
                        buildJsonObject {
                            val said = answer("webauthn.get", sent.getQueryParameter("challenge")!!, 5, ByteArray(0))
                            val sign = Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private) }
                            put("signature", plain.encodeToString(sign.apply { update(said) }.sign()))
                        },
                    )
            val ticket = out["ticket"]!!.jsonPrimitive.content
            return Uri.parse("${app.packageName}:/provider?ticket=$ticket&key=" + box(sent.getQueryParameter("key")!!))
        }

        private fun box(to: String): String {
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
            // The point is at the end of a SubjectPublicKeyInfo, so another point can take its place.
            val page = pair.public.encoded.takeLast(65).toByteArray()
            val theirs = pair.public.encoded.dropLast(65).toByteArray() + Base64.getUrlDecoder().decode(to)
            val shared =
                KeyAgreement.getInstance("ECDH").run {
                    init(pair.private)
                    doPhase(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirs)), true)
                    generateSecret()
                }
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(shared, "HmacSHA256")) }
            val key = mac.doFinal("dotbook handoff v1\n$to\n${code.encodeToString(page)}".toByteArray())
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, ByteArray(12)))
            return code.encodeToString(page + ByteArray(12) + cipher.doFinal(journalKey))
        }
    }

    @Test
    fun passkey() {
        val phone = Session(app, "passkey.db", OpenBox)
        phone.shown()
        phone.claim(address, "a long password", "robin", own, "Test phone")
        until("the account") { phone.account != null && phone.state == SyncState.synced }
        phone.journal!!.add(Captured("Behind a passkey"), Kind.note, "d/" + phone.today, phone.today)
        phone.encrypt(own, newRecoveryCode())
        until("encryption") { phone.account?.sealed == true && phone.state == SyncState.synced }
        assertFalse(Http(address).about()!!.passkeys)
        val laptop = Http(address, Http(address).signIn("robin", own, "Laptop").token)
        val browser = Browser(laptop, laptop.keyByPassword(own).key)
        browser.addPasskey("robin", own)
        assertTrue(Http(address).about()!!.passkeys)
        phone.signOut()
        until("sign-out") { phone.journal == null }

        val back = browser.open(phone.toPasskey(address))
        assertNull(phone.back)
        phone.cameBack(back)
        assertNull(phone.fromProvider(phone.back!!.ticket, "Phone"))
        phone.doneWithProvider()
        until("the journal") { phone.journal?.items()?.size == 1 && phone.state == SyncState.synced }
        assertEquals("robin", phone.account?.username)

        // The ticket is of no use to another app, and without the key the journal stays locked.
        phone.signOut()
        until("sign-out") { phone.journal == null }
        val stolen = browser.open(phone.toPasskey(address)).getQueryParameter("ticket")!!
        assertThrows(SignInNeeded::class.java) { Http(address).fromProvider(stolen, newProof(), "Thief") }
        val noKey = browser.open(phone.toPasskey(address)).toString().substringBefore("&key")
        phone.cameBack(Uri.parse(noKey))
        assertNull(phone.fromProvider(phone.back!!.ticket, "Phone"))
        phone.doneWithProvider()
        until("the lock") { phone.state == SyncState.locked }

        // A passkey opens it from there too, and the phone is still one device.
        phone.cameBack(browser.open(phone.toPasskey(address)))
        assertNull(phone.fromProvider(phone.back!!.ticket, "Phone"))
        phone.doneWithProvider()
        until("the journal") { phone.journal?.items()?.size == 1 && phone.state == SyncState.synced }
        until("one device") { laptop.call("GET", "/api/devices").toString().split("\"Phone\"").size == 2 }
        phone.signOut()
    }
}
