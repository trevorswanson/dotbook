package dotbook.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.serialization.json.*

class SignInNeeded : IOException("sign in")

class ClockRefused(val now: Long) : IOException("clock")

class Refused(reason: String) : IOException(reason)

class TooManyTries : IOException("too many tries")

class SyncReply(
    val epoch: String,
    val now: Long,
    val cursor: Long,
    val more: Boolean,
    val reset: Boolean,
    val records: List<Rec>,
)

interface Link {
    fun sync(meta: Meta, changes: List<Pending>): SyncReply

    /** Returns once the server is past [cursor], or after about 25 seconds. */
    fun wait(cursor: Long): Long
}

const val PROTOCOL = 1
private const val BATCH = 500

/** One full exchange: push everything, then pull until there is nothing left. */
fun exchange(store: Store, link: Link, wall: () -> Long = System::currentTimeMillis) {
    var restamped = 0
    while (true) {
        val changes = store.outgoing(BATCH)
        val started = wall()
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
        val took = wall() - started
        if (took < 5000) store.clock.offset = reply.now - (started + took / 2)
        store.receive(reply.records, changes, Meta(reply.epoch, reply.cursor))
        if (!reply.more && store.waiting == 0) return
    }
}

class Http(address: String, private val token: String = "") : Link {
    val base = cleanAddress(address)
    @Volatile private var held: HttpURLConnection? = null

    fun call(
        method: String,
        path: String,
        body: JsonElement? = null,
        readTimeout: Int = 30_000,
        hold: Boolean = false,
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
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            val text =
                (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            val out =
                runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
                    ?: throw IOException("This address does not answer like a Dotbook server ($code)")
            if (code == 200) return out
            when {
                code == 401 -> throw SignInNeeded()
                code == 409 -> throw ClockRefused(out["now"]!!.jsonPrimitive.long)
                code == 429 -> throw TooManyTries()
                code == 413 || code == 422 -> throw Refused(out.text("error"))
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

    override fun sync(meta: Meta, changes: List<Pending>): SyncReply {
        val o =
            call(
                "POST",
                "/api/sync",
                buildJsonObject {
                    put("protocol", PROTOCOL)
                    put("epoch", meta.epoch)
                    put("cursor", meta.cursor)
                    putJsonArray("changes") { changes.forEach { add(it.toJson()) } }
                },
            )
        return SyncReply(
            o.text("epoch"),
            o["now"]!!.jsonPrimitive.long,
            o["cursor"]!!.jsonPrimitive.long,
            o["more"]!!.jsonPrimitive.boolean,
            o["reset"]!!.jsonPrimitive.boolean,
            o["records"]!!.jsonArray.map { recFrom(it.jsonObject) },
        )
    }

    override fun wait(cursor: Long) =
        call("GET", "/api/wait?cursor=$cursor", readTimeout = 40_000, hold = true)["cursor"]!!.jsonPrimitive.long

    class SignedIn(val device: String, val token: String)

    fun signIn(password: String, device: String): SignedIn {
        val o =
            call(
                "POST",
                "/api/login",
                buildJsonObject {
                    put("password", password)
                    put("device", device)
                },
            )
        return SignedIn(o["device"]!!.jsonObject.text("id"), o.text("token"))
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
