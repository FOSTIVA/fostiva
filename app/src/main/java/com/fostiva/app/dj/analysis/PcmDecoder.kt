package com.fostiva.app.dj.analysis

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class DecodedAudio(val pcm16Mono: ByteArray, val sampleRate: Int)

/**
 * Fostiva — DJ IA v3 : décodeur audio basé sur MediaCodec/MediaExtractor (API
 * Android native), en remplacement de AudioDispatcherFactory.fromPipe() de
 * TarsosDSP.
 *
 * CORRECTIF (voir discussion — NoClassDefFoundError: be.tarsos.dsp.io.PipedAudioStream) :
 * le mécanisme "pipe" de TarsosDSP (PipedAudioStream/PipeDecoder, datant de 2016)
 * a un problème d'empaquetage dans ce projet — la classe existe bien dans le
 * .jar mais n'est pas chargeable au runtime. Ce bug est PRÉEXISTANT (le même
 * appel `fromPipe()` était déjà utilisé par shuffle/AudioFeatureExtractor.kt
 * avant qu'on ne touche à quoi que ce soit) — probablement jamais détecté avant
 * car les workers plantaient déjà plus tôt (bug Hilt, maintenant résolu).
 *
 * Ce décodeur produit du PCM 16 bits mono brut à la fréquence native du
 * fichier, ensuite enveloppé dans les classes TarsosDSP les plus simples et
 * stables (UniversalAudioInputStream + TarsosDSPAudioFormat), sans jamais
 * passer par le mécanisme "pipe" cassé.
 */
object PcmDecoder {

    private const val MAX_SECONDS = 600 // limite de sécurité (10 min) contre les fichiers anormalement longs
    private const val TIMEOUT_US = 10_000L

    /** Durée maximale réellement décodée (ms). Au-delà, un décodage « fichier entier » est tronqué : voir [AnalysisPipeline.canShare]. */
    const val MAX_DECODE_MS: Long = MAX_SECONDS * 1000L

    /**
     * @param startTimeUs position (µs) à partir de laquelle démarrer le décodage. 0 = début
     *   du fichier (comportement historique, inchangé pour tout appel existant qui ne
     *   précise pas ce paramètre — notamment DjDeepAnalysisWorker/BeatGridExtractor/
     *   StructureSegmenter, qui doivent garder une analyse sur le morceau ENTIER).
     * @param maxDurationUs si non-null, arrête le décodage après avoir produit cette durée
     *   (µs) de PCM — permet de ne décoder qu'un EXTRAIT (voir AudioFeatureExtractor, qui
     *   l'utilise pour l'estimation bpm/tonalité — voir discussion du 26/08, "analyse d'un
     *   extrait représentatif au milieu du morceau"). Si null, comportement historique
     *   (limité seulement par MAX_SECONDS, la garde-fou globale).
     * @param shouldAbort consulté à chaque tour de boucle : si true, le décodage s'arrête aussitôt et renvoie null.
     *   CORRECTIF (voir log-20261101_095849 : « ANNULATION songId=3649 … » suivie d'un décodage qui continuait 8 s
     *   jusqu'à la mort du processus) : une annulation du worker n'interrompait pas ce code bloquant, donc le marqueur
     *   de crash n'était jamais effacé et le morceau était ensuite blacklisté à tort. Les appelants passent
     *   `{ !coroutineContext.isActive }`.
     *
     * CORRECTIF PERFORMANCE (voir mêmes logs : ~19 s pour décoder un morceau entier de 4 min) : l'ancienne boucle
     * attendait jusqu'à 10 ms sur CHAQUE buffer de sortie, même quand des buffers d'entrée étaient disponibles
     * (≈ 9 000 tours × plusieurs ms). Désormais on alimente le décodeur sans attendre tant qu'il accepte de
     * l'entrée, et on ne bloque sur la sortie que lorsqu'on n'a rien pu lui donner. Mêmes octets en sortie
     * (même downmix, même troncature), seul le temps d'attente disparaît.
     */
    fun decodeToMono16Bit(
        filePath: String,
        targetSampleRate: Int? = null,
        startTimeUs: Long = 0L,
        maxDurationUs: Long? = null,
        shouldAbort: () -> Boolean = { false },
    ): DecodedAudio? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(filePath)

            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                Timber.w("PcmDecoder : aucune piste audio trouvée dans $filePath")
                return null
            }
            extractor.selectTrack(trackIndex)
            if (startTimeUs > 0L) {
                // SEEK_TO_CLOSEST_SYNC : le plus proche keyframe AVANT ou APRÈS startTimeUs
                // selon le codec — suffisant ici, on ne cherche qu'un point de départ
                // "raisonnablement proche" du milieu du morceau, pas une position exacte.
                extractor.seekTo(startTimeUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            val maxSamplesFromSafetyLimit = sampleRate.toLong() * MAX_SECONDS
            val maxSamples = if (maxDurationUs != null) {
                (sampleRate.toLong() * maxDurationUs / 1_000_000L).coerceAtMost(maxSamplesFromSafetyLimit)
            } else {
                maxSamplesFromSafetyLimit
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            // Sortie : PCM 16 bits mono, little-endian (downmix pendant la lecture), dans un tampon dimensionné
            // d'avance d'après la durée annoncée par le conteneur (évite les recopies ByteArrayOutputStream).
            val declaredUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            val expectedSamples = if (declaredUs > 0L) {
                (sampleRate.toLong() * declaredUs / 1_000_000L).coerceAtMost(maxSamples)
            } else 0L
            var pcm = ByteArray((expectedSamples * 2 + 65_536L).coerceIn(65_536L, Int.MAX_VALUE.toLong() - 8).toInt())
            var pcmLen = 0
            val bufferInfo = MediaCodec.BufferInfo()
            var sawInputEOS = false
            var sawOutputEOS = false
            var samplesWritten = 0L

            while (!sawOutputEOS) {
                if (shouldAbort()) return null
                var fed = false
                if (!sawInputEOS) {
                    val inputIndex = codec.dequeueInputBuffer(0L) // non bloquant : on ne perd plus 10 ms par tour
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                        val sampleSize = inputBuffer?.let { extractor.readSampleData(it, 0) } ?: -1
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEOS = true
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                        fed = true
                    }
                }

                // On ne bloque sur la sortie que si rien n'a pu être donné en entrée (décodeur plein ou fin de flux).
                val outputIndex = codec.dequeueOutputBuffer(bufferInfo, if (fed) 0L else TIMEOUT_US)
                if (outputIndex >= 0) {
                    val outBuf = codec.getOutputBuffer(outputIndex)
                    if (outBuf != null && bufferInfo.size > 0) {
                        outBuf.order(ByteOrder.LITTLE_ENDIAN)
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        val shorts = outBuf.asShortBuffer()
                        val frameCount = shorts.remaining() / channelCount
                        val needed = pcmLen + frameCount * 2
                        if (needed > pcm.size) pcm = pcm.copyOf(maxOf(needed, (pcm.size.toLong() * 3 / 2).coerceAtMost(Int.MAX_VALUE.toLong() - 8).toInt()))
                        for (frame in 0 until frameCount) {
                            var sum = 0
                            val base = frame * channelCount
                            for (ch in 0 until channelCount) sum += shorts.get(base + ch)
                            val mono = sum / channelCount
                            pcm[pcmLen++] = (mono and 0xFF).toByte()
                            pcm[pcmLen++] = ((mono shr 8) and 0xFF).toByte()
                        }
                        samplesWritten += frameCount
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) sawOutputEOS = true
                }
                if (samplesWritten >= maxSamples) break
            }

            val rawPcm = if (pcmLen == pcm.size) pcm else pcm.copyOf(pcmLen)
            if (targetSampleRate == null || targetSampleRate == sampleRate) {
                DecodedAudio(pcm16Mono = rawPcm, sampleRate = sampleRate)
            } else {
                DecodedAudio(pcm16Mono = resamplePcm16(rawPcm, sampleRate, targetSampleRate), sampleRate = targetSampleRate)
            }
        } catch (e: Exception) {
            Timber.w(e, "PcmDecoder : échec décodage $filePath")
            null
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }

    /**
     * Ré-échantillonne un PCM déjà décodé (même algorithme linéaire que lors d'un décodage avec `targetSampleRate`
     * — résultat identique à l'ancien chemin « décoder directement à ce taux »). Sert au pipeline à décodage unique.
     */
    fun resample(source: DecodedAudio, targetSampleRate: Int): DecodedAudio =
        if (source.sampleRate == targetSampleRate || source.pcm16Mono.isEmpty()) source
        else DecodedAudio(resamplePcm16(source.pcm16Mono, source.sampleRate, targetSampleRate), targetSampleRate)

    /** Extrait la fenêtre [startMs, startMs+durationMs) d'un PCM déjà décodé (bornée à sa longueur réelle). */
    fun slice(source: DecodedAudio, startMs: Long, durationMs: Long): DecodedAudio {
        val totalSamples = source.pcm16Mono.size / 2
        val from = (startMs * source.sampleRate / 1000L).coerceIn(0L, totalSamples.toLong()).toInt()
        val to = ((startMs + durationMs) * source.sampleRate / 1000L).coerceIn(from.toLong(), totalSamples.toLong()).toInt()
        return DecodedAudio(source.pcm16Mono.copyOfRange(from * 2, to * 2), source.sampleRate)
    }

    /**
     * Ré-échantillonnage linéaire simple sur du PCM 16 bits mono. Suffisant pour
     * l'analyse DSP/l'entrée d'un modèle (pas pour de la lecture audio hi-fi).
     */
    private fun resamplePcm16(input: ByteArray, fromRate: Int, toRate: Int): ByteArray {
        if (fromRate == toRate || input.isEmpty()) return input
        val inShorts = ShortBufferView(input)
        val ratio = toRate.toDouble() / fromRate.toDouble()
        val outputLength = (inShorts.size * ratio).toInt().coerceAtLeast(1)
        val output = ByteBuffer.allocate(outputLength * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until outputLength) {
            val srcPos = i / ratio
            val srcIndex = srcPos.toInt().coerceIn(0, inShorts.size - 1)
            val nextIndex = (srcIndex + 1).coerceAtMost(inShorts.size - 1)
            val frac = (srcPos - srcIndex).toFloat()
            val a = inShorts[srcIndex]
            val b = inShorts[nextIndex]
            output.putShort((a + (b - a) * frac).toInt().toShort())
        }
        return output.array()
    }

    /** Vue en lecture seule d'un ByteArray PCM 16 bits little-endian comme séquence de Float. */
    private class ShortBufferView(private val bytes: ByteArray) {
        private val shortBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val size: Int get() = shortBuffer.capacity()
        operator fun get(index: Int): Float = shortBuffer.get(index).toFloat()
    }
}