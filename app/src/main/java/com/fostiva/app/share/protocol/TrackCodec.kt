package com.fostiva.app.share.protocol

import org.json.JSONObject

/**
 * Messages liés à un titre : en-tête (avec les analyses IA exportées en JSON opaque), fin et accusé.
 * Les analyses sont des chaînes JSON imbriquées : le protocole n'a pas besoin de connaître leurs colonnes.
 */
object TrackCodec {

    data class Header(val index: Int, val sizeBytes: Long, val featuresJson: String?, val djJson: String?)
    data class End(val index: Int, val bytes: Long, val sha256: String)
    data class Ack(val index: Int, val ok: Boolean, val reason: String)

    fun header(index: Int, sizeBytes: Long, featuresJson: String?, djJson: String?): String {
        val o = JSONObject().put("i", index).put("s", sizeBytes)
        featuresJson?.let { o.put("f", it) }
        djJson?.let { o.put("j", it) }
        return o.toString()
    }

    fun parseHeader(text: String): Header {
        val o = JSONObject(text)
        return Header(o.getInt("i"), o.getLong("s"), o.optString("f").ifEmpty { null }, o.optString("j").ifEmpty { null })
    }

    fun end(index: Int, bytes: Long, sha256: String): String =
        JSONObject().put("i", index).put("n", bytes).put("h", sha256).toString()

    fun parseEnd(text: String): End {
        val o = JSONObject(text)
        return End(o.getInt("i"), o.getLong("n"), o.getString("h"))
    }

    fun ack(index: Int, ok: Boolean, reason: String = ""): String =
        JSONObject().put("i", index).put("ok", ok).put("r", reason).toString()

    fun parseAck(text: String): Ack {
        val o = JSONObject(text)
        return Ack(o.getInt("i"), o.getBoolean("ok"), o.optString("r"))
    }

    fun done(sent: Int, failed: Int): String = JSONObject().put("sent", sent).put("failed", failed).toString()
}