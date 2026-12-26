package dotbook.core

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.*

// The key of an encrypted journal: how it is locked and unlocked, and how a journal is moved to and from encryption.
// spec/lock.json has cases that the web app must get the same answers for.

/** Shows the server that this device has the key. */
fun proofOf(journalKey: ByteArray) = hmac(journalKey, "dotbook proof v1").toHexString()

// ---- locks ----

enum class By {
    password,
    recovery,
}

class WrongLock : java.io.IOException("wrong lock")

private const val FORMAT = "1"
private const val NONCE = 12

private fun cipher(mode: Int, unlock: ByteArray, nonce: ByteArray, by: By) =
    Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(unlock, "AES"), GCMParameterSpec(128, nonce))
        updateAAD("dotbook lock v1\n$by".toByteArray())
    }

fun lock(unlock: ByteArray, by: By, journalKey: ByteArray): String {
    val nonce = ByteArray(NONCE).also(SecureRandom()::nextBytes)
    val box = cipher(Cipher.ENCRYPT_MODE, unlock, nonce, by).doFinal(journalKey)
    return FORMAT + Base64.getUrlEncoder().withoutPadding().encodeToString(nonce + box)
}

fun openLock(unlock: ByteArray, by: By, locked: String): ByteArray {
    if (!locked.startsWith(FORMAT)) throw WrongLock()
    val key =
        try {
            val all = Base64.getUrlDecoder().decode(locked.drop(1))
            if (all.size <= NONCE) throw WrongLock()
            cipher(Cipher.DECRYPT_MODE, unlock, all.copyOf(NONCE), by).doFinal(all, NONCE, all.size - NONCE)
        } catch (_: GeneralSecurityException) {
            throw WrongLock()
        } catch (_: IllegalArgumentException) {
            throw WrongLock()
        }
    return if (key.size == 32) key else throw WrongLock()
}

// ---- the recovery code ----

/** No I, L, O and U, which are easy to mistake or to make words with. */
private const val LETTERS = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
private const val LONG = 28

/** 140 random bits, in groups of four. */
fun newRecoveryCode(): String =
    ByteArray(LONG)
        .also(SecureRandom()::nextBytes)
        .map { LETTERS[it.toInt() and 31] }
        .chunked(4)
        .joinToString("-") {
            it.joinToString("")
        }

class Mistyped : java.io.IOException("mistyped")

fun cleanCode(typed: String) =
    typed
        .uppercase(java.util.Locale.ROOT)
        .filterNot { it.isWhitespace() || it == '-' }
        .replace('O', '0')
        .replace(
            Regex("[IL]"),
            "1",
        )

/** The code is random enough to need no slow hash. */
fun fromCode(typed: String): Secrets {
    val code = cleanCode(typed)
    if (code.length != LONG || code.any { it !in LETTERS }) throw Mistyped()
    return secretsFrom(code.toByteArray())
}

// ---- with the server ----

private fun JsonObjectBuilder.putEach(o: JsonObject) = o.forEach { (k, v) -> put(k, v) }

/** What a password is turned into for the server, with the journal's key locked by it. */
fun newLock(password: String, journalKey: ByteArray, kdf: Kdf = newKdf()): JsonObject {
    val s = fromPassword(password, kdf)
    return buildJsonObject {
        put("kdf", kdf.toJson())
        put("secret", s.secret)
        put("lock", lock(s.unlock, By.password, journalKey))
    }
}

private fun newRecovery(code: String, journalKey: ByteArray): JsonObject {
    val s = fromCode(code)
    return buildJsonObject {
        put("recovery", s.secret)
        put("recoveryLock", lock(s.unlock, By.recovery, journalKey))
    }
}

/** Which password opens the journal. It is [own] when that isn't the one to sign in with. */
class KeyInfo(val kdf: Kdf, val own: Boolean)

fun Http.keyInfo(): KeyInfo {
    val o = call("GET", "/api/key")
    return KeyInfo(kdfFrom(o["kdf"]!!.jsonObject), o["own"]!!.jsonPrimitive.boolean)
}

/** The journal's [key], and the [secret] that the server gave its locked copy for. */
class Got(val key: ByteArray, val secret: String)

private fun Http.getKey(s: Secrets, by: By): Got {
    val body = buildJsonObject { put(if (by == By.password) "secret" else "recovery", s.secret) }
    return Got(openLock(s.unlock, by, call("POST", "/api/key", body).text("lock")), s.secret)
}

fun Http.keyByPassword(password: String) = getKey(fromPassword(password, keyInfo().kdf), By.password)

fun Http.keyByCode(code: String) = getKey(fromCode(code), By.recovery)

fun Http.prove(journalKey: ByteArray) {
    call("POST", "/api/key/proof", buildJsonObject { put("proof", proofOf(journalKey)) })
}

/** Locks the journal with another password. [got] is from its password or the recovery code. */
fun Http.relock(got: Got, by: By, password: String, kdf: Kdf) {
    call(
        "POST",
        "/api/key/lock",
        buildJsonObject {
            put(if (by == By.password) "current" else "recovery", got.secret)
            put("new", newLock(password, got.key, kdf))
        },
    )
}

fun Http.changeRecovery(password: String, code: String) {
    val got = keyByPassword(password)
    call(
        "POST",
        "/api/key/recovery",
        buildJsonObject {
            put("current", got.secret)
            putEach(newRecovery(code, got.key))
        },
    )
}

/**
 * Everything the server keeps about a new key: locked by the password and by the code, and what proves that a device
 * has it.
 */
class NewKey(val key: ByteArray, password: String, code: String, kdf: Kdf) {
    val keys = buildJsonObject {
        putEach(newLock(password, key, kdf))
        putEach(newRecovery(code, key))
        put("proof", proofOf(key))
    }
}

// ---- turning encryption on and off ----

/** Sends a whole journal to a new one, as it is. The settled conflicts and deleted entries go along. */
private fun fill(from: Store, to: Link, sealed: Boolean) {
    val recs = ArrayList<Rec>()
    val pending = ArrayList<Pending>()
    from.read { all ->
        for (r in all.values) {
            var id = r.id
            if (r.type == "conflict") {
                if (!r.f["value"]?.v.truthy) continue // settled and erased
                if (sealed && isServers(id)) id = "x" + id.drop(1) // the server wrote it, but the new one is ours
            }
            recs += Rec(id, r.type, LinkedHashMap(r.f))
            pending += Pending(id, r.type, r.f.mapValuesTo(LinkedHashMap()) { (_, c) -> Change(c.v, c.ts, "*") })
        }
    }
    val disk =
        object : Disk {
            override fun load() = Disk.Saved(recs, pending, null)

            override fun save(recs: List<Rec>, pending: List<Pending>, settled: List<String>, meta: Meta) = Unit
        }
    exchange(Store(from.clock, disk), to)
}

/**
 * Puts a new journal in the place of the one that [link] goes to. With a key the new one is encrypted. The server
 * deletes the old one, but only if nothing was added to it meanwhile; otherwise this sends what was added too, and
 * tries again. [current] is the secret of the password that opens the journal, or that will.
 */
fun Http.move(store: Store, link: Link, current: String, to: NewKey?) {
    exchange(store, link)
    val journal = call("POST", "/api/move", JsonObject(emptyMap())).text("journal")
    val target = filling(journal).let { if (to == null) it else SealedLink(it, Seal(to.key)) }
    var tries = 0
    while (true) {
        fill(store, target, sealed = to != null)
        try {
            call(
                "POST",
                "/api/move/$journal/finish",
                buildJsonObject {
                    put("epoch", store.meta.epoch)
                    put("cursor", store.meta.cursor)
                    put("current", current)
                    if (to != null) put("keys", to.keys)
                },
            )
            return
        } catch (e: Refused) {
            if (e.reason != "behind" || tries++ > 4) throw e
            exchange(store, link)
        }
    }
}

fun NewKey.secret() = keys.text("secret")

// ---- when nothing opens the journal any more ----

/** Goes on with an empty journal. The server keeps the encrypted one for a month. [current] is from the password. */
fun Http.shelve(current: String) {
    call("POST", "/api/shelf", buildJsonObject { put("current", current) })
}

/** The key of the journal that was set aside. */
fun Http.shelvedKey(code: String): Got {
    val s = fromCode(code)
    val lock = call("POST", "/api/shelf/key", buildJsonObject { put("recovery", s.secret) }).text("lock")
    return Got(openLock(s.unlock, By.recovery, lock), s.secret)
}

/**
 * Goes back to that journal. The device then adds what it has from the one in between, so it gets all of that first.
 */
fun Http.unshelve(store: Store, link: Link, got: Got, password: String, kdf: Kdf) {
    val new = newLock(password, got.key, kdf)
    var tries = 0
    while (true) {
        exchange(store, link)
        try {
            call(
                "POST",
                "/api/shelf/restore",
                buildJsonObject {
                    put("epoch", store.meta.epoch)
                    put("cursor", store.meta.cursor)
                    put("recovery", got.secret)
                    put("proof", proofOf(got.key))
                    put("new", new)
                },
            )
            return
        } catch (e: Refused) {
            if (e.reason != "behind" || tries++ > 4) throw e
        }
    }
}
