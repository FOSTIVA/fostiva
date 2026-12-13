package com.fostiva.app.share.protocol

/** Une trame décodée : un type et sa charge utile (texte JSON ou octets bruts pour DATA). */
class Frame(val type: Byte, val payload: ByteArray) {
    fun text(): String = String(payload, Charsets.UTF_8)
}