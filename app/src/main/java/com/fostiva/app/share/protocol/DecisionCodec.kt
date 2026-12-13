package com.fostiva.app.share.protocol

import org.json.JSONArray
import org.json.JSONObject

/** Réponse du récepteur au manifeste : accepter ou non, et la liste des index déjà possédés à ignorer. */
object DecisionCodec {

    data class Decision(val accept: Boolean, val skip: Set<Int>)

    fun encode(accept: Boolean, skip: Collection<Int>): String {
        val array = JSONArray()
        skip.forEach { array.put(it) }
        return JSONObject().put("ok", accept).put("skip", array).toString()
    }

    fun decode(text: String): Decision {
        val json = JSONObject(text)
        val array = json.optJSONArray("skip") ?: JSONArray()
        return Decision(json.getBoolean("ok"), (0 until array.length()).map { array.getInt(it) }.toSet())
    }
}