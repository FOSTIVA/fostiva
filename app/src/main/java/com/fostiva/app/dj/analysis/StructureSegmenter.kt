package com.fostiva.app.dj.analysis

import be.tarsos.dsp.AudioDispatcher
import be.tarsos.dsp.AudioEvent
import be.tarsos.dsp.AudioProcessor
import be.tarsos.dsp.io.TarsosDSPAudioFormat
import be.tarsos.dsp.io.UniversalAudioInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.ByteArrayInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

data class StructurePoints(
    val safeExitPointMs: Long,
    val safeEntryPointMs: Long,
    val confidence: Float,
)

/**
 * Fostiva — DJ IA : détection ALLÉGÉE de points de mix sûrs (pas une segmentation
 * complète intro/couplet/refrain/pont/outro — voir note ci-dessous).
 *
 * Technique : courbe d'énergie RMS par fenêtre glissante sur toute la piste.
 *   - Point de SORTIE sûr : dernière zone soutenue de faible énergie relative dans
 *     la dernière tranche de la piste (proxy d'un "outro" — un morceau qui se termine
 *     par une baisse d'énergie, ce qui est le cas de la grande majorité des morceaux
 *     produits commercialement).
 *   - Point d'ENTRÉE sûr : premier moment, dans la première tranche de la piste, où
 *     l'énergie devient stable après le tout début (évite de démarrer un fondu en
 *     pleine intro silencieuse ou en plein premier coup de caisse).
 *
 * CORRECTIF (voir discussion — NoClassDefFoundError) : le décodage passe par
 * PcmDecoder (MediaCodec natif Android) au lieu de AudioDispatcherFactory.fromPipe()
 * de TarsosDSP (mécanisme "pipe" cassé dans ce projet) — voir BeatGridExtractor
 * pour le détail du diagnostic.
 *
 * NOTE — simplification volontaire par rapport à une vraie matrice d'auto-similarité
 * MFCC/chroma (segmentation intro/couplet/refrain complète) : cette version RMS est
 * beaucoup plus légère à calculer sur 45000 morceaux et couvre déjà le cas d'usage
 * principal (ne pas mixer en plein milieu d'un refrain). Piste d'amélioration future
 * documentée mais non prioritaire pour la v1.
 */
@Singleton
class StructureSegmenter @Inject constructor() {

    private companion object {
        const val BUFFER_SIZE = 2048
        const val BUFFER_OVERLAP = 1024
    }

    suspend fun extract(decoded: DecodedAudio?, durationMs: Long): StructurePoints = withContext(Dispatchers.Default) {
        if (durationMs <= 0L) return@withContext StructurePoints(-1, -1, 0f)

        val rmsCurve = mutableListOf<Float>() // une valeur par fenêtre, ~46ms/fenêtre à ce buffer/overlap
        try {
            if (decoded == null || decoded.pcm16Mono.isEmpty()) {
                Timber.w("StructureSegmenter : décodage vide")
                return@withContext StructurePoints(-1, -1, 0f)
            }
            val format = TarsosDSPAudioFormat(decoded.sampleRate.toFloat(), 16, 1, true, false)
            val stream = UniversalAudioInputStream(ByteArrayInputStream(decoded.pcm16Mono), format)
            val dispatcher = AudioDispatcher(stream, BUFFER_SIZE, BUFFER_OVERLAP)
            dispatcher.addAudioProcessor(object : AudioProcessor {
                override fun process(audioEvent: AudioEvent): Boolean {
                    val buffer = audioEvent.floatBuffer
                    var sum = 0.0
                    for (v in buffer) sum += v * v
                    rmsCurve.add(sqrt(sum / buffer.size).toFloat())
                    return true
                }
                override fun processingFinished() {}
            })
            dispatcher.run()
        } catch (e: Exception) {
            Timber.w(e, "StructureSegmenter : échec calcul RMS")
            return@withContext StructurePoints(-1, -1, 0f)
        }

        if (rmsCurve.size < 20) return@withContext StructurePoints(-1, -1, 0.1f)

        val msPerFrame = durationMs.toFloat() / rmsCurve.size.toFloat()
        val overallMax = rmsCurve.max().coerceAtLeast(1e-6f)
        val normalized = rmsCurve.map { it / overallMax }

        val edgeFrames = (rmsCurve.size * DjModelConstants.STRUCTURE_EDGE_SEARCH_FRACTION).toInt().coerceAtLeast(5)  // ── Point de sortie : cherche, dans la dernière tranche, la plus longue zone
//    soutenue sous 50% de l'énergie max, on garde son DÉBUT.
        val tailStart = (rmsCurve.size - edgeFrames).coerceAtLeast(0)
        var exitFrame = rmsCurve.size - 1
        var bestRunLength = 0
        var runStart = -1
        var i = tailStart
        while (i < normalized.size) {
            if (normalized[i] < 0.5f) {
                if (runStart == -1) runStart = i
                val runLength = i - runStart
                if (runLength > bestRunLength) {
                    bestRunLength = runLength
                    exitFrame = runStart
                }
            } else {
                runStart = -1
            }
            i++
        }

        // ── Point d'entrée : première frame, dans la première tranche, où l'énergie
//    dépasse 30% du max et le reste sur au moins 5 frames consécutives.
        var entryFrame = 0
        var j = 0
        while (j < edgeFrames.coerceAtMost(normalized.size - 5)) {
            if ((0 until 5).all { normalized.getOrElse(j + it) { 0f } > 0.3f }) {
                entryFrame = j
                break
            }
            j++
        }

        val confidence = if (bestRunLength >= 3) 0.7f else 0.35f

        StructurePoints(
            safeExitPointMs = (exitFrame * msPerFrame).toLong(),
            safeEntryPointMs = (entryFrame * msPerFrame).toLong(),
            confidence = confidence,
        )
    }
}