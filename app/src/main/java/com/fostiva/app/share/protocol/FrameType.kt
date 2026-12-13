package com.fostiva.app.share.protocol

/** Types de trames du protocole Fostiva Share v1. */
object FrameType {
    // Poignée de main (en clair : ne contient aucun secret)
    const val HELLO: Byte = 0x01
    const val HELLO_ACK: Byte = 0x02

    // À partir d'ici : chiffré AES-GCM
    const val PROOF: Byte = 0x10
    const val MANIFEST_BEGIN: Byte = 0x11
    const val MANIFEST_PART: Byte = 0x12
    const val MANIFEST_END: Byte = 0x13
    const val DECISION: Byte = 0x14

    const val TRACK_HEADER: Byte = 0x20
    const val DATA: Byte = 0x21
    const val TRACK_END: Byte = 0x22
    const val TRACK_ACK: Byte = 0x23

    const val DONE: Byte = 0x30
    const val DONE_ACK: Byte = 0x31
    const val CANCEL: Byte = 0x3F

    fun name(type: Byte): String = when (type) {
        HELLO -> "HELLO"; HELLO_ACK -> "HELLO_ACK"; PROOF -> "PROOF"
        MANIFEST_BEGIN -> "MANIFEST_BEGIN"; MANIFEST_PART -> "MANIFEST_PART"; MANIFEST_END -> "MANIFEST_END"
        DECISION -> "DECISION"; TRACK_HEADER -> "TRACK_HEADER"; DATA -> "DATA"; TRACK_END -> "TRACK_END"
        TRACK_ACK -> "TRACK_ACK"; DONE -> "DONE"; DONE_ACK -> "DONE_ACK"; CANCEL -> "CANCEL"
        else -> "0x%02x".format(type)
    }
}