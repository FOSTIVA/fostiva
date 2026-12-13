package com.fostiva.app.share.transfer

import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.data.ReceivedFileWriter
import com.fostiva.app.share.data.SongFileAccess
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareCancelledException
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.protocol.FrameType
import com.fostiva.app.share.protocol.ManifestEntry
import com.fostiva.app.share.protocol.SecureChannel
import com.fostiva.app.share.protocol.TrackCodec
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject

/**
 * Reçoit UN titre (l'en-tête a déjà été lu) : écrit dans un fichier MediaStore « en attente », vérifie taille
 * et SHA-256, finalise ou supprime, puis envoie l'accusé. Une erreur d'écriture locale (disque plein) ne
 * désynchronise pas le flux : on continue à lire les trames jusqu'à la fin du titre avant de répondre « échec ».
 */
class TrackReceiver @Inject constructor(
    private val writer: ReceivedFileWriter,
    private val log: ShareLog,
) {
    class Received(val path: String, val sha256: String)

    /** Renvoie null si ce titre est en échec (déjà notifié à l'émetteur). Bloquant (Dispatchers.IO). */
    fun receive(channel: SecureChannel, header: TrackCodec.Header, entry: ManifestEntry, ticker: ProgressTicker, check: () -> Unit): Received? {
        val started = System.currentTimeMillis()
        val pending = try {
            writer.open("${entry.artist.ifBlank { "Inconnu" }} - ${entry.title}", entry.ext)
        } catch (e: ShareException) {
            log.e("RECV", "idx=${entry.index} création du fichier impossible", e)
            null
        }
        var writeError: String? = if (pending == null) "création du fichier impossible" else null
        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L
        var end: TrackCodec.End? = null
        try {
            while (end == null) {
                check()
                val frame = channel.receive()
                when (frame.type) {
                    FrameType.DATA -> {
                        digest.update(frame.payload)
                        written += frame.payload.size
                        ticker.advance(frame.payload.size.toLong())
                        if (writeError == null && pending != null) {
                            try { pending.out.write(frame.payload) } catch (e: IOException) {
                                writeError = "écriture impossible (${e.message})"
                                log.e("RECV", "idx=${entry.index} erreur d'écriture après ${written}o", e)
                            }
                        }
                    }
                    FrameType.TRACK_END -> end = TrackCodec.parseEnd(frame.text())
                    FrameType.CANCEL -> throw ShareCancelledException(UiText.res(R.string.share_error_peer_cancelled))
                    else -> throw ShareException(UiText.res(R.string.share_error_unexpected_exchange), "trame ${FrameType.name(frame.type)} pendant un titre")
                }
            }
        } catch (e: Exception) {
            pending?.let { writer.abort(it) }
            throw e
        }

        val endFrame = end ?: throw ShareException(UiText.res(R.string.share_error_exchange_interrupted), "fin de titre absente")
        val hash = SongFileAccess.toHex(digest.digest())
        val failure = when {
            writeError != null -> writeError
            endFrame.bytes < 0 -> "l'émetteur n'a pas pu lire le fichier"
            endFrame.bytes != written -> "taille reçue $written ≠ annoncée ${endFrame.bytes}"
            hash != endFrame.sha256 -> "SHA-256 différent (reçu $hash, annoncé ${endFrame.sha256})"
            else -> null
        }
        if (failure != null || pending == null) {
            pending?.let { writer.abort(it) }
            log.w("RECV", "idx=${entry.index} '${entry.title}' ÉCHEC: $failure")
            channel.sendText(FrameType.TRACK_ACK, TrackCodec.ack(entry.index, false, failure ?: "inconnu"))
            return null
        }
        if (entry.sha256 != endFrame.sha256) log.w("RECV", "idx=${entry.index} le manifeste annonçait un autre hash (fichier modifié pendant l'envoi ?) — intégrité vérifiée sur le hash final")
        val path = writer.commit(pending)
        if (path == null) {
            channel.sendText(FrameType.TRACK_ACK, TrackCodec.ack(entry.index, false, "chemin introuvable"))
            return null
        }
        channel.sendText(FrameType.TRACK_ACK, TrackCodec.ack(entry.index, true))
        val ms = System.currentTimeMillis() - started
        log.i("RECV", "idx=${entry.index} '${entry.title}' OK ${written}o en ${ms}ms → $path")
        return Received(path, hash)
    }
}