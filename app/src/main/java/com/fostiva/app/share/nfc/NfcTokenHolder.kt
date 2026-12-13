package com.fostiva.app.share.nfc

/**
 * URL du jeton actuellement « diffusée » par NFC. Renseignée par la session émetteur tant qu'elle attend
 * un pair, effacée ensuite : hors session, le service d'émulation répond « fichier introuvable » et
 * un lecteur NFC ne voit donc aucun tag.
 */
object NfcTokenHolder {
    @Volatile
    var url: String? = null
        private set

    fun set(tokenUrl: String) { url = tokenUrl }
    fun clear() { url = null }

    /** Message NDEF courant (URI + Android Application Record) ou null s'il n'y a pas de session. */
    fun ndefBytes(packageName: String): ByteArray? = url?.let { NdefMessageBuilder.build(it, packageName) }
}