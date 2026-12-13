package com.fostiva.app.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.util.Locale

/**
 * Fostiva — Audio : AudioProcessor ExoPlayer de l'égaliseur (NOUVEAU FICHIER)
 *
 * Inséré dans le pipeline de [androidx.media3.exoplayer.audio.DefaultAudioSink] (voir
 * FostivaMediaService.initPlayer) : l'EQ s'applique donc au PCM décodé, AVANT la sortie
 * — haut-parleur, Bluetooth, casque, DJ IA, linéaire, shuffle : un seul chemin, aucune
 * dépendance au matériel ni à l'ID de session audio (cause de l'ancien EQ muet, voir
 * [BiquadEqDsp]).
 *
 * - Restée "active" pour tout PCM 16/24/32 bits ou float : l'activation/désactivation
 *   de l'EQ ne change que les paramètres ([setSettings], lus au prochain buffer), jamais
 *   la configuration du pipeline → pas de coupure ni de reconfiguration du sink.
 * - Format inconnu → processeur inactif (pass-through) + log, jamais d'exception
 *   (une exception ici ferait échouer la lecture).
 * - Toutes les ~10 s d'audio traité : une ligne de log avec crête/RMS avant et après
 *   (preuve chiffrée de l'effet réel de l'EQ dans le fichier de logs).
 */
@OptIn(UnstableApi::class)
class EqAudioProcessor(
    private val onLog: (String) -> Unit,
) : BaseAudioProcessor() {

    private val dsp = BiquadEqDsp()

    @Volatile private var settings: EqSettings = EqSettings.FLAT
    private var format: PcmFormat = PcmFormat.INT16
    private var framesSinceLog = 0L
    private var framesPerLog = Long.MAX_VALUE
    private var buffersSeen = 0L

    /** Appelable depuis n'importe quel thread ; pris en compte au prochain buffer audio. */
    fun setSettings(s: EqSettings) {
        settings = s
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val fmt = when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> PcmFormat.INT16
            C.ENCODING_PCM_FLOAT -> PcmFormat.FLOAT32
            C.ENCODING_PCM_24BIT -> PcmFormat.INT24
            C.ENCODING_PCM_32BIT -> PcmFormat.INT32
            else -> {
                onLog("⚠ EQ INACTIF pour ce flux : encodage PCM non géré (encoding=${inputAudioFormat.encoding}, " +
                        "sr=${inputAudioFormat.sampleRate}, ch=${inputAudioFormat.channelCount}) — audio passé tel quel")
                return AudioFormat.NOT_SET
            }
        }
        if (inputAudioFormat.channelCount !in 1..8 || inputAudioFormat.sampleRate <= 0) {
            onLog("⚠ EQ INACTIF pour ce flux : format invalide (sr=${inputAudioFormat.sampleRate}, ch=${inputAudioFormat.channelCount})")
            return AudioFormat.NOT_SET
        }
        format = fmt
        dsp.configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        dsp.updateSettings(settings)
        framesSinceLog = 0
        framesPerLog = inputAudioFormat.sampleRate * 10L
        buffersSeen = 0
        onLog("EQ pipeline configuré : format=$fmt sr=${inputAudioFormat.sampleRate} ch=${inputAudioFormat.channelCount} " +
                "| ${settings.describe()} | ${dsp.describe()}")
        return inputAudioFormat // même format en sortie
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        dsp.updateSettings(settings)
        val wasBypass = dsp.bypass
        dsp.process(inputBuffer, format, out, format)
        out.flip()

        if (buffersSeen == 0L) {
            onLog("EQ premier buffer traité : ${size} octets, bypass=${dsp.bypass} (settings: ${settings.describe()})")
        }
        buffersSeen++
        val frameBytes = format.bytesPerSample * inputAudioFormat.channelCount
        framesSinceLog += size / frameBytes
        if (framesSinceLog >= framesPerLog) {
            framesSinceLog = 0
            val st = dsp.drainStats()
            if (st != null) {
                onLog(
                    String.format(
                        Locale.US,
                        "EQ mesure (~10s d'audio) : bypass=%s préampli=%.1fdB | crête entrée=%.3f sortie=%.3f | " +
                                "RMS entrée=%.4f sortie=%.4f (Δ=%+.2f dB) | écrêtages=%d | %s",
                        dsp.bypass, dsp.preampDb(), st.inPeak, st.outPeak, st.inRms, st.outRms, st.gainDb,
                        st.clippedSamples, settings.describe(),
                    ),
                )
            } else if (wasBypass) {
                onLog("EQ mesure : bypass (aucune modification du signal)")
            }
        }
    }

    override fun onFlush() {
        dsp.reset()
    }
}