package com.callrec.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

data class Recording(
    val id: Long,
    val startedAt: Long,
    val endedAt: Long,
    val durationS: Long,
    val number: String?,
    val name: String?,
    val inbound: Boolean,
    val speaker: Boolean,
    val multiParty: Boolean,
    val path: String,
    val sizeBytes: Long,
    val encrypted: Boolean,
    val sha256: String,
    val createdAt: Long
)

class Store(private val context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE recordings (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                started_at INTEGER NOT NULL,
                ended_at INTEGER NOT NULL,
                duration_s INTEGER NOT NULL,
                number TEXT NULL,
                name TEXT NULL,
                inbound INTEGER NOT NULL,
                speaker INTEGER NOT NULL,
                multi_party INTEGER NOT NULL,
                path TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                encrypted INTEGER NOT NULL,
                sha256 TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_recordings_started_at ON recordings(started_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Initial schema v1
    }

    fun recordingsDir(): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "recordings").apply { mkdirs() }
    }

    fun shareTempDir(): File {
        return File(context.cacheDir, "share_tmp").apply { mkdirs() }
    }

    fun clearShareTemp(olderThanMs: Long = 0L) {
        val now = System.currentTimeMillis()
        shareTempDir().listFiles()?.forEach { f ->
            if (olderThanMs <= 0L || (now - f.lastModified()) >= olderThanMs) {
                runCatching { f.delete() }
            }
        }
    }

    fun insert(rec: Recording): Long {
        val cv = ContentValues().apply {
            put("started_at", rec.startedAt)
            put("ended_at", rec.endedAt)
            put("duration_s", rec.durationS)
            put("number", rec.number)
            put("name", rec.name)
            put("inbound", if (rec.inbound) 1 else 0)
            put("speaker", if (rec.speaker) 1 else 0)
            put("multi_party", if (rec.multiParty) 1 else 0)
            put("path", rec.path)
            put("size_bytes", rec.sizeBytes)
            put("encrypted", if (rec.encrypted) 1 else 0)
            put("sha256", rec.sha256)
            put("created_at", rec.createdAt)
        }
        return writableDatabase.insertOrThrow("recordings", null, cv)
    }

    fun getById(id: Long): Recording? {
        readableDatabase.rawQuery("SELECT * FROM recordings WHERE id = ?", arrayOf(id.toString())).use { c ->
            return if (c.moveToFirst()) fromCursor(c) else null
        }
    }

    fun listAll(): List<Recording> {
        val out = mutableListOf<Recording>()
        readableDatabase.rawQuery(
            "SELECT * FROM recordings ORDER BY started_at DESC, id DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(fromCursor(c))
            }
        }
        return out
    }

    fun olderThan(cutoffMs: Long): List<Recording> {
        val out = mutableListOf<Recording>()
        readableDatabase.rawQuery(
            "SELECT * FROM recordings WHERE started_at < ?",
            arrayOf(cutoffMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(fromCursor(c))
            }
        }
        return out
    }

    fun count(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM recordings", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun rename(id: Long, newName: String?) {
        val cv = ContentValues().apply {
            if (newName.isNullOrBlank()) putNull("name") else put("name", newName.trim())
        }
        writableDatabase.update("recordings", cv, "id = ?", arrayOf(id.toString()))
    }

    fun delete(id: Long): Boolean {
        val rec = getById(id) ?: return false
        val rows = writableDatabase.delete("recordings", "id = ?", arrayOf(id.toString()))
        runCatching { File(rec.path).delete() }
        return rows > 0
    }

    fun deleteAll() {
        writableDatabase.delete("recordings", null, null)
        recordingsDir().listFiles()?.forEach { runCatching { it.delete() } }
        clearShareTemp()
    }

    private fun fromCursor(c: Cursor): Recording {
        val numIdx = c.getColumnIndexOrThrow("number")
        val nameIdx = c.getColumnIndexOrThrow("name")
        return Recording(
            id = c.getLong(c.getColumnIndexOrThrow("id")),
            startedAt = c.getLong(c.getColumnIndexOrThrow("started_at")),
            endedAt = c.getLong(c.getColumnIndexOrThrow("ended_at")),
            durationS = c.getLong(c.getColumnIndexOrThrow("duration_s")),
            number = if (c.isNull(numIdx)) null else c.getString(numIdx),
            name = if (c.isNull(nameIdx)) null else c.getString(nameIdx),
            inbound = c.getInt(c.getColumnIndexOrThrow("inbound")) != 0,
            speaker = c.getInt(c.getColumnIndexOrThrow("speaker")) != 0,
            multiParty = c.getInt(c.getColumnIndexOrThrow("multi_party")) != 0,
            path = c.getString(c.getColumnIndexOrThrow("path")),
            sizeBytes = c.getLong(c.getColumnIndexOrThrow("size_bytes")),
            encrypted = c.getInt(c.getColumnIndexOrThrow("encrypted")) != 0,
            sha256 = c.getString(c.getColumnIndexOrThrow("sha256")),
            createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"))
        )
    }

    companion object {
        private const val DB_NAME = "store.db"
        private const val DB_VERSION = 1
    }
}
