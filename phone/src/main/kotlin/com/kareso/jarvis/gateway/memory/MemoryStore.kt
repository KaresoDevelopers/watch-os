package com.kareso.jarvis.gateway.memory

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Compadre's memory: notes you asked it to remember and past question/answer exchanges.
 *
 * The Gemini API keeps nothing between requests, so memory lives here, in this app's private
 * database on the phone (Android encrypts app storage at rest; android:allowBackup is false,
 * so it isn't copied to cloud backups). Related entries are sent only as context with a
 * question you ask Gemini, and only when Gemini is enabled.
 */
internal class MemoryStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    enum class Kind { NOTE, EXCHANGE }

    data class Entry(
        val id: Long,
        val time: Long,
        val kind: Kind,
        val text: String,   // note text, or the question for an exchange
        val answer: String?,
    )

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE memory (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "time INTEGER NOT NULL, " +
                "kind TEXT NOT NULL, " +
                "text TEXT NOT NULL, " +
                "answer TEXT)",
        )
        db.execSQL("CREATE INDEX memory_time ON memory(time)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    fun addNote(text: String): Long = insert(Kind.NOTE, text, null)

    @Synchronized
    fun addExchange(question: String, answer: String): Long = insert(Kind.EXCHANGE, question, answer)

    private fun insert(kind: Kind, text: String, answer: String?): Long {
        val id = writableDatabase.insert(
            "memory",
            null,
            ContentValues().apply {
                put("time", System.currentTimeMillis())
                put("kind", kind.name)
                put("text", text.take(MAX_TEXT))
                answer?.let { put("answer", it.take(MAX_TEXT)) }
            },
        )
        writableDatabase.execSQL(
            "DELETE FROM memory WHERE id NOT IN (SELECT id FROM memory ORDER BY time DESC LIMIT $MAX_ENTRIES)",
        )
        return id
    }

    /** Newest first. */
    @Synchronized
    fun recent(limit: Int): List<Entry> = query("SELECT * FROM memory ORDER BY time DESC LIMIT ?", limit.toString())

    /** Newest notes first. */
    @Synchronized
    fun recentNotes(limit: Int): List<Entry> =
        query("SELECT * FROM memory WHERE kind = ? ORDER BY time DESC LIMIT ?", Kind.NOTE.name, limit.toString())

    @Synchronized
    fun count(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM memory", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** Deletes the newest note. Returns its text, or null if there were none. */
    @Synchronized
    fun forgetLastNote(): String? {
        val last = query("SELECT * FROM memory WHERE kind = ? ORDER BY time DESC LIMIT 1", Kind.NOTE.name).firstOrNull()
            ?: return null
        writableDatabase.delete("memory", "id = ?", arrayOf(last.id.toString()))
        return last.text
    }

    @Synchronized
    fun deleteAll() {
        writableDatabase.delete("memory", null, null)
    }

    private fun query(sql: String, vararg args: String): List<Entry> =
        readableDatabase.rawQuery(sql, args).use { c ->
            val out = ArrayList<Entry>(c.count)
            while (c.moveToNext()) {
                out += Entry(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    time = c.getLong(c.getColumnIndexOrThrow("time")),
                    kind = runCatching { Kind.valueOf(c.getString(c.getColumnIndexOrThrow("kind"))) }.getOrDefault(Kind.NOTE),
                    text = c.getString(c.getColumnIndexOrThrow("text")),
                    answer = c.getString(c.getColumnIndexOrThrow("answer")),
                )
            }
            out
        }

    companion object {
        private const val DB_NAME = "compadre_memory.db"
        private const val DB_VERSION = 1
        private const val MAX_TEXT = 4_000
        private const val MAX_ENTRIES = 5_000

        @Volatile private var instance: MemoryStore? = null

        fun get(context: Context): MemoryStore =
            instance ?: synchronized(this) { instance ?: MemoryStore(context).also { instance = it } }
    }
}
