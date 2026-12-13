package com.fostiva.app.shuffle

import android.content.Context
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Smart Shuffle : Poids de similarité DJ v4
 *
 * Met à jour les poids pour correspondre à SimilarityCalculator.Weights v4 :
 *   - Ajout de wRhythm (rhythm fingerprint, 20%)
 *   - Suppression de wContext (contextReserved — réservé embeddings ML)
 *   - Redistribution du poids vers rhythm + mfcc
 *
 * Format JSON v4 :
 * {
 *   "w_mfcc"    : 0.24,
 *   "w_rhythm"  : 0.20,
 *   "w_chroma"  : 0.14,
 *   "w_mood"    : 0.12,
 *   "w_spectrum": 0.08,
 *   "w_energy"  : 0.08,
 *   "w_key"     : 0.06,
 *   "w_bpm"     : 0.04,
 *   "w_vocals"  : 0.04
 * }
 *
 * AJOUT v5 — DJ IA (champs optionnels, valeurs par défaut si absents) :
 * {
 *   "w_ai_effnet"        : 0.55,
 *   "w_ai_musicnn"       : 0.30,
 *   "w_ai_bpm_key"       : 0.15,
 *   "effnet_hard_veto"   : 0.35,
 *   "ai_trust"           : 0.70
 * }
 */
@Singleton
class SmartShuffleWeights @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val WEIGHTS_FILE = "smart_shuffle_weights.json"

        private const val DEFAULT_MFCC    = 0.24f
        private const val DEFAULT_RHYTHM  = 0.20f
        private const val DEFAULT_CHROMA  = 0.14f
        private const val DEFAULT_MOOD    = 0.12f
        private const val DEFAULT_SPECTRUM= 0.08f
        private const val DEFAULT_ENERGY  = 0.08f
        private const val DEFAULT_KEY     = 0.06f
        private const val DEFAULT_BPM     = 0.04f
        private const val DEFAULT_VOCALS  = 0.04f

        private const val DEFAULT_AI_EFFNET  = 0.55f
        private const val DEFAULT_AI_MUSICNN = 0.30f
        private const val DEFAULT_AI_BPM_KEY = 0.15f
        private const val DEFAULT_EFFNET_VETO = SimilarityCalculator.EFFNET_HARD_VETO_COS_SIM
        private const val DEFAULT_AI_TRUST    = SimilarityCalculator.DEFAULT_AI_TRUST
    }

    var wMfcc    : Float = DEFAULT_MFCC    ; private set
    var wRhythm  : Float = DEFAULT_RHYTHM  ; private set
    var wChroma  : Float = DEFAULT_CHROMA  ; private set
    var wMood    : Float = DEFAULT_MOOD    ; private set
    var wSpectrum: Float = DEFAULT_SPECTRUM; private set
    var wEnergy  : Float = DEFAULT_ENERGY  ; private set
    var wKey     : Float = DEFAULT_KEY     ; private set
    var wBpm     : Float = DEFAULT_BPM     ; private set
    var wVocals  : Float = DEFAULT_VOCALS  ; private set

    // ── DJ IA (v5) ───────────────────────────────────────────────────
    var wAiEffnet    : Float = DEFAULT_AI_EFFNET  ; private set
    var wAiMusicnn   : Float = DEFAULT_AI_MUSICNN ; private set
    var wAiBpmKey    : Float = DEFAULT_AI_BPM_KEY ; private set
    var effnetHardVeto: Float = DEFAULT_EFFNET_VETO; private set
    /** Poids de l'IA dans le blend IA/math (0 = 100% maison, 1 = 100% IA). */
    var aiTrust: Float = DEFAULT_AI_TRUST; private set

    init { load() }

    fun reload() = load()

    fun toCalculatorWeights() = SimilarityCalculator.Weights(
        mfcc    = wMfcc,
        rhythm  = wRhythm,
        chroma  = wChroma,
        mood    = wMood,
        spectrum= wSpectrum,
        energy  = wEnergy,
        key     = wKey,
        bpm     = wBpm,
        vocals  = wVocals,
    )

    fun toAiCalculatorWeights() = SimilarityCalculator.AiWeights(
        effnet  = wAiEffnet,
        musicnn = wAiMusicnn,
        bpmKey  = wAiBpmKey,
    )

    private fun load() {
        try {
            val json = context.assets.open(WEIGHTS_FILE).bufferedReader().use { it.readText() }
            val dto  = Gson().fromJson(json, WeightsDto::class.java)
            applyDto(dto)
            Timber.d("SmartShuffleWeights v4 : chargés depuis $WEIGHTS_FILE")
        } catch (e: Exception) {
            Timber.w("SmartShuffleWeights : $WEIGHTS_FILE absent — valeurs DJ v4 par défaut")
            applyDefaults()
        }
    }

    private fun applyDto(dto: WeightsDto) {
        val raw = floatArrayOf(
            dto.w_mfcc    ?.coerceIn(0f, 1f) ?: DEFAULT_MFCC,
            dto.w_rhythm  ?.coerceIn(0f, 1f) ?: DEFAULT_RHYTHM,
            dto.w_chroma  ?.coerceIn(0f, 1f) ?: DEFAULT_CHROMA,
            dto.w_mood    ?.coerceIn(0f, 1f) ?: DEFAULT_MOOD,
            dto.w_spectrum?.coerceIn(0f, 1f) ?: DEFAULT_SPECTRUM,
            dto.w_energy  ?.coerceIn(0f, 1f) ?: DEFAULT_ENERGY,
            dto.w_key     ?.coerceIn(0f, 1f) ?: DEFAULT_KEY,
            dto.w_bpm     ?.coerceIn(0f, 1f) ?: DEFAULT_BPM,
            dto.w_vocals  ?.coerceIn(0f, 1f) ?: DEFAULT_VOCALS,
        )
        val sum    = raw.sum()
        val factor = if (sum !in 0.98f..1.02f) {
            Timber.w("SmartShuffleWeights : normalisation auto (sum=$sum)")
            1f / sum
        } else 1f

        wMfcc    = raw[0] * factor
        wRhythm  = raw[1] * factor
        wChroma  = raw[2] * factor
        wMood    = raw[3] * factor
        wSpectrum= raw[4] * factor
        wEnergy  = raw[5] * factor
        wKey     = raw[6] * factor
        wBpm     = raw[7] * factor
        wVocals  = raw[8] * factor

        // ── DJ IA (v5) — normalisés séparément (famille de poids indépendante) ──
        val aiRaw = floatArrayOf(
            dto.w_ai_effnet ?.coerceIn(0f, 1f) ?: DEFAULT_AI_EFFNET,
            dto.w_ai_musicnn?.coerceIn(0f, 1f) ?: DEFAULT_AI_MUSICNN,
            dto.w_ai_bpm_key?.coerceIn(0f, 1f) ?: DEFAULT_AI_BPM_KEY,
        )
        val aiSum    = aiRaw.sum()
        val aiFactor = if (aiSum !in 0.98f..1.02f) 1f / aiSum else 1f
        wAiEffnet  = aiRaw[0] * aiFactor
        wAiMusicnn = aiRaw[1] * aiFactor
        wAiBpmKey  = aiRaw[2] * aiFactor

        effnetHardVeto = dto.effnet_hard_veto?.coerceIn(0f, 1f) ?: DEFAULT_EFFNET_VETO
        aiTrust        = dto.ai_trust?.coerceIn(0f, 1f) ?: DEFAULT_AI_TRUST
    }

    private fun applyDefaults() {
        wMfcc    = DEFAULT_MFCC;    wRhythm  = DEFAULT_RHYTHM
        wChroma  = DEFAULT_CHROMA;  wMood    = DEFAULT_MOOD
        wSpectrum= DEFAULT_SPECTRUM;wEnergy  = DEFAULT_ENERGY
        wKey     = DEFAULT_KEY;     wBpm     = DEFAULT_BPM
        wVocals  = DEFAULT_VOCALS
        wAiEffnet  = DEFAULT_AI_EFFNET
        wAiMusicnn = DEFAULT_AI_MUSICNN
        wAiBpmKey  = DEFAULT_AI_BPM_KEY
        effnetHardVeto = DEFAULT_EFFNET_VETO
        aiTrust        = DEFAULT_AI_TRUST
    }

    private data class WeightsDto(
        val w_mfcc    : Float? = null,
        val w_rhythm  : Float? = null,
        val w_chroma  : Float? = null,
        val w_mood    : Float? = null,
        val w_spectrum: Float? = null,
        val w_energy  : Float? = null,
        val w_key     : Float? = null,
        val w_bpm     : Float? = null,
        val w_vocals  : Float? = null,
        val w_ai_effnet : Float? = null,
        val w_ai_musicnn: Float? = null,
        val w_ai_bpm_key: Float? = null,
        val effnet_hard_veto: Float? = null,
        val ai_trust: Float? = null,
    )
}