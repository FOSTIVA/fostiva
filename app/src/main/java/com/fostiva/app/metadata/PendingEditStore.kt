package com.fostiva.app.metadata

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

/**
 * Fostiva — File d'attente PERSISTANTE des modifications différées.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER
 * ════════════════════════════════════════════════════════════════════
 * Une piste en cours de lecture (ou sur le point de l'être : le « suivant ») n'est jamais modifiée ni
 * déplacée sous les pieds du lecteur. Sa modification attend ici, dans un petit fichier JSON
 * (filesDir/pending_metadata_edits.json), et survit donc à la fermeture de l'app. [SongMetadataManager]
 * la reprend dès que la piste n'est plus protégée. Pendant l'attente, base ET fichier restent
 * inchangés : ils continuent de dire la même chose.
 */
class PendingEditStore(context: Context, private val log: TagsLog) {

    private val file = File(context.filesDir, "pending_metadata_edits.json")
    private val gson = Gson()
    private val type = object : TypeToken<List<EditRequest>>() {}.type
    private val lock = Any()
    private val items: MutableList<EditRequest> = load()

    fun all(): List<EditRequest> = synchronized(lock) { items.toList() }

    fun isNotEmpty(): Boolean = synchronized(lock) { items.isNotEmpty() }

    fun pendingSongCount(): Int = synchronized(lock) { items.sumOf { it.songIds.size } }

    fun add(request: EditRequest) = synchronized(lock) {
        items.add(request)
        save()
        log.i("File d'attente", "ajout : ${request.describe()} — total en attente : ${items.sumOf { it.songIds.size }} piste(s)")
    }

    /** Retire [doneIds] de [request] ; la demande disparaît quand elle n'a plus aucune piste. */
    fun removeIds(request: EditRequest, doneIds: Set<Long>) = synchronized(lock) {
        val idx = items.indexOf(request)
        if (idx < 0) return@synchronized
        val left = request.songIds.filter { it !in doneIds }
        if (left.isEmpty()) items.removeAt(idx) else items[idx] = request.copy(songIds = left)
        save()
        log.i("File d'attente", "retrait de ${doneIds.size} piste(s) — reste ${items.sumOf { it.songIds.size }} piste(s) en attente")
    }

    fun referencesArtwork(path: String): Boolean = synchronized(lock) { items.any { it.artworkFile == path } }

    private fun load(): MutableList<EditRequest> = try {
        if (file.exists()) {
            val list: List<EditRequest> = gson.fromJson(file.readText(), type) ?: emptyList()
            log.i("File d'attente", "chargée depuis le disque : ${list.sumOf { it.songIds.size }} piste(s) en attente")
            list.toMutableList()
        } else mutableListOf()
    } catch (t: Throwable) {
        log.e("File d'attente", "fichier illisible — file vidée", t)
        mutableListOf()
    }

    private fun save() {
        try {
            if (items.isEmpty()) file.delete() else file.writeText(gson.toJson(items))
        } catch (t: Throwable) {
            log.e("File d'attente", "écriture du fichier impossible", t)
        }
    }
}