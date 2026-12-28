package dotbook.core

import java.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

/** The file isn't an export, or is from a version that this one can't read. */
class NotAnExport : IOException("not an export")

private const val FORMAT = 1
private val ID = Regex("[A-Za-z0-9:_-]{1,80}")
private val NAME = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
private val STAMP = Regex("[0-9a-z]{9}-[0-9a-z]{3}-[0-9a-z]{4,16}")
private const val LONGEST = 256 shl 10

/** The whole journal as a file, in the format of the server's /api/export. */
fun export(store: Store): String = store.read { recs ->
    buildJsonObject {
        put("format", FORMAT)
        putJsonArray("records") {
            for (r in recs.values) addJsonObject {
                put("id", r.id)
                put("type", r.type)
                putJsonObject("f") {
                    for ((k, c) in r.f) putJsonObject(k) {
                        put("v", c.v)
                        put("ts", c.ts)
                    }
                }
            }
        }
    }
        .toString()
}

/**
 * What is in such a file, from here or from the server. Everything has to be as the server would take it: one bad
 * record would stop every later sync.
 */
fun readExport(text: String): List<Rec> =
    try {
        val o = Json.parseToJsonElement(text).jsonObject
        if (o["format"]?.jsonPrimitive?.intOrNull != FORMAT) throw NotAnExport()
        o["records"]!!.jsonArray.map { r ->
            val id = r.jsonObject.text("id")
            val type = r.jsonObject.text("type")
            if (!ID.matches(id) || !NAME.matches(type)) throw NotAnExport()
            val f = LinkedHashMap<String, Cell>()
            for ((k, c) in r.jsonObject["f"]!!.jsonObject) {
                // More than a plain value, from a later version.
                val value = c.jsonObject["v"] as? JsonPrimitive ?: continue
                val ts = c.jsonObject.text("ts")
                if (!NAME.matches(k) || !STAMP.matches(ts)) throw NotAnExport()
                if (value.toString().toByteArray().size > LONGEST) throw NotAnExport()
                f[k] = Cell(value, ts)
            }
            Rec(id, type, f)
        }
    } catch (_: SerializationException) {
        throw NotAnExport()
    } catch (_: IllegalArgumentException) {
        throw NotAnExport()
    } catch (_: NullPointerException) {
        throw NotAnExport()
    }
