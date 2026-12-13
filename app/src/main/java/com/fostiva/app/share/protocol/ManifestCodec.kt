package com.fostiva.app.share.protocol

import org.json.JSONArray
import org.json.JSONObject

/** Manifeste envoyé en plusieurs parties (MANIFEST_BEGIN, N × MANIFEST_PART, MANIFEST_END). */
object ManifestCodec {

    /**
     * [playlist] (champ optionnel « p ») : nom de la playlist quand l'émetteur partage une playlist entière.
     * Le récepteur recrée alors la playlist dans l'ordre du manifeste. Un champ de plus dans un JSON est ignoré par
     * les anciennes versions : le protocole reste en version 1 et les deux sens restent compatibles.
     */
    fun begin(count: Int, totalBytes: Long, playlist: String? = null): String =
        JSONObject().put("n", count).put("b", totalBytes)
            .apply { if (!playlist.isNullOrBlank()) put("p", playlist) }
            .toString()

    fun parseBegin(text: String): Pair<Int, Long> {
        val json = JSONObject(text)
        return json.getInt("n") to json.getLong("b")
    }

    class Begin(val count: Int, val totalBytes: Long, val playlist: String?)

    fun parseBeginFull(text: String): Begin {
        val json = JSONObject(text)
        return Begin(json.getInt("n"), json.getLong("b"), json.optString("p").trim().ifEmpty { null })
    }

    fun part(entries: List<ManifestEntry>): String {
        val array = JSONArray()
        entries.forEach {
            array.put(
                JSONObject().put("i", it.index).put("t", it.title).put("a", it.artist).put("l", it.album)
                    .put("s", it.sizeBytes).put("d", it.durationMs).put("h", it.sha256).put("e", it.ext)
            )
        }
        return JSONObject().put("e", array).toString()
    }

    fun parsePart(text: String): List<ManifestEntry> {
        val array = JSONObject(text).getJSONArray("e")
        return (0 until array.length()).map { k ->
            val o = array.getJSONObject(k)
            ManifestEntry(
                index = o.getInt("i"), title = o.optString("t"), artist = o.optString("a"), album = o.optString("l"),
                sizeBytes = o.getLong("s"), durationMs = o.optLong("d"), sha256 = o.getString("h"), ext = o.optString("e"),
            )
        }
    }
}