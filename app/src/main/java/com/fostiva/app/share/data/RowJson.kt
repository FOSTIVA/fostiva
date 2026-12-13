package com.fostiva.app.share.data

import android.content.ContentValues
import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONObject

/**
 * Conversion générique ligne SQLite ⇄ JSON, indépendante des colonnes : si une colonne est ajoutée plus tard
 * aux tables d'analyse, elle est transférée sans toucher au partage ; à l'import, seules les colonnes
 * existant chez le récepteur sont écrites.
 */
object RowJson {

    fun fromCursor(cursor: Cursor): JSONObject {
        val o = JSONObject()
        for (i in 0 until cursor.columnCount) {
            val name = cursor.getColumnName(i)
            when (cursor.getType(i)) {
                Cursor.FIELD_TYPE_NULL -> o.put(name, JSONObject.NULL)
                Cursor.FIELD_TYPE_INTEGER -> o.put(name, cursor.getLong(i))
                Cursor.FIELD_TYPE_FLOAT -> {
                    val d = cursor.getDouble(i)
                    if (d.isNaN() || d.isInfinite()) o.put(name, JSONObject.NULL) else o.put(name, d)
                }
                Cursor.FIELD_TYPE_STRING -> o.put(name, cursor.getString(i))
                else -> Unit // BLOB : aucune table d'analyse n'en contient
            }
        }
        return o
    }

    fun querySingle(db: SupportSQLiteDatabase, table: String, songId: Long): JSONObject? =
        db.query("SELECT * FROM $table WHERE song_id = ?", arrayOf<Any?>(songId)).use { c ->
            if (c.moveToFirst()) fromCursor(c) else null
        }

    fun columns(db: SupportSQLiteDatabase, table: String): Set<String> =
        db.query("PRAGMA table_info($table)").use { c ->
            val names = HashSet<String>()
            val idx = c.getColumnIndex("name")
            while (c.moveToNext()) names.add(c.getString(idx))
            names
        }

    fun toContentValues(
        json: JSONObject,
        allowed: Set<String>,
        exclude: Set<String>,
        overrides: Map<String, Long>,
    ): ContentValues {
        val cv = ContentValues()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in allowed || key in exclude || key in overrides) continue
            when (val v = json.get(key)) {
                JSONObject.NULL -> cv.putNull(key)
                is Int -> cv.put(key, v.toLong())
                is Long -> cv.put(key, v)
                is Double -> cv.put(key, v)
                is Boolean -> cv.put(key, if (v) 1L else 0L)
                else -> cv.put(key, v.toString())
            }
        }
        overrides.forEach { (k, v) -> if (k in allowed) cv.put(k, v) }
        return cv
    }
}