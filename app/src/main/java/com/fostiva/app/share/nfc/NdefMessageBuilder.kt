package com.fostiva.app.share.nfc

import java.io.ByteArrayOutputStream

/**
 * Construit le message NDEF du tag émulé : 2 enregistrements.
 *  1. URI https (le jeton) — ouvre Fostiva via les App Links / le filtre NDEF_DISCOVERED.
 *  2. Android Application Record (AAR) — force l'ouverture de Fostiva si installé, sinon la fiche Play Store.
 */
object NdefMessageBuilder {

    private const val URI_PREFIX_HTTPS: Byte = 0x04 // code NFC Forum pour « https:// »

    fun build(url: String, packageName: String): ByteArray {
        val rest = url.removePrefix("https://")
        val uriPayload = byteArrayOf(URI_PREFIX_HTTPS) + rest.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(record(first = true, last = false, tnf = 0x01, type = "U".toByteArray(), payload = uriPayload))
        out.write(record(first = false, last = true, tnf = 0x04, type = "android.com:pkg".toByteArray(), payload = packageName.toByteArray(Charsets.UTF_8)))
        return out.toByteArray()
    }

    private fun record(first: Boolean, last: Boolean, tnf: Int, type: ByteArray, payload: ByteArray): ByteArray {
        val shortRecord = payload.size < 256
        var flags = tnf
        if (first) flags = flags or 0x80
        if (last) flags = flags or 0x40
        if (shortRecord) flags = flags or 0x10
        val out = ByteArrayOutputStream()
        out.write(flags)
        out.write(type.size)
        if (shortRecord) {
            out.write(payload.size)
        } else {
            out.write(payload.size ushr 24); out.write(payload.size ushr 16); out.write(payload.size ushr 8); out.write(payload.size)
        }
        out.write(type)
        out.write(payload)
        return out.toByteArray()
    }
}