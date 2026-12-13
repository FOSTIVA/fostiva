package com.fostiva.app.share.intent

import android.content.Intent
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import com.fostiva.app.share.token.ShareTokenCodec

/** Extrait l'URL du jeton d'un Intent : lien ouvert (QR via l'appareil photo) ou tag NFC (NDEF_DISCOVERED). */
object ShareIntentParser {

    fun tokenUrl(intent: Intent?): String? {
        if (intent == null) return null
        intent.dataString?.takeIf { ShareTokenCodec.looksLikeToken(it) }?.let { return it }
        if (intent.action == NfcAdapter.ACTION_NDEF_DISCOVERED) {
            @Suppress("DEPRECATION")
            val messages = intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES) ?: return null
            for (message in messages) {
                val records = (message as? NdefMessage)?.records ?: continue
                for (record in records) {
                    val url = record.toUri()?.toString()
                    if (ShareTokenCodec.looksLikeToken(url)) return url
                }
            }
        }
        return null
    }
}