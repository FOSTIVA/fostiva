package com.fostiva.app.share.protocol

import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.crypto.FrameCipher
import com.fostiva.app.share.model.ShareException
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Canal chiffré bidirectionnel : trame = `[longueur:4][AES-GCM( type:1 + charge )]`.
 * Le type est DANS la partie chiffrée donc authentifié. Les lectures ont le délai d'inactivité du socket.
 */
class SecureChannel(
    private val input: DataInputStream,
    private val output: DataOutputStream,
    private val cipher: FrameCipher,
) {
    fun send(type: Byte, payload: ByteArray = EMPTY) {
        val sealed = cipher.seal(byteArrayOf(type) + payload)
        output.writeInt(sealed.size)
        output.write(sealed)
        output.flush()
    }

    fun sendText(type: Byte, text: String) = send(type, text.toByteArray(Charsets.UTF_8))

    fun receive(): Frame {
        val len = input.readInt()
        if (len < 17 || len > ShareConfig.MAX_FRAME_BYTES + 64)
            throw ShareException(UiText.res(R.string.share_error_invalid_connection), "trame chiffrée de taille $len refusée")
        val data = ByteArray(len)
        input.readFully(data)
        val plain = cipher.open(data)
        return Frame(plain[0], plain.copyOfRange(1, plain.size))
    }

    /** Lit une trame en exigeant un type précis (sinon : erreur de protocole, ou annulation du pair). */
    fun expect(type: Byte): Frame {
        val frame = receive()
        if (frame.type == FrameType.CANCEL)
            throw com.fostiva.app.share.model.ShareCancelledException(UiText.res(R.string.share_error_peer_cancelled))
        if (frame.type != type)
            throw ShareException(
                UiText.res(R.string.share_error_unexpected_exchange),
                "attendu ${FrameType.name(type)} reçu ${FrameType.name(frame.type)}",
            )
        return frame
    }

    private companion object {
        val EMPTY = ByteArray(0)
    }
}