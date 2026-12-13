package com.fostiva.app.share.intent

import android.content.Intent
import android.nfc.NfcAdapter
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.service.ShareSessionManager
import javax.inject.Inject
import javax.inject.Singleton

/** Point d'entrée unique des intents de partage (appelé par MainActivity au lancement et dans onNewIntent). */
@Singleton
class ShareIntentRouter @Inject constructor(
    private val manager: ShareSessionManager,
    private val log: ShareLog,
) {
    /** Renvoie true si l'intent était un jeton de partage (qu'il soit valide ou non). */
    fun handle(intent: Intent?): Boolean {
        val url = ShareIntentParser.tokenUrl(intent)
        if (url == null) {
            if (intent?.action == NfcAdapter.ACTION_NDEF_DISCOVERED) {
                log.w("INTENT", "tag NFC (NDEF_DISCOVERED) reçu mais aucun jeton Fostiva valide dedans (hôte=${intent.data?.host} chemin=${intent.data?.path})")
            }
            return false
        }
        log.i("INTENT", "jeton reçu via ${intent?.action} (${url.length} caractères)")
        manager.offerToken(url)
        return true
    }
}