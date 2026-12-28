package dotbook.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.serialization.json.*

class SignInNeeded(val reason: String = "sign_in") : IOException(reason)

class ClockRefused(val now: Long) : IOException("clock")

open class Refused(val reason: String) : IOException(reason)

/** The account was deleted, and is erased for good at [until]. The [ticket] takes that back, or erases it at once. */
class Leaving(val account: String, val ticket: String, val until: Long) : IOException("leaving")

class NotFound : IOException("not found")

class TooManyTries : IOException("too many tries")

class SyncReply(
    val epoch: String,
    val now: Long,
    val cursor: Long,
    val more: Boolean,
    val reset: Boolean,
    val records: List<Rec>,
    /** When the server's clock said [now], on System.nanoTime(). null if the request took too long to tell. */
    val at: Long? = null,
    /** The server has checked that this device has the key that the journal has now. */
    val proven: Boolean = false,
)

interface Link {
    /** With a [proof], which is made from the journal's key, the server only takes and gives what is encrypted. */
    fun sync(meta: Meta, changes: List<Pending>, proof: String = ""): SyncReply

    /** Returns once the server has more than [meta] says, or after about 25 seconds. */
    fun wait(meta: Meta): Long
}

const val PROTOCOL = 1
private const val BATCH = 500

/** One full exchange: push everything, then pull until there is nothing left. */
fun exchange(store: Store, link: Link, wall: () -> Long = System::currentTimeMillis) {
    var restamped = 0
    while (true) {
        val changes = store.outgoing(BATCH)
        val reply =
            try {
                link.sync(store.meta, changes)
            } catch (e: ClockRefused) {
                if (restamped++ > 2) throw e
                store.restamp(e.now)
                continue
            }
        if (reply.reset) {
            store.startOver(reply.epoch)
            continue
        }
        // Only the request counts. Encrypting takes time too, and mostly after it, which would make this phone's
        // changes
        // look old.
        if (reply.at != null) store.clock.offset = reply.now - (wall() - (System.nanoTime() - reply.at) / 1_000_000)
        store.receive(reply.records, changes, Meta(reply.epoch, reply.cursor))
        if (!reply.more && store.waiting == 0) return
    }
}

/**
 * Whose journal a device has. The username is empty until the first account has been set up. An account that was made
 * at the sign-in provider has no [password]. The journal is encrypted when it is [sealed]. [shelved] says when an
 * encrypted journal that nobody could open is deleted, or is 0.
 */
data class Account(
    val id: String,
    val username: String,
    val admin: Boolean,
    val password: Boolean = true,
    val sealed: Boolean = false,
    val shelved: Long = 0,
) {
    /**
     * Whether a device that has the journal of [had] may sign in to this account. If not, that journal would be sent
     * here.
     */
    fun mayTakeOver(had: Account?): Boolean =
        when {
            had?.id == id -> true
            // From before accounts, or before it had a name. That journal belongs to the first account, which is the
            // admin's.
            had == null || had.username.isEmpty() -> admin
            // The server was set up from nothing again, and gets the journal back from this device.
            else -> had.username == username
        }
}

/**
 * [claimed]: the first account has a username and password. [open]: anyone may make an account. [provider]: the name of
 * another service to sign in with, or empty.
 */
class About(val claimed: Boolean, val open: Boolean, val provider: String, val passkeys: Boolean = false)

/** What signing in at the provider came to. */
sealed interface Arrived

class SignedIn(val device: String, val token: String, val account: Account?) : Arrived

/** There is no account yet for whoever signed in at the provider. */
class NewHere(val suggestion: String) : Arrived

/** Kept on the phone while the browser is open. It shows that the ticket that comes back is for this phone. */
fun newProof(): String = ByteArray(32).also(java.security.SecureRandom()::nextBytes).toHexString()

class Http(address: String, private val token: String = "") : Link {
    val base = cleanAddress(address)
    @Volatile private var held: HttpURLConnection? = null

    fun call(
        method: String,
        path: String,
        body: JsonElement? = null,
        readTimeout: Int = 30_000,
        hold: Boolean = false,
        took: (from: Long, to: Long) -> Unit = { _, _ -> },
    ): JsonObject {
        val c = URI(base + path).toURL().openConnection() as HttpURLConnection
        if (hold) held = c
        try {
            c.requestMethod = method
            c.connectTimeout = 10_000
            c.readTimeout = readTimeout
            c.instanceFollowRedirects = false
            c.setRequestProperty("Accept", "application/json")
            if (token.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $token")
            val sent = body?.toString()?.toByteArray()
            val started = System.nanoTime()
            if (sent != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(sent) }
            }
            val code = c.responseCode
            took(started, System.nanoTime())
            val text =
                (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            val out =
                runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
                    ?: throw IOException("This address does not answer like a Dotbook server ($code)")
            if (code == 200) return out
            val reason = out["error"]?.jsonPrimitive?.content.orEmpty()
            when {
                code == 401 -> throw SignInNeeded(reason)
                code == 404 -> throw NotFound()
                reason == "leaving" ->
                    throw Leaving(out.text("account"), out.text("ticket"), out["until"]!!.jsonPrimitive.long)
                reason == "clock" -> throw ClockRefused(out["now"]!!.jsonPrimitive.long)
                code == 429 -> throw TooManyTries()
                code in listOf(400, 403, 409, 413, 422) || reason == "provider_failed" -> throw Refused(reason)
                else -> throw IOException("The server answered $code")
            }
        } finally {
            if (hold) held = null
            c.disconnect()
        }
    }

    /** Ends a held [wait] at once. */
    fun letGo() {
        held?.disconnect()
    }

    /** The way to a new journal that will take the place of this one. */
    fun filling(journal: String) =
        object : Link {
            override fun sync(meta: Meta, changes: List<Pending>, proof: String) =
                sync("/api/move/$journal/sync", meta, changes, proof)

            override fun wait(meta: Meta) = throw UnsupportedOperationException("nobody else writes there")
        }

    override fun sync(meta: Meta, changes: List<Pending>, proof: String) = sync("/api/sync", meta, changes, proof)

    private fun sync(path: String, meta: Meta, changes: List<Pending>, proof: String): SyncReply {
        var at: Long? = null
        val o =
            call(
                "POST",
                path,
                buildJsonObject {
                    put("protocol", PROTOCOL)
                    put("epoch", meta.epoch)
                    put("cursor", meta.cursor)
                    put("sealed", proof.isNotEmpty())
                    if (proof.isNotEmpty()) put("proof", proof)
                    putJsonArray("changes") { changes.forEach { add(it.toJson()) } }
                },
                took = { from, to -> if (to - from < 5_000_000_000) at = from + (to - from) / 2 },
            )
        return SyncReply(
            o.text("epoch"),
            o["now"]!!.jsonPrimitive.long,
            o["cursor"]!!.jsonPrimitive.long,
            o["more"]!!.jsonPrimitive.boolean,
            o["reset"]!!.jsonPrimitive.boolean,
            o["records"]!!.jsonArray.map { recFrom(it.jsonObject) },
            at,
            o["proven"]?.jsonPrimitive?.boolean == true,
        )
    }

    override fun wait(meta: Meta) =
        call("GET", "/api/wait?cursor=${meta.cursor}&epoch=${meta.epoch}", readTimeout = 40_000, hold = true)[
                "cursor"]!!
            .jsonPrimitive
            .long

    // ---- accounts ----

    /** null for a server from before accounts. */
    fun about(): About? =
        try {
            val o = call("GET", "/api/server")
            About(
                o["claimed"]!!.jsonPrimitive.boolean,
                o["open"]?.jsonPrimitive?.boolean == true,
                o["provider"]?.jsonPrimitive?.content.orEmpty(),
                !o["passkeys"]?.jsonPrimitive?.content.isNullOrEmpty(),
            )
        } catch (_: NotFound) {
            null
        }

    /** null for a server from before accounts. */
    fun whoAmI(): Account? = accountIn(call("GET", "/api/me"))

    fun signIn(username: String, password: String, device: String) =
        enter("/api/login", device) {
            put("username", username)
            put("secret", secretFor(username, password))
        }

    /** The page of the sign-in provider. It ends with a link that starts with [app] and opens the app. */
    fun providerPage(app: String, proof: String): String = pageFor("/api/provider/start", app, proof)

    /** The page where a passkey can be used. It ends in the same way, and brings the journal's key in a [handoff]. */
    fun passkeyPage(app: String, proof: String, handoff: Handoff): String =
        pageFor("/api/passkey/start", app, proof) + "&key=" + handoff.address

    private fun pageFor(path: String, app: String, proof: String): String =
        call(
                "POST",
                path,
                buildJsonObject {
                    put("app", app)
                    put(
                        "challenge",
                        java.security.MessageDigest.getInstance("SHA-256").digest(proof.toByteArray()).toHexString(),
                    )
                },
            )
            .text("url")

    /** Hands in the ticket from that link. Someone new calls this again with the [username] they chose. */
    fun fromProvider(ticket: String, proof: String, device: String, username: String = ""): Arrived {
        val o =
            call(
                "POST",
                "/api/provider/finish",
                buildJsonObject {
                    put("ticket", ticket)
                    put("proof", proof)
                    put("device", device)
                    put("username", username)
                },
            )
        return if ("new" in o) NewHere(o.text("username")) else signedIn(o)
    }

    /** For a server from before accounts, or one whose first account has no username yet. */
    fun signInWithServerPassword(password: String, device: String) =
        enter("/api/login", device) { put("password", password) }

    /** Names the first account. [serverPassword] shows that this is its owner. */
    fun claim(serverPassword: String, username: String, password: String, device: String) =
        enter("/api/claim", device) {
            put("password", serverPassword)
            put("username", username)
            putLogin(password)
        }

    /**
     * With [keep], other devices stay signed in. [journalKey] is the key of an encrypted journal that the same password
     * opens.
     */
    fun changePassword(
        username: String,
        current: String,
        password: String,
        keep: Boolean,
        journalKey: ByteArray? = null,
    ) {
        call(
            "POST",
            "/api/password",
            buildJsonObject {
                put("current", secretFor(username, current))
                if (journalKey == null) putLogin(password)
                else newLock(password, journalKey).forEach { (k, v) -> put(k, v) }
                put("keep", keep)
            },
        )
    }

    /** Deletes the account. Returns until when that can be taken back. */
    fun leave(account: Account, password: String): Long =
        call(
                "POST",
                "/api/leave",
                buildJsonObject {
                    put("current", if (account.password) secretFor(account.username, password) else "")
                },
            )["until"]!!
            .jsonPrimitive
            .long

    fun stay(left: Leaving, device: String) = enter("/api/stay", device) { put("ticket", left.ticket) }

    fun eraseNow(left: Leaving) {
        call(
            "POST",
            "/api/stay",
            buildJsonObject {
                put("ticket", left.ticket)
                put("erase", true)
            },
        )
    }

    fun signOut() {
        call("POST", "/api/logout", JsonObject(emptyMap()))
    }

    fun checkPassword(username: String, password: String) {
        call("POST", "/api/password/check", buildJsonObject { put("current", secretFor(username, password)) })
    }

    fun kdfOf(username: String) =
        kdfFrom(call("POST", "/api/kdf", buildJsonObject { put("username", username) })["kdf"]!!.jsonObject)

    fun secretFor(username: String, password: String) = signInSecret(password, kdfOf(username))

    private fun JsonObjectBuilder.putLogin(password: String) {
        val kdf = newKdf()
        put("kdf", kdf.toJson())
        put("secret", signInSecret(password, kdf))
    }

    private fun enter(path: String, device: String, fill: JsonObjectBuilder.() -> Unit): SignedIn {
        val o =
            call(
                "POST",
                path,
                buildJsonObject {
                    fill()
                    put("device", device)
                },
            )
        return signedIn(o)
    }

    // A device that was signed in already keeps the token it has.
    private fun signedIn(o: JsonObject) =
        SignedIn(o["device"]!!.jsonObject.text("id"), o["token"]?.jsonPrimitive?.content ?: token, accountIn(o))

    private fun accountIn(o: JsonObject) =
        o["account"]?.jsonObject?.let {
            Account(
                it.text("id"),
                it.text("username"),
                it["admin"]!!.jsonPrimitive.boolean,
                it["password"]?.jsonPrimitive?.boolean != false,
                it["sealed"]?.jsonPrimitive?.boolean == true,
                it["shelved"]?.jsonPrimitive?.long ?: 0,
            )
        }

    companion object {
        fun cleanAddress(typed: String): String {
            val t = typed.trim().trimEnd('/')
            return if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(t)) t else "https://$t"
        }
    }
}

/** The address ranges that Android 17 counts as the home network. */
fun isHomeAddress(a: java.net.InetAddress): Boolean {
    if (a.isLoopbackAddress) return false
    if (a.isSiteLocalAddress || a.isLinkLocalAddress || a.isMulticastAddress) return true
    val b = a.address.map { it.toInt() and 0xff }
    return if (b.size == 4) b[0] == 100 && b[1] in 64..127 else b[0] and 0xfe == 0xfc
}
