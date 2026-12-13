package com.fostiva.app.dj.transition

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Fostiva — F-Mix : lecture/écriture des WAV PCM 16 bits STÉRÉO du cache (en-tête canonique de 44 octets, écrit par
 * [WavStreamWriter] — jamais de WAV externe). Aucune dépendance Android : testable en JVM.
 */
internal const val WAV_HEADER_BYTES = 44
internal const val WAV_BYTES_PER_FRAME = 4

/** Écriture en flux (le morceau entier n'est jamais gardé en RAM) ; les tailles d'en-tête sont corrigées par [close]. */
internal class WavStreamWriter(private val file: File, private val sampleRate: Int) : Closeable {
    private val out = BufferedOutputStream(FileOutputStream(file), 1 shl 16)
    private var buf = ByteBuffer.allocate(8192 * WAV_BYTES_PER_FRAME).order(ByteOrder.LITTLE_ENDIAN)
    var framesWritten: Long = 0L
        private set
    private var closed = false

    init {
        val h = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(0); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(2)
        h.putInt(sampleRate); h.putInt(sampleRate * WAV_BYTES_PER_FRAME); h.putShort(WAV_BYTES_PER_FRAME.toShort()); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(0)
        out.write(h.array())
    }

    /** [count] frames à partir de [from] (flottants [-1, 1], arrondis et bornés en 16 bits). */
    fun writeFloat(left: FloatArray, right: FloatArray, from: Int = 0, count: Int = left.size - from) {
        var i = from
        val end = from + count
        while (i < end) {
            buf.clear()
            val stop = minOf(end, i + 8192)
            while (i < stop) {
                buf.putShort(toPcm16(left[i])); buf.putShort(toPcm16(right[i])); i++
            }
            out.write(buf.array(), 0, buf.position())
        }
        framesWritten += count
    }

    /** Écrit des échantillons déjà entrelacés (L,R,L,R…) en 16 bits. */
    fun writeInterleaved(samples: ShortArray, frames: Int) {
        var i = 0
        while (i < frames) {
            buf.clear()
            val stop = minOf(frames, i + 8192)
            while (i < stop) { buf.putShort(samples[2 * i]); buf.putShort(samples[2 * i + 1]); i++ }
            out.write(buf.array(), 0, buf.position())
        }
        framesWritten += frames
    }

    override fun close() {
        if (closed) return
        closed = true
        out.flush(); out.close()
        RandomAccessFile(file, "rw").use { raf ->
            val dataBytes = framesWritten * WAV_BYTES_PER_FRAME
            raf.seek(4); raf.write(le32(36 + dataBytes))
            raf.seek(40); raf.write(le32(dataBytes))
        }
    }

    private fun le32(v: Long): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v.toInt()).array()
}

internal fun toPcm16(v: Float): Short = (v.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()

/** Lecture à accès direct d'un WAV du cache (tous les temps sont des numéros d'échantillons : AUCUNE estimation). */
internal class WavFile(val file: File) : Closeable {
    val sampleRate: Int
    val frames: Long
    private val raf = RandomAccessFile(file, "r")

    init {
        val h = ByteArray(WAV_HEADER_BYTES)
        raf.readFully(h)
        val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        require(String(h, 0, 4) == "RIFF" && String(h, 8, 4) == "WAVE" && String(h, 12, 4) == "fmt ") { "WAV invalide : ${file.name}" }
        require(bb.getShort(20).toInt() == 1 && bb.getShort(22).toInt() == 2 && bb.getShort(34).toInt() == 16) { "WAV non PCM16 stéréo : ${file.name}" }
        sampleRate = bb.getInt(24)
        val declared = bb.getInt(40).toLong() and 0xFFFFFFFFL
        val actual = (file.length() - WAV_HEADER_BYTES).coerceAtLeast(0L)
        frames = (if (declared in 1..actual) declared else actual) / WAV_BYTES_PER_FRAME
    }

    val durationMs: Long get() = Math.round(frames * 1000.0 / sampleRate)

    /** Lit jusqu'à [count] frames depuis [startFrame] ; renvoie le nombre réellement lu. */
    fun read(startFrame: Long, count: Int, outL: FloatArray, outR: FloatArray, outOffset: Int = 0): Int {
        if (startFrame < 0 || startFrame >= frames || count <= 0) return 0
        val n = minOf(count.toLong(), frames - startFrame).toInt()
        val chunkFrames = 16384
        val bytes = ByteArray(chunkFrames * WAV_BYTES_PER_FRAME)
        var done = 0
        raf.seek(WAV_HEADER_BYTES + startFrame * WAV_BYTES_PER_FRAME)
        while (done < n) {
            val m = minOf(chunkFrames, n - done)
            raf.readFully(bytes, 0, m * WAV_BYTES_PER_FRAME)
            val bb = ByteBuffer.wrap(bytes, 0, m * WAV_BYTES_PER_FRAME).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            for (i in 0 until m) {
                outL[outOffset + done + i] = bb.get(2 * i) / 32768f
                outR[outOffset + done + i] = bb.get(2 * i + 1) / 32768f
            }
            done += m
        }
        return n
    }

    fun readWindow(startFrame: Long, count: Int): StereoAudioWindow? {
        val s = startFrame.coerceAtLeast(0L)
        val n = minOf(count.toLong(), frames - s).toInt()
        if (n <= 0) return null
        val l = FloatArray(n); val r = FloatArray(n)
        val got = read(s, n, l, r)
        return StereoAudioWindow(if (got == n) l else l.copyOf(got), if (got == n) r else r.copyOf(got), sampleRate, s * 1000.0 / sampleRate)
    }

    /** Mono 16 bits little-endian (moyenne L/R) : format attendu par KeyDetector. */
    fun readMonoPcm16(startFrame: Long, count: Int): ByteArray {
        val w = readWindow(startFrame, count) ?: return ByteArray(0)
        val bb = ByteBuffer.allocate(w.frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until w.frames) bb.putShort(toPcm16((w.left[i] + w.right[i]) * 0.5f))
        return bb.array()
    }

    override fun close() { try { raf.close() } catch (_: Exception) {} }
}