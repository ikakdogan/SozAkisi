package com.kaan.sozakisi

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Word(
    val word: String,
    val tr: String,
    val ipa: String,
    val line: String,
    val song: String,
    val added: Long,
    val count: Int,
)

/** Kelime havuzu: dokunulan her kelime buraya düşer, tekrar dokununca sayacı artar. */
class WordDb(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "kelime_havuzu.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE words(" +
                "word TEXT PRIMARY KEY, tr TEXT, ipa TEXT, line TEXT, song TEXT, " +
                "added INTEGER, count INTEGER)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    @Synchronized
    fun addOrBump(word: String, tr: String, ipa: String, line: String, song: String) {
        val db = writableDatabase
        var exists = false
        var count = 0
        var oldTr = ""
        var oldIpa = ""
        db.rawQuery("SELECT count, tr, ipa FROM words WHERE word=?", arrayOf(word)).use { c ->
            if (c.moveToFirst()) {
                exists = true
                count = c.getInt(0)
                oldTr = c.getString(1) ?: ""
                oldIpa = c.getString(2) ?: ""
            }
        }
        val v = ContentValues().apply {
            put("word", word)
            put("tr", tr.ifBlank { oldTr })
            put("ipa", ipa.ifBlank { oldIpa })
            put("line", line)
            put("song", song)
            put("count", count + 1)
            if (!exists) put("added", System.currentTimeMillis())
        }
        if (exists) db.update("words", v, "word=?", arrayOf(word)) else db.insert("words", null, v)
    }

    @Synchronized
    fun remove(word: String) {
        writableDatabase.delete("words", "word=?", arrayOf(word))
    }

    /** Havuzdaki tüm kelimeler (vurgulama için). */
    @Synchronized
    fun wordSet(): Set<String> {
        val out = HashSet<String>()
        readableDatabase.rawQuery("SELECT word FROM words", null).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    /** (toplam, bugün eklenen) */
    @Synchronized
    fun stats(): Pair<Int, Int> {
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        var total = 0
        var today = 0
        readableDatabase.rawQuery(
            "SELECT COUNT(*), SUM(CASE WHEN added >= ? THEN 1 ELSE 0 END) FROM words",
            arrayOf(cal.timeInMillis.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                total = c.getInt(0)
                today = if (c.isNull(1)) 0 else c.getInt(1)
            }
        }
        return total to today
    }

    @Synchronized
    fun all(): List<Word> {
        val out = mutableListOf<Word>()
        readableDatabase.rawQuery(
            "SELECT word, tr, ipa, line, song, added, count FROM words ORDER BY added DESC", null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    Word(
                        c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "",
                        c.getString(3) ?: "", c.getString(4) ?: "", c.getLong(5), c.getInt(6)
                    )
                )
            }
        }
        return out
    }
}
