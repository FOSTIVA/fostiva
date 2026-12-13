package com.fostiva.app.data.model

import com.fostiva.app.util.AppVersion
import kotlin.math.sqrt

/**
 * Fostiva — Modèle domaine : Features audio (Smart Shuffle DJ Autonome)
 *
 * VERSION 2 — Ajout de dimensions multi-spectrales pour le DJ IA :
 *   - chromaMean / chromaVariance  : signature harmonique (Chroma / HPCP)
 *   - spectralCentroid             : "brillance" du son (timbre)
 *   - spectralRolloff              : fréquence de coupure spectrale
 *   - spectralFlux                 : variation spectrale frame à frame
 *   - zeroCrossingRate             : rugosité / tonalité
 *   - harmonicRatio                : rapport harmonique/percussif
 *   - loudnessLufs                 : loudness intégrée (LUFS approximé)
 *   - valence                      : valence émotionnelle estimée [0,1]
 *   - arousal                      : énergie perçue estimée [0,1]
 *   - hasVocals                    : présence de voix détectée
 *   - tempoConfidence              : fiabilité de l'estimation BPM [0,1]
 *
 * Formule de similarité (voir SimilarityCalculator) :
 *   score = w_embed·sim_embed + w_mfcc·sim_mfcc + w_chroma·sim_chroma +
 *           w_spec·sim_spec + w_energy·sim_energy + w_key·sim_key +
 *           w_mood·sim_mood + w_bpm·sim_bpm
 *
 * CURRENT_ANALYSIS_VERSION bumped à 2 pour déclencher une ré-analyse
 * des pistes analysées avec la v1 (schéma incomplet).
 */
data class SongFeatures(

    /** FK vers Song.id. */
    val songId: Long,

    // ── Rythme ────────────────────────────────────────────────────────
    /** BPM détecté. Plage typique : 60–200. 0f si inconnu. */
    val bpm: Float,

    /** Confiance dans l'estimation BPM [0,1]. */
    val tempoConfidence: Float = 0.5f,

    // ── Timbre spectral (MFCC) ────────────────────────────────────────
    /**
     * MFCC 13D moyennés sur la piste (Mel-Frequency Cepstral Coefficients).
     * C'est le descripteur timbral de référence (poids 20%).
     */
    val mfcc: FloatArray,

    // ── Spectre ───────────────────────────────────────────────────────
    /** Centroïde spectral normalisé [0,1] — "brillance" du son. */
    val spectralCentroid: Float = 0.5f,

    /** Spectral rolloff normalisé [0,1] — fréquence de coupure haute. */
    val spectralRolloff: Float = 0.5f,

    /** Spectral flux moyen — variation spectrale frame à frame [0,1]. */
    val spectralFlux: Float = 0.5f,

    /** Zero-crossing rate normalisé [0,1] — rugosité / tonalité. */
    val zeroCrossingRate: Float = 0.5f,

    // ── Harmonie ─────────────────────────────────────────────────────
    /**
     * Chroma 12D (Pitch Class Profile) moyenné sur la piste.
     * Capture la signature harmonique indépendamment de l'octave.
     * Taille : 12 (C, C#, D, D#, E, F, F#, G, G#, A, A#, B).
     */
    val chromaMean: FloatArray = FloatArray(CHROMA_SIZE),

    /** Variance du vecteur chroma (dynamisme harmonique). */
    val chromaVariance: Float = 0f,

    /** Tonalité musicale (Krumhansl–Schmuckler). Ex: "C", "G#". Null si non détectée. */
    val musicalKey: String?,

    /** Mode : "major" ou "minor". Null si non détecté. */
    val mode: String?,

    // ── Énergie / Dynamique ───────────────────────────────────────────
    /** Énergie RMS normalisée [0,1]. */
    val energyRms: Float,

    /** Rapport harmonique/percussif [0,1]. 0=tout percussif, 1=tout harmonique. */
    val harmonicRatio: Float = 0.5f,

    /** Loudness intégrée approximée (LUFS normalisée → [0,1]). */
    val loudnessLufs: Float = 0.5f,

    // ── Voix ──────────────────────────────────────────────────────────
    /** True si une voix a été détectée (ZCR + énergie haute fréquence). */
    val hasVocals: Boolean = false,

    // ── Émotion / Mood (dérivé des features audio) ────────────────────
    /**
     * Valence estimée [0,1] — triste (0) ↔ joyeux (1).
     * Dérivé de : mode (majeur/mineur) + chroma + énergie.
     */
    val valence: Float = 0.5f,

    /**
     * Arousal estimé [0,1] — calme (0) ↔ énergique (1).
     * Dérivé de : RMS energy + BPM normalisé + spectral flux.
     */
    val arousal: Float = 0.5f,

    // ── DJ IA (EffNet-Discogs + MusiCNN) ────────────────────────────────
    /**
     * Embedding de style/genre EffNet-Discogs (dim variable selon le modèle,
     * typiquement 1280). Null si le modèle n'est pas installé ou piste non
     * (encore) analysée par l'IA — le DJ retombe alors sur le calcul maison.
     */
    val effnetEmbedding: FloatArray? = null,

    /**
     * Probabilités des 50 tags mood/genre MusiCNN (voir AiDjConstants.MUSICNN_TAG_LABELS).
     * Null si le modèle n'est pas installé ou piste non (encore) analysée par l'IA.
     */
    val musicnnTags: FloatArray? = null,

    // ── Métadonnées d'analyse ─────────────────────────────────────────
    val analysisVersion: Int = AppVersion.FEATURES_ANALYSIS,
    val analyzedAt: Long = System.currentTimeMillis(),

    ) {
    /** true si au moins un des deux embeddings IA est présent. */
    val hasAiFeatures: Boolean get() = effnetEmbedding != null || musicnnTags != null

    // ── Similarité cosinus MFCC ───────────────────────────────────────

    fun cosineSimilarityMfcc(other: SongFeatures): Float =
        cosineSimArray(mfcc, other.mfcc)

    fun mfccDistance(other: SongFeatures): Float = 1f - cosineSimilarityMfcc(other)

    // ── Similarité cosinus Chroma ─────────────────────────────────────

    fun cosineSimilarityChroma(other: SongFeatures): Float =
        cosineSimArray(chromaMean, other.chromaMean)

    // ── Helpers ───────────────────────────────────────────────────────

    companion object {
        // Version d'analyse : voir AppVersion.FEATURES_ANALYSIS (source unique des versions).
        const val MFCC_SIZE   = 13
        const val CHROMA_SIZE = 12
    }
}

// ── Cosine similarity pour FloatArray ────────────────────────────────────────

internal fun cosineSimArray(a: FloatArray, b: FloatArray): Float {
    if (a.isEmpty() || a.size != b.size) return 0.5f
    var dot = 0f; var normA = 0f; var normB = 0f
    for (i in a.indices) {
        dot   += a[i] * b[i]
        normA += a[i] * a[i]
        normB += b[i] * b[i]
    }
    val denom = sqrt(normA) * sqrt(normB)
    return if (denom == 0f) 0.5f else ((dot / denom + 1f) / 2f) // [-1,1] → [0,1]
}