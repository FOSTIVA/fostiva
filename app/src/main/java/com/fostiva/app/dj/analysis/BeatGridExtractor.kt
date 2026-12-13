package com.fostiva.app.dj.analysis

import com.fostiva.app.dj.transition.AnalysisFocus
import com.fostiva.app.dj.transition.BeatAnalysisMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

data class BeatGrid(
    /** Position (ms, à l'intérieur d'une période de battement) du 1er temps fort détecté. */
    val phaseMs: Float,
    /** Fiabilité de l'alignement [0, 1] : contraste de la grille (≈ 0,5 = hasard/bruit, ≥ 0,75 = pulsation nette). */
    val confidence: Float,
    /** BPM issu du même calcul que la grille (0 si aucune pulsation exploitable). */
    val bpm: Double = 0.0,
)

/**
 * Fostiva — DJ IA : détecte tempo, phase et fiabilité de la grille de battements.
 *
 * REFONTE (voir logs de session) : l'ancienne version se calait sur un BPM déjà approximatif (histogramme
 * d'intervalles par pas de 10 ms) avec 20 phases candidates et une « confiance » qui valait ~0,25, soit le niveau du
 * hasard — jamais exploitable. Elle délègue désormais à [BeatAnalysisMath], le calcul qu'utilise aussi le moteur de
 * mixage (enveloppes par bande, autocorrélation, ajustement d'un peigne sur la grosse caisse). Le paramètre
 * [knownBpm] est conservé pour compatibilité d'appel mais n'est plus nécessaire : le BPM est ré-estimé ici et
 * renvoyé dans [BeatGrid.bpm].
 */
@Singleton
class BeatGridExtractor @Inject constructor() {

    @Suppress("UNUSED_PARAMETER")
    suspend fun extract(decoded: DecodedAudio?, knownBpm: Float): BeatGrid = withContext(Dispatchers.Default) {
        if (decoded == null || decoded.pcm16Mono.isEmpty()) {
            Timber.w("BeatGridExtractor : décodage vide")
            return@withContext BeatGrid(phaseMs = 0f, confidence = 0f)
        }
        val analysis = try {
            BeatAnalysisMath.analyzePcm16Mono(decoded.pcm16Mono, decoded.sampleRate, AnalysisFocus.HEAD)
        } catch (e: Exception) {
            Timber.w(e, "BeatGridExtractor : échec analyse")
            null
        } ?: return@withContext BeatGrid(phaseMs = 0f, confidence = 0.1f)

        if (!analysis.hasGrid) return@withContext BeatGrid(phaseMs = 0f, confidence = analysis.confidence)
        val period = analysis.periodMs
        val phase = ((analysis.firstBeatMs % period) + period) % period
        BeatGrid(phaseMs = phase.toFloat(), confidence = analysis.confidence, bpm = analysis.bpm)
    }
}