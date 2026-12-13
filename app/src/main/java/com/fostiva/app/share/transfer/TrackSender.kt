package com.fostiva.app.share.transfer

import com.fostiva.app.data.entity.SongEntity
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.data.FeaturesExporter
import com.fostiva.app.share.data.SongFileAccess
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.protocol.FrameType
import com.fostiva.app.share.protocol.SecureChannel
import com.fostiva.app.share.protocol.TrackCodec
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject

/** Envoie UN titre : en-tête (avec analyses IA), données par blocs de 64 Ko, fin avec SHA-256, puis attend l'accusé. */
class TrackSender @Inject constructor(
    private val access: SongFileAccess,
    private val exporter: FeaturesExporter,
    private val log: ShareLog,
) {
    class Outcome(val ok: Boolean, val bytes: Long, val reason: String)

    /** Bloquant (Dispatchers.IO). [check] lève si la session est annulée. */
    fun send(channel: SecureChannel, index: Int, song: SongEntity, ticker: ProgressTicker, check: () -> Unit): Outcome {
        val started = System.currentTimeMillis()
        val input = try {
            access.open(song)
        } catch (e: Exception) {
            log.e("SEND", "idx=$index '${song.title}' illisible (fichier supprimé ?), titre ignoré", e)
            return Outcome(false, 0, "fichier illisible")
        }
        val exported = exporter.export(song.id)
        channel.sendText(FrameType.TRACK_HEADER, TrackCodec.header(index, song.fileSizeBytes, exported.featuresJson, exported.djJson))
        log.i("SEND", "idx=$index '${song.title}' début (${song.fileSizeBytes}o)")

        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(ShareConfig.CHUNK_SIZE)
        var total = 0L
        try {
            input.use { stream ->
                while (true) {
                    check()
                    val n = stream.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    channel.send(FrameType.DATA, if (n == buffer.size) buffer else buffer.copyOf(n))
                    total += n
                    ticker.advance(n.toLong())
                }
            }
        } catch (e: IOException) {
            if (e is java.net.SocketException || e is java.io.EOFException) throw e
            log.e("SEND", "idx=$index erreur de lecture après ${total}o", e)
            channel.sendText(FrameType.TRACK_END, TrackCodec.end(index, -1, ""))
            channel.expect(FrameType.TRACK_ACK)
            return Outcome(false, total, "erreur de lecture")
        }
        val hash = SongFileAccess.toHex(digest.digest())
        channel.sendText(FrameType.TRACK_END, TrackCodec.end(index, total, hash))
        val ack = TrackCodec.parseAck(channel.expect(FrameType.TRACK_ACK).text())
        val ms = System.currentTimeMillis() - started
        log.i("SEND", "idx=$index '${song.title}' ${if (ack.ok) "OK" else "REFUSÉ (${ack.reason})"} ${total}o en ${ms}ms (${if (ms > 0) total * 1000 / ms / 1024 else 0} Ko/s)")
        return Outcome(ack.ok, total, ack.reason)
    }
}