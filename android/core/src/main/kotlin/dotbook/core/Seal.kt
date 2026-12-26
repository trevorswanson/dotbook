package dotbook.core

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

// Encrypts what goes to the server and decrypts what comes back, for a journal that the server must not be able to
// read.
// The local copy stays as it is. spec/seal.json has cases that the web app must get the same answers for.

/** What came from the server can't be decrypted: it was changed, or it is from a newer app or another key. */
open class Unreadable(what: String) : Refused(what)

/** Nothing in a record can be decrypted, as with one from another key. */
private class OtherKey(what: String) : Unreadable(what)

fun newJournalKey(): ByteArray = ByteArray(32).also(SecureRandom()::nextBytes)

private const val FORMAT = '1'
private const val STEP = 128
private const val NONCE = 12

internal fun hmac(key: ByteArray, text: String): ByteArray =
    Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(text.toByteArray())

/** The server writes conflicts in an encrypted journal under such an id, around a value that it can't read. */
internal fun isServers(id: String) = SERVERS.matches(id)

private val SERVERS = Regex("c[0-9a-f]{20}")

/** Encrypts and decrypts with a journal's key. Safe to use from any thread. */
class Seal(journalKey: ByteArray) {
    val proof = proofOf(journalKey)
    private val values = SecretKeySpec(hmac(journalKey, "dotbook values v1"), "AES")
    private val names = hmac(journalKey, "dotbook names v1")
    private val random = SecureRandom()

    /** What the server knows a record or a field by. The same field of two records has two codes. */
    fun recordCode(id: String) = "r" + code("id\n$id")

    fun fieldCode(id: String, field: String) = "f" + code("field\n$id\n$field")

    private fun code(name: String) = hmac(names, name).copyOf(15).toHexString()

    /** Ties a value to its place and time, so that the server can't put it anywhere else. */
    private fun cipher(mode: Int, nonce: ByteArray, record: String, field: String, ts: String) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, values, GCMParameterSpec(128, nonce))
            updateAAD("dotbook v1\n$record\n$field\n$ts".toByteArray())
        }

    /**
     * One value, with what it is a value of. That way each can be read by itself, and the server needs to know nothing.
     */
    private class Opened(val id: String, val type: String, val field: String, val v: Value)

    private fun seal(what: Opened, record: String, field: String, ts: String): Value {
        val plain = buildJsonArray {
            add(what.id)
            add(what.type)
            add(what.field)
            add(what.v)
        }
            .toString()
            .toByteArray()
        // Spaces after JSON mean nothing, and hide how long it is.
        val padded = plain.copyOf((plain.size + STEP - 1) / STEP * STEP).also { it.fill(' '.code.toByte(), plain.size) }
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        val box = cipher(Cipher.ENCRYPT_MODE, nonce, record, field, ts).doFinal(padded)
        return JsonPrimitive(FORMAT + Base64.getUrlEncoder().withoutPadding().encodeToString(nonce + box))
    }

    private fun open(v: Value, record: String, field: String, ts: String): Opened {
        val text = v.string
        if (text.firstOrNull() != FORMAT) throw Unreadable("$record is in a format that is not known here")
        try {
            val all = Base64.getUrlDecoder().decode(text.drop(1))
            val c = cipher(Cipher.DECRYPT_MODE, all.copyOf(NONCE), record, field, ts)
            val plain = c.doFinal(all, NONCE, all.size - NONCE).decodeToString(throwOnInvalidSequence = true)
            val (id, type, name, value) = Json.parseToJsonElement(plain).jsonArray
            return Opened(
                id.jsonPrimitive.content,
                type.jsonPrimitive.content,
                name.jsonPrimitive.content,
                value as? JsonPrimitive ?: JsonNull,
            )
        } catch (e: Exception) {
            when (e) {
                is GeneralSecurityException,
                is SerializationException,
                is IllegalArgumentException,
                is IndexOutOfBoundsException,
                is CharacterCodingException -> throw OtherKey("$record can't be decrypted")
                else -> throw e
            }
        }
    }

    fun seal(p: Pending): Pending {
        if (p.type == "conflict" && isServers(p.id)) return p // only that it was settled
        val id = recordCode(p.id)
        return Pending(
            id,
            "x",
            p.f.entries.associateTo(LinkedHashMap()) { (field, c) ->
                val name = fieldCode(p.id, field)
                name to c.copy(v = seal(Opened(p.id, p.type, field, c.v), id, name, c.ts))
            },
        )
    }

    fun open(r: Rec): Rec {
        if (r.type == "conflict" && isServers(r.id)) return openConflict(r)
        if (r.type != "x") throw Unreadable("${r.id} is not encrypted")
        var whose: Opened? = null
        val f = LinkedHashMap<String, Cell>()
        var failed: OtherKey? = null
        for ((field, c) in r.f) {
            val o =
                try {
                    open(c.v, r.id, field, c.ts)
                } catch (e: OtherKey) {
                    failed = e
                    continue
                }
            if (whose == null) whose = o
            f[o.field] = Cell(o.v, c.ts)
        }
        if (failed != null) throw if (whose == null) failed else Unreadable("a part of ${r.id} can't be decrypted")
        return Rec(whose?.id ?: throw Unreadable("${r.id} is empty"), whose.type, f)
    }

    /**
     * null for what only another key opens. This is the right one, so that is something older apps could leave behind
     * with the key from before. Whoever wrote it has sent it again with this one.
     */
    fun openOrNull(r: Rec): Rec? =
        try {
            open(r)
        } catch (_: OtherKey) {
            null
        }

    private fun openConflict(r: Rec): Rec {
        fun of(name: String) = r.f[name] ?: throw Unreadable("${r.id} lacks $name")
        val value = of("value")
        val resolved = of("resolved")
        // The words are erased some time after it was settled.
        if (value.v.string.isEmpty())
            return Rec(r.id, r.type, linkedMapOf("resolved" to resolved.copy(v = JsonPrimitive(true))))
        val o = open(value.v, of("item").v.string, of("field").v.string, of("ts").v.string)
        return Rec(
            r.id,
            r.type,
            linkedMapOf(
                "item" to of("item").copy(v = JsonPrimitive(o.id)),
                "field" to of("field").copy(v = JsonPrimitive(o.field)),
                "value" to value.copy(v = o.v),
                "at" to of("at"),
                "resolved" to if (isProse(o.type, o.field)) resolved else resolved.copy(v = JsonPrimitive(true)),
            ),
        )
    }

    private companion object {
        val ANSWER = Regex("a[1-4]")

        /** The fields with a person's words. Only these are worth offering back after a conflict. */
        fun isProse(type: String, field: String) =
            when (type) {
                "item" -> field == "text" || field == "body"
                "review" -> ANSWER.matches(field)
                else -> false
            }
    }
}

/** Sits between the sync engine and the network. */
class SealedLink(private val link: Link, private val seal: Seal) : Link {
    override fun sync(meta: Meta, changes: List<Pending>, proof: String): SyncReply {
        val r = link.sync(meta, changes.map(seal::seal), seal.proof)
        val records = if (r.proven) r.records.mapNotNull(seal::openOrNull) else r.records.map(seal::open)
        return SyncReply(r.epoch, r.now, r.cursor, r.more, r.reset, records, r.at, r.proven)
    }

    override fun wait(meta: Meta) = link.wait(meta)
}
