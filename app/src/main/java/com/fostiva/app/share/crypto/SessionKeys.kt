package com.fostiva.app.share.crypto

import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** Dérive la clé AES-256 de session à partir du secret du jeton (hors bande) et des deux nonces. */
object SessionKeys {

    private val INFO = "Fostiva-SHARE-v1 session key".toByteArray()

    fun derive(secret: ByteArray, emitterNonce: ByteArray, receiverNonce: ByteArray): SecretKey {
        val raw = Hkdf.derive(secret, emitterNonce + receiverNonce, INFO, 32)
        return SecretKeySpec(raw, "AES")
    }
}