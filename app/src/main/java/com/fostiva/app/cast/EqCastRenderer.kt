package com.fostiva.app.cast

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.fostiva.app.audio.BiquadEqDsp
import com.fostiva.app.audio.EqSettings
import com.fostiva.app.audio.PcmFormat
import com.fostiva.app.dj.util.DjLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * Fostiva — Cast : rendu EQ pour Sonos / UPnP (NOUVEAU FICHIER)
 *
 * POURQUOI : Sonos reçoit le fichier BRUT via [LocalHttpServer] ; le son local d'ExoPlayer
 * est coupé pendant la diffusion, donc l'EQ logiciel du téléphone ([com.fostiva.app.audio.EqAudioProcessor])
 * n'a aucun effet sur ce que joue l'enceinte. Solution : quand l'EQ est actif et non
 * neutre, le morceau est DÉCODÉ (MediaExtractor + MediaCodec), passé dans LE MÊME DSP
 * ([BiquadEqDsp]) puis écrit en WAV PCM 16 bits stéréo/mono dans le cache, et c'est ce
 * WAV (Content-Length exact + Range, donc compatible avec tout le code de LocalHttpServer)
 * qui est servi à l'enceinte.
 *
 * - Cache par (morceau, taille du fichier, signature EQ) → rejouer ou revenir sur un
 *   morceau ne re-décode pas. Les [KEEP_FILES] fichiers les plus récents sont gardés.
 * - Rendus sérialisés (Mutex) : CPU/disque jamais saturés par un pré-rendu + un rendu courant.
 * - Annulable : si l'appelant est annulé (changement de morceau), le décodage s'arrête et
 *   le fichier partiel est supprimé.
 * - Toute défaillance (codec absent, >2 canaux, disque plein…) retourne null et est
 *   LOGGUÉE en détail : l'appelant diffuse alors le fichier d'origine SANS EQ (jamais de
 *   silence). Le log CAST/EQUALIZER l'indique explicitement.
 * - Coût typique : plusieurs dizaines de fois le temps réel (le log donne le facteur réel).
 */
@Singleton
class EqCastRenderer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val djLogger: DjLogger,
) {
    private val TAG = "EqCastRenderer"
    private fun log(msg: String) = djLogger.log(DjLogger.Category.EQUALIZER, "[$TAG] $msg")
    private fun logCast(msg: String) = djLogger.log(DjLogger.Category.CAST, "[$TAG] $msg")

    private val dir: File by lazy { File(context.cacheDir, "eq_cast").apply { mkdirs() } }
    private val mutex = Mutex()
    private val recent = ArrayDeque<File>()

    companion object {
        private const val KEEP_FILES = 4
        private const val WAV_HEADER = 44
        private const val DEQUEUE_TIMEOUT_US = 10_000L
        private const val STALL_LIMIT_ITERATIONS = 3_000 // ~30 s sans aucune progression → abandon
    }

    /**
     * Retourne le WAV égalisé de [source], ou null si l'EQ est neutre (→ servir [source]) ou
     * si le rendu a échoué (→ servir [source], l'échec est loggué).
     */
    suspend fun getOrRender(songId: Long, title: String, source: File, settings: EqSettings): File? {
        if (settings.isNeutral) {
            log("rendu inutile pour '$title' : EQ neutre (${settings.describe()}) → fichier original servi")
            return null
        }
        val key = "eq_${songId}_${source.length()}_${settings.signature.hashCode().toUInt().toString(16)}"
        val target = File(dir, "$key.wav")
        return mutex.withLock {
            if (target.exists() && target.length() > WAV_HEADER) {
                log("CACHE HIT '$title' → ${target.name} (${target.length()} octets), signature=${settings.signature}")
                touch(target)
                return@withLock target
            }
            val t0 = System.currentTimeMillis()
            log("RENDU DÉBUT '$title' (songId=$songId) source=${source.name} (${source.length()} octets) | ${settings.describe()}")
            val result = withContext(Dispatchers.Default) { renderBlocking(source, target, settings, title) }
            val elapsed = System.currentTimeMillis() - t0
            if (result == null) {
                logCast("⚠ rendu EQ ÉCHOUÉ pour '$title' après ${elapsed}ms → le fichier ORIGINAL (sans EQ) sera diffusé")
                null
            } else {
                touch(result)
                result
            }
        }
    }

    private fun touch(f: File) {
        recent.remove(f)
        recent.addLast(f)
        while (recent.size > KEEP_FILES) {
            val old = recent.removeFirst()
            if (old.delete()) log("cache : ancien rendu supprimé ${old.name}")
        }
        // Nettoyage des orphelins (processus tué en plein rendu, anciens fichiers d'une session précédente)
        dir.listFiles()?.forEach { f2 ->
            if (f2 !in recent && (f2.name.endsWith(".tmp") || System.currentTimeMillis() - f2.lastModified() > 3600_000L)) {
                f2.delete()
            }
        }
    }

    /** Supprime tous les rendus (ex. : fin de diffusion) — libère le cache disque. */
    fun clearCache() {
        val n = dir.listFiles()?.count { it.delete() } ?: 0
        recent.clear()
        log("cache EQ vidé ($n fichier(s))")
    }

    // ═════════════════════════════════════════════════════════════════
    // Rendu bloquant
    // ═════════════════════════════════════════════════════════════════

    private suspend fun renderBlocking(source: File, target: File, settings: EqSettings, title: String): File? {
        val tmp = File(dir, target.name + ".tmp")
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        var out: BufferedOutputStream? = null
        try {
            extractor = MediaExtractor().apply { setDataSource(source.absolutePath) }
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: run { log("✗ '$title' : aucune piste audio dans ${source.name}"); return null }
            extractor.selectTrack(trackIndex)
            val inFormat = extractor.getTrackFormat(trackIndex)
            val mime = inFormat.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (inFormat.containsKey(MediaFormat.KEY_DURATION)) inFormat.getLong(MediaFormat.KEY_DURATION) else 0L

            // Espace disque : estimation prudente 44.1k/16 bits/stéréo
            val estimatedBytes = (durationUs / 1_000_000.0 * 44_100 * 2 * 2).toLong()
            if (dir.usableSpace < estimatedBytes * 3 / 2) {
                log("✗ '$title' : espace disque insuffisant (libre=${dir.usableSpace}, estimé=$estimatedBytes)")
                return null
            }

            codec = MediaCodec.createDecoderByType(mime)
            // Demande du PCM 16 bits (le décodeur peut l'ignorer : géré via le format de sortie)
            inFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            codec.configure(inFormat, null, null, 0)
            codec.start()
            log("décodeur '$mime' démarré pour '$title' (durée≈${durationUs / 1000}ms, format entrée=$inFormat)")

            out = BufferedOutputStream(FileOutputStream(tmp), 256 * 1024)
            val dsp = BiquadEqDsp()
            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var sampleRate = 0
            var channels = 0
            var inPcm = PcmFormat.INT16
            var headerWritten = false
            var dataBytes = 0L
            var outBuf = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
            var idleIterations = 0

            fun applyOutputFormat(fmt: MediaFormat) {
                sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val enc = if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                inPcm = when (enc) {
                    AudioFormat.ENCODING_PCM_FLOAT -> PcmFormat.FLOAT32
                    AudioFormat.ENCODING_PCM_16BIT -> PcmFormat.INT16
                    else -> PcmFormat.INT16
                }
                log("format de sortie du décodeur : sr=$sampleRate ch=$channels encodage=$enc → $inPcm")
            }

            while (!sawOutputEos) {
                coroutineContext.ensureActive() // annulation → finally nettoie le fichier partiel
                var progressed = false

                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                        progressed = true
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { applyOutputFormat(codec.outputFormat); progressed = true }
                    outIdx >= 0 -> {
                        progressed = true
                        if (info.size > 0) {
                            if (sampleRate == 0) applyOutputFormat(codec.outputFormat) // décodeur sans INFO_OUTPUT_FORMAT_CHANGED
                            if (!headerWritten) {
                                if (channels !in 1..2) {
                                    log("✗ '$title' : $channels canaux non gérés (WAV mono/stéréo uniquement) → pas d'EQ en diffusion")
                                    codec.releaseOutputBuffer(outIdx, false)
                                    return null
                                }
                                dsp.configure(sampleRate, channels)
                                dsp.updateSettings(settings)
                                out.write(ByteArray(WAV_HEADER)) // en-tête provisoire, corrigé à la fin
                                headerWritten = true
                                log("DSP configuré pour le rendu : ${dsp.describe()}")
                            }
                            val ob = codec.getOutputBuffer(outIdx)!!
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            ob.order(ByteOrder.LITTLE_ENDIAN)
                            val needed = (info.size / inPcm.bytesPerSample) * 2 + 16
                            if (outBuf.capacity() < needed) outBuf = ByteBuffer.allocate(needed).order(ByteOrder.LITTLE_ENDIAN)
                            outBuf.clear()
                            dsp.process(ob, inPcm, outBuf, PcmFormat.INT16)
                            out.write(outBuf.array(), 0, outBuf.position())
                            dataBytes += outBuf.position()
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) sawOutputEos = true
                    }
                    else -> { /* INFO_TRY_AGAIN_LATER */ }
                }

                if (progressed) idleIterations = 0 else if (++idleIterations > STALL_LIMIT_ITERATIONS) {
                    log("✗ '$title' : décodeur bloqué (aucune progression) → abandon")
                    return null
                }
            }

            out.flush(); out.close(); out = null
            if (!headerWritten || dataBytes <= 0) {
                log("✗ '$title' : aucun échantillon décodé")
                return null
            }
            writeWavHeader(tmp, sampleRate, channels, dataBytes)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                log("✗ '$title' : impossible de renommer ${tmp.name} → ${target.name}")
                return null
            }
            val st = dsp.drainStats()
            val audioSec = dataBytes / (sampleRate * channels * 2.0)
            log(
                "RENDU OK '$title' → ${target.name} : ${target.length()} octets, ${"%.1f".format(audioSec)}s d'audio, " +
                        "sr=$sampleRate ch=$channels" +
                        (st?.let { " | crête entrée=${"%.3f".format(it.inPeak)} sortie=${"%.3f".format(it.outPeak)} Δ RMS=${"%+.2f".format(it.gainDb)}dB écrêtages=${it.clippedSamples}" } ?: ""),
            )
            return target
        } catch (e: kotlinx.coroutines.CancellationException) {
            log("rendu ANNULÉ pour '$title' (changement de morceau / d'EQ) — fichier partiel supprimé")
            throw e
        } catch (e: Throwable) {
            djLogger.logError(DjLogger.Category.EQUALIZER, "[$TAG] exception pendant le rendu EQ de '$title'", e)
            return null
        } finally {
            runCatching { out?.close() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun writeWavHeader(file: File, sampleRate: Int, channels: Int, dataBytes: Long) {
        val byteRate = sampleRate * channels * 2
        val h = ByteBuffer.allocate(WAV_HEADER).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt((36 + dataBytes).toInt())
        h.put("WAVE".toByteArray()); h.put("fmt ".toByteArray()); h.putInt(16)
        h.putShort(1); h.putShort(channels.toShort()); h.putInt(sampleRate); h.putInt(byteRate)
        h.putShort((channels * 2).toShort()); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(dataBytes.toInt())
        RandomAccessFile(file, "rw").use { it.seek(0); it.write(h.array()) }
    }
}