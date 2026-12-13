package com.fostiva.app.dj.analysis

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * Fostiva — DJ IA : utilitaire centralisé pour lire les tags multi-label (mood/thème,
 * instruments) stockés en JSON dans DjSongFeaturesEntity.
 *
 * IMPORTANT (correction suite à la conversion réelle des modèles Essentia, voir
 * discussion) : mtg_jamendo_moodtheme.tflite est un modèle SIGMOID multi-label (56
 * tags, chacun indépendant, pas de somme = 1) — il n'y a plus de têtes binaires
 * séparées "mood_happy", "mood_sad", etc. ni de modèle "danceability" dédié (aucun
 * modèle officiel disponible pour ça). Ce fichier centralise donc la lecture de ces
 * tags PAR NOM plutôt que par colonne dédiée, avec repli neutre si un tag précis est
 * absent du vocabulaire (voir mtg_jamendo_moodtheme_labels.json fourni par l'utilisateur).
 */
object MoodThemeTags {
    private val gson = Gson()
    private val mapType = object : TypeToken<Map<String, Float>>() {}.type

    /** Tags dont le score corrèle plausiblement avec l'énergie perçue — moyenne des présents. */
    private val ENERGY_PROXY_TAGS = listOf("party", "energetic", "action", "uplifting", "sport", "epic")

    fun parse(json: String?): Map<String, Float> {
        if (json.isNullOrBlank()) return emptyMap()
        return try {
            gson.fromJson<Map<String, Float>>(json, mapType) ?: emptyMap()
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun tag(map: Map<String, Float>, name: String, neutral: Float = MetadataFallback.NEUTRAL_SIMILARITY): Float =
        map[name] ?: neutral

    /** Proxy de valence (positif/négatif) — utilise directement le tag "happy" s'il existe. */
    fun valenceProxy(map: Map<String, Float>): Float = map["happy"] ?: MetadataFallback.NEUTRAL_SIMILARITY

    /** Proxy d'énergie — moyenne des tags plausiblement énergiques présents dans le vocabulaire du modèle. */
    fun energyProxy(map: Map<String, Float>): Float {
        val present = ENERGY_PROXY_TAGS.mapNotNull { map[it] }
        return if (present.isEmpty()) MetadataFallback.NEUTRAL_SIMILARITY else present.average().toFloat()
    }

    /** Similarité entre deux jeux de tags (cosinus sur les clés communes, neutre si aucune clé commune). */
    fun similarity(mapA: Map<String, Float>, mapB: Map<String, Float>): Float {
        val commonKeys = mapA.keys.intersect(mapB.keys)
        if (commonKeys.isEmpty()) return MetadataFallback.NEUTRAL_SIMILARITY
        var dot = 0f; var normA = 0f; var normB = 0f
        for (k in commonKeys) {
            val a = mapA[k]!!; val b = mapB[k]!!
            dot += a * b; normA += a * a; normB += b * b
        }
        val denom = kotlin.math.sqrt(normA) * kotlin.math.sqrt(normB)
        return if (denom < 1e-6f) MetadataFallback.NEUTRAL_SIMILARITY else (dot / denom).coerceIn(0f, 1f)
    }

    fun toJson(map: Map<String, Float>): String = gson.toJson(map)

    /** Garde uniquement les N tags les plus élevés au-dessus d'un seuil (limite la taille stockée). */
    fun topN(all: Map<String, Float>, n: Int, threshold: Float = 0.1f): Map<String, Float> =
        all.filterValues { it >= threshold }.entries.sortedByDescending { it.value }.take(n)
            .associate { it.key to it.value }
}
