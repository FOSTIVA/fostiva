package com.fostiva.app.share.protocol

import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.model.ShareException
import java.io.DataInputStream
import java.io.DataOutputStream

/** Trames en clair `[longueur:4][type:1][charge]`, utilisées uniquement pour HELLO / HELLO_ACK. */
object PlainFrameIO {

    fun write(out: DataOutputStream, type: Byte, payload: ByteArray) {
        out.writeInt(1 + payload.size)
        out.writeByte(type.toInt())
        out.write(payload)
        out.flush()
    }

    fun read(input: DataInputStream): Frame {
        val len = input.readInt()
        if (len < 1 || len > ShareConfig.MAX_PLAIN_FRAME_BYTES)
            throw ShareException(UiText.res(R.string.share_error_invalid_connection), "trame en clair de taille $len refusée")
        val type = input.readByte()
        val payload = ByteArray(len - 1)
        input.readFully(payload)
        return Frame(type, payload)
    }
}