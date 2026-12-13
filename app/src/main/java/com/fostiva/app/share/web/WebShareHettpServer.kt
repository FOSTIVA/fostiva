package com.fostiva.app.share.web

import com.fostiva.app.share.apk.ApkSource
import com.fostiva.app.share.data.SongFileAccess
import com.fostiva.app.share.log.ShareLog
import fi.iki.elonen.NanoHTTPD
import java.io.BufferedOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * Fostiva — Mini serveur HTTP du hotspot local : sert l'APK, ou des titres, au navigateur de l'autre téléphone.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — remplace ApkHttpServer (supprimé) : même principe, deux contenus ([WebShareSource])
 * ════════════════════════════════════════════════════════════════════
 * Adresses servies — toute autre adresse répond 404, aucun chemin de fichier n'est jamais construit à partir de la requête :
 *  - APK     : `/` et `/Fostiva.apk` ;
 *  - titres  : `/` (page de la liste), `/t/<numéro>` (un titre), `/all.zip` (tous les titres, ZIP sans compression
 *              généré à la volée : rien n'est copié sur le téléphone, la taille totale n'est pas annoncée).
 * Le port est choisi par le système (port 0). Pas de HTTPS : le réseau est le hotspot local protégé par son mot
 * de passe WPA (celui du QR code) ; c'est dit à l'utilisateur dans l'écran de choix du mode.
 *
 * Les rappels [onDownloadStarted] / [onDownloadFinished] (appelés depuis les threads du serveur) alimentent l'écran
 * de partage ; tout est aussi écrit dans les logs.
 */
class WebShareHttpServer(
    private val source: WebShareSource,
    private val fileAccess: SongFileAccess,
    private val log: ShareLog,
    private val onDownloadStarted: (clientIp: String) -> Unit,
    private val onDownloadFinished: (clientIp: String, bytes: Long, items: Int) -> Unit,
) : NanoHTTPD(0) {

    val port: Int get() = listeningPort

    override fun serve(session: IHTTPSession): Response {
        val path = session.uri.orEmpty()
        val ip = session.remoteIpAddress.orEmpty()
        val readOnly = session.method == Method.GET || session.method == Method.HEAD
        log.i("WEB-HTTP", "requête ${session.method} $path depuis $ip")
        if (!readOnly) return notFound()
        return when (val s = source) {
            is WebShareSource.Apk ->
                // La racine sert directement l'APK (utile si l'adresse est saisie à la main sans le nom du fichier).
                if (path == "/" || path == "/${ApkSource.APK_FILE_NAME}") serveApk(s.file, session, ip) else notFound()
            is WebShareSource.Songs -> when {
                path == "/" -> html(s.pageHtml)
                path == "/all.zip" -> serveZip(s, session, ip)
                path.startsWith("/t/") -> serveSong(s, path.removePrefix("/t/"), session, ip)
                else -> notFound()
            }
        }
    }

    // ── APK ─────────────────────────────────────────────────────────────────────────────────────

    private fun serveApk(apk: File, session: IHTTPSession, ip: String): Response {
        val length = apk.length()
        if (session.method == Method.HEAD) {
            return newFixedLengthResponse(Response.Status.OK, ApkSource.APK_MIME, ByteArray(0).inputStream(), 0L)
                .attachment(ApkSource.APK_FILE_NAME)
        }
        return try {
            onDownloadStarted(ip)
            val stream = CountingStream(apk.inputStream(), length) { bytes, complete ->
                if (complete) onDownloadFinished(ip, bytes, 1)
                else log.w("WEB-HTTP", "téléchargement de l'APK interrompu par $ip après $bytes/$length octets")
            }
            newFixedLengthResponse(Response.Status.OK, ApkSource.APK_MIME, stream, length).attachment(ApkSource.APK_FILE_NAME)
        } catch (e: Exception) {
            log.e("WEB-HTTP", "lecture de l'APK impossible : ${e.javaClass.simpleName} ${e.message}", e)
            serverError()
        }
    }

    // ── Un titre ────────────────────────────────────────────────────────────────────────────────

    private fun serveSong(s: WebShareSource.Songs, indexText: String, session: IHTTPSession, ip: String): Response {
        val index = indexText.toIntOrNull()?.takeIf { it in s.songs.indices && indexText.all(Char::isDigit) } ?: return notFound()
        val song = s.songs[index]
        val name = s.names[index]
        val mime = WebShareNames.mimeOf(WebShareNames.extensionOf(song))
        // Taille exacte du fichier d'origine quand on peut la lire (le navigateur affiche alors une progression) ; sinon flux sans taille.
        val length = File(song.filePath).takeIf { it.isFile }?.length()?.takeIf { it > 0 } ?: -1L
        if (session.method == Method.HEAD) {
            return newFixedLengthResponse(Response.Status.OK, mime, ByteArray(0).inputStream(), 0L).attachment(name)
        }
        return try {
            val input = fileAccess.open(song)
            onDownloadStarted(ip)
            log.i("WEB-HTTP", "titre #$index envoyé à $ip : « $name » (${if (length >= 0) "$length octets" else "taille inconnue"})")
            val stream = CountingStream(input, length) { bytes, complete ->
                if (complete) onDownloadFinished(ip, bytes, 1)
                else log.w("WEB-HTTP", "titre « $name » interrompu par $ip après $bytes octets")
            }
            val response = if (length >= 0) newFixedLengthResponse(Response.Status.OK, mime, stream, length)
            else newChunkedResponse(Response.Status.OK, mime, stream)
            response.attachment(name)
        } catch (e: Exception) {
            log.e("WEB-HTTP", "lecture du titre #$index impossible (« $name ») : ${e.javaClass.simpleName} ${e.message}", e)
            serverError()
        }
    }

    // ── Tous les titres en ZIP (généré à la volée) ──────────────────────────────────────────────

    private fun serveZip(s: WebShareSource.Songs, session: IHTTPSession, ip: String): Response {
        if (session.method == Method.HEAD) {
            return newFixedLengthResponse(Response.Status.OK, "application/zip", ByteArray(0).inputStream(), 0L).attachment(ZIP_NAME)
        }
        val pipeIn = PipedInputStream(PIPE_BUFFER_BYTES)
        val pipeOut = PipedOutputStream(pipeIn)
        onDownloadStarted(ip)
        log.i("WEB-HTTP", "ZIP de ${s.songs.size} titre(s) demandé par $ip")
        // Le ZIP est écrit par un thread à part, lu par le serveur au rythme du navigateur : si le navigateur ferme la
        // connexion, l'écriture lève une IOException et le thread s'arrête (aucune copie temporaire, aucune fuite).
        thread(name = "web-share-zip", isDaemon = true) {
            var sent = 0
            var bytes = 0L
            var skipped = 0
            try {
                ZipOutputStream(BufferedOutputStream(pipeOut, ZIP_CHUNK_BYTES)).use { zip ->
                    zip.setLevel(Deflater.NO_COMPRESSION) // audio déjà compressé : on assemble sans recompresser
                    val buffer = ByteArray(ZIP_CHUNK_BYTES)
                    s.songs.forEachIndexed { i, song ->
                        val input = try {
                            fileAccess.open(song)
                        } catch (e: Exception) {
                            skipped++
                            log.w("WEB-HTTP", "ZIP : titre #$i ignoré (« ${s.names[i]} » illisible : ${e.javaClass.simpleName} ${e.message})")
                            return@forEachIndexed
                        }
                        input.use {
                            zip.putNextEntry(ZipEntry(s.names[i]))
                            while (true) {
                                val read = it.read(buffer)
                                if (read < 0) break
                                zip.write(buffer, 0, read)
                                bytes += read
                            }
                            zip.closeEntry()
                        }
                        sent++
                        if (sent % ZIP_LOG_EVERY == 0 || sent == s.songs.size) log.i("WEB-HTTP", "ZIP pour $ip : $sent/${s.songs.size} titre(s) écrits")
                    }
                }
                log.i("WEB-HTTP", "ZIP TERMINÉ pour $ip : $sent titre(s), $bytes octets de musique, $skipped ignoré(s)")
                onDownloadFinished(ip, bytes, sent)
            } catch (e: IOException) {
                log.w("WEB-HTTP", "ZIP interrompu par $ip après $sent/${s.songs.size} titre(s) : ${e.message}")
            } catch (e: Exception) {
                log.e("WEB-HTTP", "ZIP : erreur inattendue après $sent titre(s) : ${e.javaClass.simpleName} ${e.message}", e)
            } finally {
                runCatching { pipeOut.close() }
            }
        }
        return newChunkedResponse(Response.Status.OK, "application/zip", pipeIn).attachment(ZIP_NAME)
    }

    // ── Réponses communes ───────────────────────────────────────────────────────────────────────

    private fun html(page: String): Response =
        newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page).apply { addHeader("Cache-Control", "no-store") }

    private fun notFound(): Response = newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not Found")

    private fun serverError(): Response = newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Read error")

    /** Force l'enregistrement : nom ASCII de repli + nom complet encodé en UTF-8 (RFC 5987) pour les accents, l'arabe, le grec… */
    private fun Response.attachment(name: String): Response {
        val ascii = name.map { if (it.code in 32..126 && it != '"' && it != '\\') it else '_' }.joinToString("")
        val utf8 = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        addHeader("Content-Disposition", "attachment; filename=\"$ascii\"; filename*=UTF-8''$utf8")
        addHeader("Cache-Control", "no-store")
        return this
    }

    /**
     * Compte les octets lus et signale la fin : complète si toute la taille annoncée a été lue (ou, taille inconnue,
     * si la fin du fichier a été atteinte), sinon interrompue à la fermeture.
     */
    private class CountingStream(
        input: InputStream,
        private val total: Long,
        private val onEnd: (bytes: Long, complete: Boolean) -> Unit,
    ) : FilterInputStream(input) {
        private var count = 0L
        private var eof = false
        private val ended = AtomicBoolean(false)

        override fun read(): Int = super.read().also { if (it >= 0) count++ else { eof = true; finish() } }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) count += it else if (it < 0) { eof = true; finish() } }
        override fun close() { finish(); super.close() }

        private fun finish() {
            if (ended.compareAndSet(false, true)) onEnd(count, if (total >= 0) count >= total else eof)
        }
    }

    private companion object {
        const val ZIP_NAME = "Fostiva-Music.zip"
        const val PIPE_BUFFER_BYTES = 256 * 1024
        const val ZIP_CHUNK_BYTES = 64 * 1024
        const val ZIP_LOG_EVERY = 10
    }
}