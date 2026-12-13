package com.fostiva.app.share.crypto

import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.model.ShareException
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM par trame. Le nonce (12 octets) = 1 octet de direction + 3 octets nuls + compteur 64 bits :
 * un compteur par sens, donc jamais deux fois le même nonce avec la même clé. Un compteur désynchronisé
 * (trame rejouée, perdue ou réordonnée) fait échouer le déchiffrement.
 */
class FrameCipher(
    private val key: SecretKey,
    private val sendDirection: Byte,
    private val receiveDirection: Byte,
) {
    private var sendCounter = 0L
    private var receiveCounter = 0L

    fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv(sendDirection, sendCounter++)))
        return cipher.doFinal(plain)
    }

    fun open(data: ByteArray): ByteArray {
        try {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv(receiveDirection, receiveCounter++)))
            return cipher.doFinal(data)
        } catch (e: GeneralSecurityException) {
            throw ShareException(
                UiText.res(R.string.share_error_secure_exchange_invalid),
                "AES-GCM: déchiffrement impossible (compteur=${receiveCounter - 1}) ${e.javaClass.simpleName}",
                e,
            )
        }
    }

    private fun iv(direction: Byte, counter: Long): ByteArray {
        val iv = ByteArray(12)
        iv[0] = direction
        for (i in 0 until 8) iv[4 + i] = (counter ushr (56 - 8 * i)).toByte()
        return iv
    }

    companion object {
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        const val DIRECTION_EMITTER: Byte = 0x45 // 'E'
        const val DIRECTION_RECEIVER: Byte = 0x52 // 'R'
    }
}