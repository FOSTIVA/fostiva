package com.fostiva.app.dj.transition

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.fostiva.app.dj.analysis.DjModelConstants
import timber.log.Timber
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Fostiva — F-Mix : décodage COMPLET et SÉQUENTIEL d'un morceau en WAV PCM16 stéréo à fréquence unique (voir [DjModelConstants.MIX_PCM_RATE]).
 *
 * Remplace StereoWindowDecoder. Pourquoi : le décodeur par fenêtre faisait un seek dans le MP3 ; or un MP3 n'a pas de temps absolu
 * (après un seek, MediaExtractor ESTIME le temps depuis la position en octets), alors qu'ExoPlayer coupait dans sa propre timeline :
 * les logs montraient des écarts de −1 004 à +618 ms entre coupe planifiée et coupe jouée. Ici : AUCUN seek, aucun timestamp du codec
 * utilisé — chaque échantillon est compté. Le temps d'un morceau est donc exactement `frames / fréquence`.
 *
 * Pendant le flux, on capte aussi : l'enveloppe 3 bandes ([EnvelopeBuilder]), la crête et la loudness. En fin de décodage, un gain
 * unique (normalisation vers [DjModelConstants.MIX_TARGET_LOUDNESS_DB], borné, sans jamais écrêter) est appliqué par une passe d'E/S
 * sur le fichier (sautée si l'écart est négligeable) : tous les morceaux F-Mix ont ainsi la même loudness.
 *
 * Annulation coopérative ([cancel] testé à chaque buffer) ; 100 % hors ligne ; bascule sur `content://` si besoin.
 */
internal object MixPcmDecoder {

    private const val TIMEOUT_US = 10_000L
    private const val MAX_IDLE_LOOPS = 3_000

    class Result(
        val frames: Long,
        val sampleRate: Int,
        val durationMs: Long,
        val peak: Float,
        /** Loudness APRÈS gain (la métrique de [EnvelopeBuilder.gatedLoudnessDb]). */
        val loudnessDb: Double,
        val rawLoudnessDb: Double,
        val appliedGainDb: Double,
        val envelope: TrackEnvelope,
        val decodeMs: Long,
        val gainPassMs: Long,
        val srcRate: Int,
        val srcChannels: Int,
        val srcMime: String,
        val encoderDelay: Int?,
        val encoderPadding: Int?,
        /** Secondes d'audio décodées par seconde réelle. */
        val realtimeFactor: Double,
        val resampled: Boolean,
    )

    class Outcome(val result: Result?, val cancelled: Boolean, val failure: String?, val tooSlowRt: Double? = null)

    fun decode(context: Context, filePath: String, outFile: File, cancel: () -> Boolean): Outcome {
        val t0 = System.currentTimeMillis()
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var writer: WavStreamWriter? = null
        val targetRate = DjModelConstants.MIX_PCM_RATE
        try {
            if (filePath.startsWith("content://")) extractor.setDataSource(context, Uri.parse(filePath), null)
            else extractor.setDataSource(filePath)

            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { trackIndex = i; format = f; break }
            }
            if (trackIndex < 0 || format == null) return Outcome(null, false, "aucune piste audio")
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val encDelay = if (format.containsKey("encoder-delay")) format.getInteger("encoder-delay") else null
            val encPad = if (format.containsKey("encoder-padding")) format.getInteger("encoder-padding") else null

            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val srcRate0 = rate
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var srcChannelsSeen = channels
            var pcmFloat = false
            var resampler: TransitionDsp.StreamResampler? = if (rate != targetRate) TransitionDsp.StreamResampler(rate, targetRate) else null
            var everResampled = resampler != null

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            writer = WavStreamWriter(outFile, targetRate)
            val env = EnvelopeBuilder(targetRate)

            // Tampons réutilisés (aucune allocation par buffer de sortie).
            var cl = FloatArray(8192); var cr = FloatArray(8192)
            var rl = FloatArray(8192); var rr = FloatArray(8192)

            val info = MediaCodec.BufferInfo()
            var sawInEos = false
            var sawOutEos = false
            var idle = 0
            var srcFrames = 0L
            var outFrames = 0L

            fun emit(l: FloatArray, r: FloatArray, n: Int) {
                if (n <= 0) return
                env.push(l, r, n)
                writer!!.writeFloat(l, r, 0, n)
                outFrames += n
            }

            while (!sawOutEos) {
                if (cancel()) return Outcome(null, true, null)
                if (!sawInEos) {
                    val ii = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (ii >= 0) {
                        val ib = codec.getInputBuffer(ii)
                        val size = if (ib != null) extractor.readSampleData(ib, 0) else -1
                        if (size < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInEos = true
                        } else {
                            codec.queueInputBuffer(ii, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        val newRate = if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) of.getInteger(MediaFormat.KEY_SAMPLE_RATE) else rate
                        if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        srcChannelsSeen = max(srcChannelsSeen, channels)
                        pcmFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) && of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        if (newRate != rate) {
                            // Cas rare (SBR implicite…) : on vide l'ancien ré-échantillonneur puis on repart sur la nouvelle fréquence.
                            resampler?.let { rs ->
                                val cap = rs.maxOutput(0) + 64
                                if (rl.size < cap) { rl = FloatArray(cap); rr = FloatArray(cap) }
                                emit(rl, rr, rs.flush(rl, rr))
                            }
                            rate = newRate
                            resampler = if (rate != targetRate) TransitionDsp.StreamResampler(rate, targetRate) else null
                            everResampled = everResampled || resampler != null
                            Timber.w("MixPcmDecoder : fréquence de sortie changée en cours de flux → $rate Hz ($filePath)")
                        }
                    }
                    oi >= 0 -> {
                        idle = 0
                        val ob = codec.getOutputBuffer(oi)
                        if (ob != null && info.size > 0) {
                            ob.order(ByteOrder.LITTLE_ENDIAN)
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            val sb = if (pcmFloat) null else ob.asShortBuffer()
                            val fb = if (pcmFloat) ob.asFloatBuffer() else null
                            val n = (if (pcmFloat) fb!!.remaining() else sb!!.remaining()) / channels
                            if (n > cl.size) { cl = FloatArray(n); cr = FloatArray(n) }
                            for (i in 0 until n) {
                                val base = i * channels
                                val l = if (pcmFloat) fb!!.get(base) else sb!!.get(base) / 32768f
                                val r = if (channels > 1) (if (pcmFloat) fb!!.get(base + 1) else sb!!.get(base + 1) / 32768f) else l
                                cl[i] = l; cr[i] = r
                            }
                            srcFrames += n
                            val rs = resampler
                            if (rs == null) {
                                emit(cl, cr, n)
                            } else {
                                val cap = rs.maxOutput(n) + 64
                                if (rl.size < cap) { rl = FloatArray(cap); rr = FloatArray(cap) }
                                emit(rl, rr, rs.process(cl, cr, n, rl, rr))
                            }
                        }
                        codec.releaseOutputBuffer(oi, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) sawOutEos = true

                        // Garde de vitesse : après 20 s de travail, un décodage plus lent que MIX_GUARD_ABORT_DECODE_RT est abandonné.
                        val elapsed = System.currentTimeMillis() - t0
                        if (elapsed > 20_000L) {
                            val rt = (outFrames.toDouble() / targetRate) / (elapsed / 1000.0)
                            if (rt < DjModelConstants.MIX_GUARD_ABORT_DECODE_RT) {
                                return Outcome(null, false, "décodage trop lent (${"%.1f".format(rt)}× le temps réel)", tooSlowRt = rt)
                            }
                        }
                    }
                    else -> if (++idle > MAX_IDLE_LOOPS) return Outcome(null, false, "décodeur bloqué")
                }
            }
            resampler?.let { rs ->
                val cap = rs.maxOutput(0) + 64
                if (rl.size < cap) { rl = FloatArray(cap); rr = FloatArray(cap) }
                emit(rl, rr, rs.flush(rl, rr))
            }
            writer.close()
            writer = null
            if (outFrames < targetRate) return Outcome(null, false, "morceau vide ou illisible ($outFrames frames)")

            val decodeMs = System.currentTimeMillis() - t0
            val fin = env.finish()
            val gain = chooseGain(fin.loudnessDb, fin.peak)
            var gainMs = 0L
            if (abs(gain) >= DjModelConstants.MIX_GAIN_APPLY_THRESHOLD_DB) {
                val g0 = System.currentTimeMillis()
                applyGainInPlace(outFile, 10.0.pow(gain / 20.0).toFloat())
                gainMs = System.currentTimeMillis() - g0
            }
            val appliedDb = if (abs(gain) >= DjModelConstants.MIX_GAIN_APPLY_THRESHOLD_DB) gain else 0.0
            val factor = 10.0.pow(appliedDb / 20.0)
            return Outcome(
                Result(
                    frames = outFrames, sampleRate = targetRate, durationMs = Math.round(outFrames * 1000.0 / targetRate),
                    peak = (fin.peak * factor).toFloat(), loudnessDb = fin.loudnessDb + appliedDb, rawLoudnessDb = fin.loudnessDb,
                    appliedGainDb = appliedDb, envelope = fin.envelope, decodeMs = decodeMs, gainPassMs = gainMs,
                    srcRate = srcRate0, srcChannels = srcChannelsSeen, srcMime = mime, encoderDelay = encDelay, encoderPadding = encPad,
                    realtimeFactor = (outFrames.toDouble() / targetRate) / max(0.001, decodeMs / 1000.0), resampled = everResampled,
                ),
                cancelled = false, failure = null,
            )
        } catch (e: Exception) {
            Timber.w(e, "MixPcmDecoder : échec décodage $filePath")
            return Outcome(null, false, "exception ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            try { writer?.close() } catch (_: Exception) {}
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }

    /** Gain de normalisation en dB : vers la cible, borné, et jamais au-delà de ce que la crête permet (aucun écrêtage). */
    fun chooseGain(loudnessDb: Double, peak: Float): Double {
        if (loudnessDb < -90.0 || peak <= 1e-6f) return 0.0
        var g = (DjModelConstants.MIX_TARGET_LOUDNESS_DB - loudnessDb).coerceIn(DjModelConstants.MIX_GAIN_MIN_DB, DjModelConstants.MIX_GAIN_MAX_DB)
        val cap = 20.0 * log10(DjModelConstants.MIX_GAIN_PEAK_CEILING.toDouble() / peak)
        if (g > cap) g = cap
        return g
    }

    /** Réécrit les échantillons du WAV (en place, par blocs) multipliés par [factor]. */
    private fun applyGainInPlace(file: File, factor: Float) {
        RandomAccessFile(file, "rw").use { raf ->
            val total = raf.length() - WAV_HEADER_BYTES
            val chunk = 1 shl 16
            val buf = ByteArray(chunk)
            var pos = 0L
            while (pos < total) {
                val n = min(chunk.toLong(), total - pos).toInt() and 3.inv()
                if (n <= 0) break
                raf.seek(WAV_HEADER_BYTES + pos)
                raf.readFully(buf, 0, n)
                val bb = ByteBuffer.wrap(buf, 0, n).order(ByteOrder.LITTLE_ENDIAN)
                val sh = bb.asShortBuffer()
                for (i in 0 until n / 2) sh.put(i, toPcm16(sh.get(i) / 32768f * factor))
                raf.seek(WAV_HEADER_BYTES + pos)
                raf.write(buf, 0, n)
                pos += n
            }
        }
    }
}