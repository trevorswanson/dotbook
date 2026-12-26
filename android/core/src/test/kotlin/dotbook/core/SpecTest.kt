package dotbook.core

import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpecTest {
    private fun spec(name: String) =
        Json.parseToJsonElement(File(System.getProperty("repo"), "spec/$name.json").readText()).jsonObject

    private fun JsonObject.opt(k: String) = this[k]?.jsonPrimitive?.content

    @Test
    fun capture() {
        val s = spec("capture")
        for (c in s["cases"]!!.jsonArray.map { it.jsonObject }) {
            val o = c["out"]!!.jsonObject
            val want =
                Captured(
                    o.text("text"),
                    o.opt("kind")?.let(Kind::valueOf),
                    o.opt("date"),
                    o.opt("month"),
                    o.opt("time"),
                    o.opt("by") == "true",
                )
            assertEquals(c.text("in"), want, capture(c.text("in"), s.text("today")))
        }
    }

    @Test
    fun place() {
        val s = spec("place")
        for (c in s["cases"]!!.jsonArray.map { it.jsonObject }) {
            val i = c["in"]!!.jsonObject
            val o = c["out"]!!.jsonObject
            val want = Place(o.text("log"), o.opt("date"), o.opt("time"), o.opt("by") == "true", o.opt("leaves"))
            val typed = Captured("", null, i.opt("date"), i.opt("month"), i.opt("time"), i.opt("by") == "true")
            assertEquals(c.toString(), want, place(typed, c.text("from"), s.text("today"), c.opt("keep")?.toBoolean()))
        }
        for (c in s["reviews"]!!.jsonArray.map { it.jsonObject }) assertEquals(
            c.text("id"),
            c.text("out"),
            reviewTarget(c.text("id"), s.text("today")),
        )
    }

    @Test
    fun seal() {
        val s = spec("seal")
        val seal = Seal(s.text("key").hexToByteArray())
        for (c in s["cases"]!!.jsonArray.map { it.jsonObject }) {
            val plain = recFrom(c["plain"]!!.jsonObject)
            val wire = recFrom(c["wire"]!!.jsonObject)
            assertEquals(plain.toJson(), seal.open(wire).toJson())
            if (plain.type == "conflict") continue
            val sent =
                seal.seal(
                    Pending(
                        plain.id,
                        plain.type,
                        plain.f.mapValuesTo(LinkedHashMap()) { Change(it.value.v, it.value.ts, "*") },
                    )
                )
            assertEquals(wire.id, sent.id)
            assertEquals(wire.f.keys, sent.f.keys)
            for ((k, change) in sent.f) assertEquals(wire.f[k]!!.v.string.length, change.v.string.length)
            val back = Rec(sent.id, sent.type, sent.f.mapValuesTo(LinkedHashMap()) { Cell(it.value.v, it.value.ts) })
            assertEquals(plain.toJson(), seal.open(back).toJson())
        }
        for (c in s["refused"]!!.jsonArray.map { it.jsonObject }) assertThrows(
            c.text("why"),
            Unreadable::class.java,
        ) {
            seal.open(recFrom(c["wire"]!!.jsonObject))
        }
    }

    @Test
    fun secret() {
        val s = spec("secret")
        for (c in s["cases"]!!.jsonArray.map { it.jsonObject }) assertEquals(
            c.text("password"),
            c.text("secret"),
            signInSecret(c.text("password"), kdfFrom(c["kdf"]!!.jsonObject)),
        )
        for (k in s["refused"]!!.jsonArray.map { kdfFrom(it.jsonObject) }) assertThrows(
            k.toString(),
            UnsafeKdf::class.java,
        ) {
            signInSecret("a long password", k)
        }
        assertTrue(newKdf().safe)
        assertTrue(newKdf() != newKdf())
    }

    @Test
    fun accounts() {
        fun account(e: JsonElement) =
            (e as? JsonObject)?.let { Account(it.text("id"), it.text("username"), it.text("admin") == "true") }
        for (c in spec("accounts")["cases"]!!.jsonArray.map { it.jsonObject }) assertEquals(
            c.toString(),
            c.text("ok") == "true",
            account(c["to"]!!)!!.mayTakeOver(account(c["had"]!!)),
        )
    }
}
