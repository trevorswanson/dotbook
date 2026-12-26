package dotbook.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import dotbook.core.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** The phone's own copy of the journal. */
class SqlDisk(context: Context, name: String = FILE) : Disk, SQLiteOpenHelper(context, name, null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE recs (id TEXT PRIMARY KEY, body TEXT NOT NULL)")
        db.execSQL("CREATE TABLE pending (id TEXT PRIMARY KEY, body TEXT NOT NULL)")
        db.execSQL(
            "CREATE TABLE meta (id INTEGER PRIMARY KEY CHECK (id = 1), epoch TEXT NOT NULL, cursor INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun load(): Disk.Saved = readableDatabase.let { db ->
        fun <T> all(table: String, read: (kotlinx.serialization.json.JsonObject) -> T) =
            db.rawQuery("SELECT body FROM $table ORDER BY rowid", null).use { c ->
                buildList { while (c.moveToNext()) add(read(Json.parseToJsonElement(c.getString(0)).jsonObject)) }
            }
        val meta =
            db.rawQuery("SELECT epoch, cursor FROM meta", null).use {
                if (it.moveToFirst()) Meta(it.getString(0), it.getLong(1)) else null
            }
        Disk.Saved(all("recs", ::recFrom), all("pending", ::pendingFrom), meta)
    }

    private var closed = false

    /** For good. A sync that was still running at sign-out must not write the journal back after it was erased. */
    @Synchronized
    override fun close() {
        closed = true
        super.close()
    }

    @Synchronized
    override fun save(recs: List<Rec>, pending: List<Pending>, settled: List<String>, meta: Meta) {
        if (closed) return
        writableDatabase.transaction {
            compileStatement("INSERT OR REPLACE INTO recs VALUES (?, ?)").use { s ->
                for (r in recs) {
                    s.bindString(1, r.id)
                    s.bindString(2, r.toJson().toString())
                    s.executeInsert()
                }
            }
            compileStatement("INSERT OR REPLACE INTO pending VALUES (?, ?)").use { s ->
                for (p in pending) {
                    s.bindString(1, p.id)
                    s.bindString(2, p.toJson().toString())
                    s.executeInsert()
                }
            }
            for (id in settled) delete("pending", "id = ?", arrayOf(id))
            execSQL("INSERT OR REPLACE INTO meta VALUES (1, ?, ?)", arrayOf<Any>(meta.epoch, meta.cursor))
        }
    }

    companion object {
        const val FILE = "journal.db"
    }
}
