package com.fostiva.app.cast

import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — LocalHttpServer v5
 *
 * Serveur HTTP embarqué (NanoHTTPD) sur le port 8080.
 * Sert le fichier audio courant aux enceintes Sonos via le réseau local.
 *
 * v5 — PLUSIEURS FICHIERS SERVIS EN MÊME TEMPS (ENCHAÎNEMENT SANS SILENCE)
 * Avant : un seul « fichier courant » pour toute URL /stream?v=… — impossible de laisser l'enceinte
 * précharger le morceau SUIVANT (SetNextAVTransportURI) sans qu'elle reçoive le fichier du morceau en cours.
 * Maintenant : [registerStream] associe le paramètre `v` de l'URL à un fichier ; chaque requête est servie
 * d'après son `v` (repli : fichier courant si `v` est absent/inconnu — compatibilité). Seuls les
 * [MAX_STREAMS] enregistrements les plus récents sont gardés (morceau courant + suivant + marge).
 *
 * ════════════════════════════════════════════════════════════════════
 * v5 — DIFFUSION SONOS : ROBUSTESSE + VÉRIFICATION
 * ════════════════════════════════════════════════════════════════════
 *  - Range : une borne de fin au-delà de la taille du fichier est ramenée à la fin
 *    (RFC 7233) au lieu de répondre 416 (Sonos peut demander « bytes=0-<très grand> »).
 *  - HEAD : réponse construite SANS passer par la variante String de NanoHTTPD
 *    (qui peut ajouter « ; charset=UTF-8 » au Content-Type d'un flux audio).
 *  - Compteurs [getCount] / [lastGetAtMs] / [lastClientIp] : CastBridge s'en sert pour
 *    savoir si l'enceinte est réellement venue chercher le fichier (diagnostic
 *    « l'enceinte n'atteint pas le téléphone » vs « elle l'atteint mais ne lit pas »).
 *  - [mimeFor] exposé : CastBridge l'utilise pour les métadonnées DIDL de repli.
 *  - Documentation corrigée : le schéma envoyé à l'enceinte est décidé par CastBridge
 *    (http:// direct en premier choix ; x-rincon-mp3radio:// seulement en repli).
 *
 * CORRECTIONS v3 (rappel) :
 *
 * 1. SCHEME x-rincon-mp3radio vs http
 *    Le serveur sert toujours via http:// (le schéma annoncé à l'enceinte est
 *    choisi par CastBridge).
 *
 * 2. RÉPONSE HEAD CORRECTE
 *    Sonos envoie systématiquement HEAD avant GET pour vérifier :
 *    - Content-Length (pour savoir si le fichier est de taille fixe)
 *    - Content-Type (pour vérifier le format)
 *    - Accept-Ranges (pour savoir si le seek est possible)
 *    Sans réponse HEAD correcte, Sonos peut abandonner le stream.
 *
 * 3. RANGE REQUESTS
 *    Sonos envoie Range: bytes=0- pour commencer le stream depuis le début.
 *    On répond avec 206 Partial Content + Content-Range.
 *
 * 4. EN-TÊTES ICY (Shoutcast)
 *    x-rincon-mp3radio traite le stream comme une radio Shoutcast.
 *    Sonos peut envoyer un header "Icy-MetaData: 1" pour demander
 *    des métadonnées inline. On répond avec "icy-metaint: 0" pour
 *    indiquer qu'on n'envoie pas de métadonnées inline.
 *
 * ════════════════════════════════════════════════════════════════════
 * v4 — LOGGING COMPLET VIA DjLogger (catégorie CAST)
 * ════════════════════════════════════════════════════════════════════
 * Point de diagnostic essentiel : ce fichier permet de savoir si
 * l'enceinte Sonos a NE SERAIT-CE QUE tenté de contacter le téléphone.
 * Si aucune requête n'apparaît jamais ici pendant un test de diffusion
 * → le problème est réseau (pare-feu, AP-isolation, mauvaise IP envoyée
 * à Sonos) et se situe AVANT ce fichier. Si des requêtes apparaissent
 * mais échouent → le détail (méthode, URI, Range, IP cliente, code de
 * réponse renvoyé) est maintenant tout loggué.
 */
@Singleton
class LocalHttpServer @Inject constructor(
    private val djLogger: com.fostiva.app.dj.util.DjLogger,
) : NanoHTTPD(PORT) {

    private val TAG    = "LocalHttpServer"
    private val netLog = CastLog(djLogger, TAG)

    @Volatile private var currentFile: File? = null

    /** v5 : fichiers servis, par jeton `v` (ordre d'insertion conservé pour évincer les plus anciens). */
    private val streams = java.util.Collections.synchronizedMap(LinkedHashMap<String, File>())
    @Volatile private var requestCount: Int = 0

    /** Nombre de requêtes GET reçues depuis le démarrage du process (HEAD exclus). */
    @Volatile var getCount: Int = 0
        private set
    /** Horodatage (ms epoch) du dernier GET reçu, 0 si aucun. */
    @Volatile var lastGetAtMs: Long = 0L
        private set
    /** IP du dernier client ayant fait un GET (= l'enceinte qui vient chercher le fichier). */
    @Volatile var lastClientIp: String = ""
        private set

    // ── Cycle de vie ──────────────────────────────────────────────────

    fun startServer() {
        if (isAlive) {
            netLog.d(TAG, "startServer() ignoré — serveur déjà actif sur le port $PORT")
            return
        }
        try {
            start(SOCKET_READ_TIMEOUT, false) // false = pas de daemon thread
            netLog.i(TAG, "Serveur HTTP démarré sur le port $PORT (chemin de streaming : $STREAM_PATH)")
        } catch (e: IOException) {
            netLog.e(TAG, "Impossible de démarrer le serveur HTTP sur le port $PORT " +
                    "(déjà utilisé par un autre process ? permission réseau manquante ?)", e)
        }
    }

    fun stopServer() {
        if (!isAlive) {
            netLog.d(TAG, "stopServer() ignoré — serveur déjà arrêté")
            return
        }
        stop()
        clearStreams()
        netLog.i(TAG, "Serveur HTTP arrêté (aura servi $requestCount requête(s) durant cette session)")
    }

    fun setCurrentFile(file: File?) {
        currentFile = file
        if (file == null) {
            netLog.w(TAG, "setCurrentFile(null) — plus aucun fichier ne sera servi")
        } else {
            netLog.i(TAG, "Fichier exposé : ${file.absolutePath} " +
                    "(existe=${file.exists()}, lisible=${file.canRead()}, taille=${file.length()} octets)")
        }
    }

    fun streamUrl(localIp: String): String = "http://$localIp:$PORT$STREAM_PATH"

    /** v5 : enregistre [file] sous le jeton [token] (valeur du paramètre `v` de l'URL de flux). */
    fun registerStream(token: String, file: File) {
        synchronized(streams) {
            streams.remove(token)
            streams[token] = file
            while (streams.size > MAX_STREAMS) {
                val oldest = streams.keys.first()
                streams.remove(oldest)
                netLog.d(TAG, "Flux évincé (au-delà de $MAX_STREAMS) : v=$oldest")
            }
        }
        netLog.i(TAG, "Flux enregistré : v=$token → ${file.name} (${file.length()} octets) — ${streams.size} flux servi(s)")
    }

    /** Oublie tous les flux enregistrés (fin de diffusion). */
    fun clearStreams() {
        synchronized(streams) { streams.clear() }
        netLog.d(TAG, "Flux enregistrés : tous oubliés")
    }

    /** Fichier à servir pour cette requête : celui du jeton `v`, sinon le fichier courant. */
    private fun fileFor(session: IHTTPSession): File? {
        val token = session.parameters["v"]?.firstOrNull()
        if (token != null) {
            streams[token]?.let { return it }
            netLog.w(TAG, "    jeton v=$token inconnu (évincé ou jamais enregistré) → repli sur le fichier courant")
        }
        return currentFile
    }

    // ── Requêtes ──────────────────────────────────────────────────────

    override fun serve(session: IHTTPSession): Response {
        requestCount++
        val method       = session.method
        val uri          = session.uri
        val range        = session.headers["range"]
        val icy          = session.headers["icy-metadata"]
        val userAgent    = session.headers["user-agent"]
        val remoteIp     = runCatching { session.remoteIpAddress }.getOrNull() ?: "?"
        val allHeaders   = session.headers.entries.joinToString { "${it.key}=${it.value}" }

        netLog.i(TAG, "◄── Requête #$requestCount reçue : $method $uri depuis $remoteIp " +
                "| User-Agent=$userAgent | Range=$range | Icy-MetaData=$icy")
        netLog.d(TAG, "    En-têtes complets requête #$requestCount : $allHeaders")

        // Accepter /stream et /stream.mp3 (Sonos ajoute parfois une extension)
        val validPath = uri == STREAM_PATH ||
                uri.startsWith("$STREAM_PATH.") ||
                uri == "/"

        if (!validPath) {
            netLog.w(TAG, "    → 404 : chemin '$uri' non reconnu (attendu : '$STREAM_PATH')")
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not Found")
        }

        val response = when (method) {
            Method.HEAD -> serveHead(fileFor(session))
            Method.GET  -> {
                getCount++
                lastGetAtMs = System.currentTimeMillis()
                lastClientIp = remoteIp
                serveGet(session, fileFor(session))
            }
            else        -> {
                netLog.w(TAG, "    → 405 : méthode '$method' non supportée")
                newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "Method Not Allowed")
            }
        }

        netLog.i(TAG, "──► Réponse #$requestCount envoyée à $remoteIp : ${response.status}")
        return response
    }

    private fun serveHead(file: File?): Response {
        if (file == null || !file.exists()) {
            netLog.e(TAG, "    HEAD refusé : aucun fichier courant défini (currentFile=${file?.absolutePath})")
            return newFixedLengthResponse(
                Response.Status.SERVICE_UNAVAILABLE, MIME_PLAINTEXT, "No file")
        }
        val mime = mimeType(file)
        netLog.d(TAG, "    HEAD OK — ${file.name} (${file.length()} octets, mime=$mime)")
        // InputStream vide (et non String "") : le Content-Type reste exactement « $mime »
        return newFixedLengthResponse(Response.Status.OK, mime, java.io.ByteArrayInputStream(ByteArray(0)), 0L).apply {
            addHeader("Content-Length",  file.length().toString())
            addHeader("Accept-Ranges",   "bytes")
            addHeader("icy-metaint",     "0")
            addDlnaHeaders(mime)
        }
    }

    private fun serveGet(session: IHTTPSession, file: File?): Response {
        if (file == null || !file.exists() || !file.canRead()) {
            netLog.e(TAG, "    GET refusé : fichier indisponible — " +
                    "path=${file?.absolutePath} exists=${file?.exists()} canRead=${file?.canRead()}")
            return newFixedLengthResponse(
                Response.Status.SERVICE_UNAVAILABLE, MIME_PLAINTEXT, "No file available")
        }

        val fileLength  = file.length()
        val mime        = mimeType(file)
        val rangeHeader = session.headers["range"]

        return if (rangeHeader != null) {
            serveRange(file, fileLength, mime, rangeHeader)
        } else {
            netLog.i(TAG, "    GET complet — ${file.name} (${fileLength} octets, mime=$mime)")
            newFixedLengthResponse(Response.Status.OK, mime, FileInputStream(file), fileLength).apply {
                addHeader("Content-Length", fileLength.toString())
                addHeader("Accept-Ranges",  "bytes")
                addHeader("icy-metaint",    "0")
                addDlnaHeaders(mime)
            }
        }
    }

    private fun serveRange(file: File, fileLength: Long, mime: String, rangeHeader: String): Response {
        val (start, end) = parseRange(rangeHeader, fileLength)
            ?: run {
                netLog.e(TAG, "    Range invalide reçu : '$rangeHeader' pour un fichier de $fileLength octets → 416")
                return newFixedLengthResponse(
                    Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "Bad range"
                ).apply { addHeader("Content-Range", "bytes */$fileLength") }
            }

        val length = end - start + 1
        netLog.i(TAG, "    GET Range $start-$end / $fileLength octets (${file.name}, ${length} octets renvoyés)")

        return try {
            val stream = FileInputStream(file).also { it.skip(start) }
            newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, mime, stream, length).apply {
                addHeader("Content-Range",  "bytes $start-$end/$fileLength")
                addHeader("Content-Length", length.toString())
                addHeader("Accept-Ranges",  "bytes")
                addHeader("icy-metaint",    "0")
                addDlnaHeaders(mime)
            }
        } catch (e: IOException) {
            netLog.e(TAG, "    Erreur de lecture du fichier pendant le Range $start-$end", e)
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Read error")
        }
    }

    // ── En-têtes ──────────────────────────────────────────────────────

    private fun Response.addDlnaHeaders(mime: String) {
        addHeader("transferMode.dlna.org",    "Streaming")
        addHeader("contentFeatures.dlna.org",
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;" +
                    "DLNA.ORG_FLAGS=01700000000000000000000000000000")
        addHeader("Cache-Control", "no-cache, no-store")
        addHeader("Connection",    "keep-alive")
    }

    // ── Helpers ───────────────────────────────────────────────────────

    private fun parseRange(header: String, fileLength: Long): Pair<Long, Long>? {
        if (!header.startsWith("bytes=")) return null
        val spec = header.removePrefix("bytes=")
        return when {
            spec.contains("-") && spec.substringAfter("-").isNotEmpty() -> {
                val s = spec.substringBefore("-").toLongOrNull() ?: return null
                val e = (spec.substringAfter("-").toLongOrNull() ?: return null)
                    .coerceAtMost(fileLength - 1) // RFC 7233 : fin au-delà du fichier → jusqu'à la fin
                if (s < 0 || s >= fileLength || s > e) null else s to e
            }
            spec.endsWith("-") -> {
                val s = spec.removeSuffix("-").toLongOrNull() ?: return null
                if (s < 0 || s >= fileLength) null else s to (fileLength - 1)
            }
            spec.startsWith("-") -> {
                val n = spec.removePrefix("-").toLongOrNull() ?: return null
                (fileLength - n).coerceAtLeast(0) to (fileLength - 1)
            }
            else -> null
        }
    }

    /** Type MIME annoncé pour [file] (public : utilisé par CastBridge pour les métadonnées DIDL). */
    fun mimeFor(file: File): String = mimeType(file)

    private fun mimeType(file: File): String = when (file.extension.lowercase()) {
        "mp3"         -> "audio/mpeg"
        "flac"        -> "audio/flac"
        "ogg"         -> "audio/ogg"
        "opus"        -> "audio/opus"
        "m4a"         -> "audio/mp4"
        "aac"         -> "audio/aac"
        "wav"         -> "audio/wav"
        "aiff", "aif" -> "audio/aiff"
        else          -> "audio/mpeg"
    }

    companion object {
        const val PORT              = 8080
        const val STREAM_PATH       = "/stream"
        private const val SOCKET_READ_TIMEOUT = 10_000
        /** v5 : nombre maximal de flux enregistrés simultanément. */
        private const val MAX_STREAMS = 4
    }
}