package com.fostiva.app.cast

import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — UPnPController v10
 *
 * Commandes SOAP/UPnP vers une enceinte Sonos (port 1400), via OkHttp (le header
 * SOAPACTION est envoyé tel quel, guillemets compris — Sonos l'exige).
 *
 * URI du stream : http:// DIRECT en premier choix, CurrentURIMetaData vide (validé).
 * Les replis (métadonnées DIDL, x-rincon-mp3radio://) sont décidés par CastBridge.
 *
 * ════════════════════════════════════════════════════════════════════
 * v10 — ENCHAÎNEMENT SANS SILENCE + VOLUME PLUS DOUX POUR L'ENCEINTE
 * ════════════════════════════════════════════════════════════════════
 *  - [setNextAvTransportUri] : SetNextAVTransportURI — prévient l'enceinte du morceau SUIVANT pour qu'elle
 *    l'enchaîne d'elle-même (plus de silence de rechargement). Le résultat n'est jamais présumé : CastBridge
 *    relit [MediaInfo.nextUri] puis observe si l'enceinte enchaîne réellement (tout est loggé).
 *  - [MediaInfo.nextUri] : NextURI relu dans GetMediaInfo.
 *  - [getGroupVolume] / [setGroupVolume] : paramètre `snapshot` — SnapshotGroupVolume n'est plus envoyé à
 *    CHAQUE pas de volume (2 requêtes inutiles par pression de touche sur le coordinateur qui diffuse).
 *
 * ════════════════════════════════════════════════════════════════════
 * v9 — GROUPES 100 % LOCAUX + VOLUMES + ENTRÉE AUX
 * ════════════════════════════════════════════════════════════════════
 *  - [joinGroup] : une enceinte rejoint le groupe d'un coordinateur
 *    (SetAVTransportURI « x-rincon:<uuid du coordinateur> » — méthode standard Sonos/SoCo).
 *    La sortie de groupe reste [becomeStandaloneCoordinator]. Plus aucun appel au Cloud Sonos.
 *  - [getVolume] / [getGroupVolume] / [setGroupVolume] / [snapshotGroupVolume] : volume
 *    individuel et volume de GROUPE (GroupRenderingControl, à envoyer au coordinateur).
 *    Le volume d'une enceinte seule dans un groupe se règle toujours avec [setVolume].
 *  - Entrée Aux d'un Port : pas de fonction dédiée, CastBridge envoie
 *    setAvTransportUri(« x-rincon-stream:<uuid du Port> ») au coordinateur cible.
 *
 * ════════════════════════════════════════════════════════════════════
 * v8 — « IMPOSER NOTRE SOURCE » : OUTILS DE PRISE DE CONTRÔLE
 * ════════════════════════════════════════════════════════════════════
 * Nouveautés (toutes loggées dans DjLogger, catégorie CAST) :
 *  - [getTransportInfo] / [getMediaInfo] / [getPositionInfo] : ce que l'enceinte joue
 *    VRAIMENT (TV, Spotify, file d'attente, ou « x-rincon:RINCON_… » = esclave d'un
 *    autre coordinateur). Sert à diagnostiquer, vérifier et surveiller la source.
 *  - [becomeStandaloneCoordinator] : sort l'enceinte de son groupe (BecomeCoordinator
 *    OfStandaloneGroup) pour qu'elle puisse jouer NOTRE flux seule. Sans cela, une
 *    enceinte « membre » d'un groupe ne peut pas recevoir SetAVTransportURI.
 *  - [setPlayMode] : repasse en lecture normale (un mode répétition/aléatoire resté
 *    actif ferait boucler ou mélanger notre unique piste).
 *  - [getMute] : simple diagnostic (une enceinte muette « ne joue rien »).
 *  - Échappement XML de l'URI et des métadonnées (avant : aucun → fragile dès qu'une
 *    URL contient « & » ou qu'on envoie du DIDL).
 *  - [buildDidl] : métadonnées DIDL-Lite (titre/artiste) pour la stratégie de repli.
 *  - [describeError] : traduit une exception (code UPnP AVTransport 701…718, 402, 501,
 *    timeout, connexion refusée…) en phrase lisible pour l'UI et les logs.
 *  - soapPost() RETOURNE désormais le corps de la réponse ; mode compact
 *    (verbose=false) pour la surveillance périodique afin de ne pas noyer le log.
 *
 * ════════════════════════════════════════════════════════════════════
 * v7 (rappel) — LOGGING COMPLET VIA DjLogger (catégorie CAST)
 * ════════════════════════════════════════════════════════════════════
 * Requête ET réponse SOAP complètes, code HTTP, errorCode/errorDescription UPnP,
 * temps de réponse, distinction « erreur SOAP » / « aucune réponse ».
 */
@Singleton
class UPnPController @Inject constructor(
    private val djLogger: com.fostiva.app.dj.util.DjLogger,
) {

    private val TAG    = "UPnPController"
    private val netLog = CastLog(djLogger, TAG)

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    // ── Modèles de réponse ────────────────────────────────────────────

    /** État de transport : PLAYING, PAUSED_PLAYBACK, STOPPED, TRANSITIONING… */
    data class TransportInfo(val state: String, val status: String)

    /** Ressource chargée côté enceinte (« x-rincon:RINCON_… » = esclave d'un groupe). */
    data class MediaInfo(val currentUri: String, val nextUri: String = "")

    /** Piste en cours de lecture côté enceinte. */
    data class PositionInfo(val trackUri: String, val relTimeMs: Long, val durationMs: Long)

    // ── Lecture ───────────────────────────────────────────────────────

    suspend fun setAvTransportUri(
        ip       : String,
        port     : Int,
        streamUri: String,
        metadata : String = "",
    ) = withContext(Dispatchers.IO) {
        netLog.section("SET AV TRANSPORT URI → $ip:$port")
        netLog.i(TAG, "Cible=$ip:$port streamUri=\"$streamUri\" metadataLength=${metadata.length}")

        soapPost(
            ip = ip, port = port, path = PATH_AV,
            action = "$SVC_AV#SetAVTransportURI",
            body = envelope(
                SVC_AV, "SetAVTransportURI",
                "<InstanceID>0</InstanceID>" +
                        "<CurrentURI>${xmlEscape(streamUri)}</CurrentURI>" +
                        "<CurrentURIMetaData>${xmlEscape(metadata)}</CurrentURIMetaData>",
            ),
        )
        netLog.i(TAG, "✓ SetAVTransportURI confirmé OK par $ip")
    }

    /**
     * v10 — SetNextAVTransportURI : annonce le morceau SUIVANT à l'enceinte (enchaînement automatique à la fin
     * du morceau courant, sans repasser par le téléphone). Lève [SoapException] si l'enceinte refuse l'action
     * (le caller décide alors de se rabattre sur la bascule classique).
     */
    suspend fun setNextAvTransportUri(
        ip       : String,
        port     : Int,
        nextUri  : String,
        metadata : String = "",
    ) = withContext(Dispatchers.IO) {
        netLog.section("SET NEXT AV TRANSPORT URI → $ip:$port")
        netLog.i(TAG, "Cible=$ip:$port nextUri=\"$nextUri\" metadataLength=${metadata.length}")
        soapPost(
            ip = ip, port = port, path = PATH_AV,
            action = "$SVC_AV#SetNextAVTransportURI",
            body = envelope(
                SVC_AV, "SetNextAVTransportURI",
                "<InstanceID>0</InstanceID>" +
                        "<NextURI>${xmlEscape(nextUri)}</NextURI>" +
                        "<NextURIMetaData>${xmlEscape(metadata)}</NextURIMetaData>",
            ),
        )
        netLog.i(TAG, "✓ SetNextAVTransportURI confirmé OK par $ip")
    }

    suspend fun play(ip: String, port: Int) = withContext(Dispatchers.IO) {
        netLog.section("PLAY → $ip:$port")
        soapPost(ip, port, PATH_AV, "$SVC_AV#Play",
            envelope(SVC_AV, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>"))
        netLog.i(TAG, "✓ Play confirmé OK par $ip")
    }

    suspend fun pause(ip: String, port: Int) = withContext(Dispatchers.IO) {
        netLog.section("PAUSE → $ip:$port")
        runCatching {
            soapPost(ip, port, PATH_AV, "$SVC_AV#Pause", envelope(SVC_AV, "Pause", "<InstanceID>0</InstanceID>"))
        }
            .onSuccess { netLog.i(TAG, "✓ Pause confirmé OK par $ip") }
            .onFailure { netLog.w(TAG, "Pause $ip a échoué (non-bloquant) : ${it.message}") }
    }

    suspend fun stop(ip: String, port: Int) = withContext(Dispatchers.IO) {
        netLog.section("STOP → $ip:$port")
        runCatching {
            soapPost(ip, port, PATH_AV, "$SVC_AV#Stop", envelope(SVC_AV, "Stop", "<InstanceID>0</InstanceID>"))
        }
            .onSuccess { netLog.i(TAG, "✓ Stop confirmé OK par $ip") }
            .onFailure { netLog.w(TAG, "Stop $ip a échoué (non-bloquant) : ${it.message}") }
    }

    /**
     * Seek AVTransport en REL_TIME ("H:MM:SS"). Non bloquant : un échec est loggé en
     * avertissement (la lecture continue alors depuis 0:00). Sonos n'accepte généralement
     * le Seek qu'une fois en lecture/transition terminée (erreur UPnP 701 sinon).
     * @return true si l'enceinte a accepté le Seek.
     */
    suspend fun seek(ip: String, port: Int, positionMs: Long): Boolean = withContext(Dispatchers.IO) {
        val total = (positionMs.coerceAtLeast(0L) / 1000L)
        val target = String.format(java.util.Locale.US, "%d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60)
        netLog.section("SEEK → $ip:$port position=$target (${positionMs}ms)")
        runCatching {
            soapPost(ip, port, PATH_AV, "$SVC_AV#Seek",
                envelope(SVC_AV, "Seek", "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>$target</Target>"))
        }
            .onSuccess { netLog.i(TAG, "✓ Seek($target) confirmé OK par $ip") }
            .onFailure { netLog.w(TAG, "Seek($target) $ip a échoué (non-bloquant) : ${it.message}") }
            .isSuccess
    }

    suspend fun setVolume(ip: String, port: Int, volume: Int) = withContext(Dispatchers.IO) {
        val v = volume.coerceIn(0, 100)
        netLog.section("SET VOLUME → $ip:$port = $v%")
        runCatching {
            soapPost(ip, port, PATH_RC, "$SVC_RC#SetVolume",
                envelope(SVC_RC, "SetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>$v</DesiredVolume>"))
        }
            .onSuccess { netLog.i(TAG, "✓ SetVolume($v%) confirmé OK par $ip") }
            .onFailure { netLog.w(TAG, "SetVolume $ip a échoué (non-bloquant) : ${it.message}") }
    }

    // ── Prise de contrôle ─────────────────────────────────────────────

    /**
     * Sort l'enceinte de son groupe : elle devient coordinateur de son propre groupe
     * (les éventuels autres membres du groupe d'origine continuent entre eux).
     * @return true si l'enceinte a accepté.
     */
    suspend fun becomeStandaloneCoordinator(ip: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        netLog.section("BECOME STANDALONE COORDINATOR → $ip:$port")
        runCatching {
            soapPost(ip, port, PATH_AV, "$SVC_AV#BecomeCoordinatorOfStandaloneGroup",
                envelope(SVC_AV, "BecomeCoordinatorOfStandaloneGroup", "<InstanceID>0</InstanceID>"))
        }
            .onSuccess { netLog.i(TAG, "✓ $ip est maintenant coordinateur de son propre groupe") }
            .onFailure { netLog.e(TAG, "✗ BecomeCoordinatorOfStandaloneGroup $ip a échoué : ${describeError(it)}", it) }
            .isSuccess
    }

    /** Remet la lecture en mode NORMAL (ni répétition ni aléatoire). Non bloquant. */
    suspend fun setPlayMode(ip: String, port: Int, mode: String = "NORMAL"): Boolean = withContext(Dispatchers.IO) {
        netLog.section("SET PLAY MODE → $ip:$port = $mode")
        runCatching {
            soapPost(ip, port, PATH_AV, "$SVC_AV#SetPlayMode",
                envelope(SVC_AV, "SetPlayMode", "<InstanceID>0</InstanceID><NewPlayMode>$mode</NewPlayMode>"))
        }
            .onSuccess { netLog.i(TAG, "✓ PlayMode=$mode confirmé OK par $ip") }
            .onFailure { netLog.w(TAG, "SetPlayMode($mode) $ip a échoué (non-bloquant) : ${describeError(it)}") }
            .isSuccess
    }


    // ── Groupes & volumes de groupe (100 % local) ─────────────────────

    /**
     * [memberIp] rejoint le groupe dont [coordinatorUuid] est le coordinateur.
     * @return true si l'enceinte a accepté.
     */
    suspend fun joinGroup(memberIp: String, port: Int, coordinatorUuid: String): Boolean = withContext(Dispatchers.IO) {
        netLog.section("JOIN GROUP → $memberIp rejoint $coordinatorUuid")
        runCatching {
            soapPost(memberIp, port, PATH_AV, "$SVC_AV#SetAVTransportURI",
                envelope(SVC_AV, "SetAVTransportURI",
                    "<InstanceID>0</InstanceID>" +
                            "<CurrentURI>${xmlEscape("x-rincon:$coordinatorUuid")}</CurrentURI>" +
                            "<CurrentURIMetaData></CurrentURIMetaData>"))
        }
            .onSuccess { netLog.i(TAG, "✓ $memberIp a rejoint le groupe de $coordinatorUuid") }
            .onFailure { netLog.e(TAG, "✗ JOIN $memberIp → $coordinatorUuid a échoué : ${describeError(it)}", it) }
            .isSuccess
    }

    /** Volume individuel (RenderingControl). null si injoignable. */
    suspend fun getVolume(ip: String, port: Int, verbose: Boolean = false): Int? = withContext(Dispatchers.IO) {
        runCatching {
            val r = soapPost(ip, port, PATH_RC, "$SVC_RC#GetVolume",
                envelope(SVC_RC, "GetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel>"), verbose)
            tag(r, "CurrentVolume")?.trim()?.toIntOrNull()
        }.onFailure { netLog.w(TAG, "GetVolume $ip a échoué : ${describeError(it)}") }.getOrNull()
    }

    /** Fige les ratios de volume des membres (requis avant de lire/changer le volume de groupe). Non bloquant. */
    suspend fun snapshotGroupVolume(coordinatorIp: String, port: Int) = withContext(Dispatchers.IO) {
        runCatching {
            soapPost(coordinatorIp, port, PATH_GRC, "$SVC_GRC#SnapshotGroupVolume",
                envelope(SVC_GRC, "SnapshotGroupVolume", "<InstanceID>0</InstanceID>"), verbose = false)
        }.onFailure { netLog.w(TAG, "SnapshotGroupVolume $coordinatorIp a échoué (non-bloquant) : ${describeError(it)}") }
    }

    /** Volume du GROUPE (envoyé au coordinateur). null si injoignable. */
    suspend fun getGroupVolume(coordinatorIp: String, port: Int, snapshot: Boolean = true): Int? = withContext(Dispatchers.IO) {
        if (snapshot) snapshotGroupVolume(coordinatorIp, port)
        runCatching {
            val r = soapPost(coordinatorIp, port, PATH_GRC, "$SVC_GRC#GetGroupVolume",
                envelope(SVC_GRC, "GetGroupVolume", "<InstanceID>0</InstanceID>"), verbose = false)
            tag(r, "CurrentVolume")?.trim()?.toIntOrNull()
        }.onFailure { netLog.w(TAG, "GetGroupVolume $coordinatorIp a échoué : ${describeError(it)}") }.getOrNull()
    }

    /**
     * Règle le volume du GROUPE (0–100) : Sonos répartit proportionnellement sur les membres.
     * @return true si accepté.
     */
    suspend fun setGroupVolume(coordinatorIp: String, port: Int, volume: Int, snapshot: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        val v = volume.coerceIn(0, 100)
        netLog.section("SET GROUP VOLUME → coordinateur $coordinatorIp = $v% (snapshot=$snapshot)")
        if (snapshot) snapshotGroupVolume(coordinatorIp, port)
        runCatching {
            soapPost(coordinatorIp, port, PATH_GRC, "$SVC_GRC#SetGroupVolume",
                envelope(SVC_GRC, "SetGroupVolume", "<InstanceID>0</InstanceID><DesiredVolume>$v</DesiredVolume>"))
        }
            .onSuccess { netLog.i(TAG, "✓ SetGroupVolume($v%) confirmé OK par $coordinatorIp") }
            .onFailure { netLog.e(TAG, "✗ SetGroupVolume $coordinatorIp a échoué : ${describeError(it)}", it) }
            .isSuccess
    }

    // ── Interrogation d'état (retournent null en cas d'échec — jamais d'exception) ──

    suspend fun getTransportInfo(ip: String, port: Int, verbose: Boolean = true): TransportInfo? =
        withContext(Dispatchers.IO) {
            runCatching {
                val r = soapPost(ip, port, PATH_AV, "$SVC_AV#GetTransportInfo",
                    envelope(SVC_AV, "GetTransportInfo", "<InstanceID>0</InstanceID>"), verbose)
                TransportInfo(
                    state  = tag(r, "CurrentTransportState") ?: "?",
                    status = tag(r, "CurrentTransportStatus") ?: "?",
                )
            }.onFailure { netLog.w(TAG, "GetTransportInfo $ip a échoué : ${describeError(it)}") }.getOrNull()
        }

    suspend fun getMediaInfo(ip: String, port: Int, verbose: Boolean = true): MediaInfo? =
        withContext(Dispatchers.IO) {
            runCatching {
                val r = soapPost(ip, port, PATH_AV, "$SVC_AV#GetMediaInfo",
                    envelope(SVC_AV, "GetMediaInfo", "<InstanceID>0</InstanceID>"), verbose)
                MediaInfo(currentUri = tag(r, "CurrentURI").orEmpty(), nextUri = tag(r, "NextURI").orEmpty())
            }.onFailure { netLog.w(TAG, "GetMediaInfo $ip a échoué : ${describeError(it)}") }.getOrNull()
        }

    suspend fun getPositionInfo(ip: String, port: Int, verbose: Boolean = true): PositionInfo? =
        withContext(Dispatchers.IO) {
            runCatching {
                val r = soapPost(ip, port, PATH_AV, "$SVC_AV#GetPositionInfo",
                    envelope(SVC_AV, "GetPositionInfo", "<InstanceID>0</InstanceID>"), verbose)
                PositionInfo(
                    trackUri   = tag(r, "TrackURI").orEmpty(),
                    relTimeMs  = parseHms(tag(r, "RelTime")),
                    durationMs = parseHms(tag(r, "TrackDuration")),
                )
            }.onFailure { netLog.w(TAG, "GetPositionInfo $ip a échoué : ${describeError(it)}") }.getOrNull()
        }

    /** @return true = muette, false = non muette, null = inconnu. Diagnostic uniquement. */
    suspend fun getMute(ip: String, port: Int): Boolean? = withContext(Dispatchers.IO) {
        runCatching {
            val r = soapPost(ip, port, PATH_RC, "$SVC_RC#GetMute",
                envelope(SVC_RC, "GetMute", "<InstanceID>0</InstanceID><Channel>Master</Channel>"), verbose = false)
            tag(r, "CurrentMute") == "1"
        }.onFailure { netLog.w(TAG, "GetMute $ip a échoué : ${describeError(it)}") }.getOrNull()
    }

    // ── SOAP POST via OkHttp ──────────────────────────────────────────

    /**
     * Envoie une requête SOAP et RETOURNE le corps de la réponse (HTTP 2xx).
     * @param verbose true = requête/réponse complètes dans le log ; false = une ligne compacte
     *                (surveillance périodique). Les ÉCHECS sont toujours loggés en entier.
     * @throws SoapException si l'enceinte répond une erreur HTTP (corps = erreur UPnP)
     */
    private fun soapPost(
        ip     : String,
        port   : Int,
        path   : String,
        action : String,
        body   : String,
        verbose: Boolean = true,
    ): String {
        val url = "http://$ip:$port$path"
        val t0  = System.currentTimeMillis()
        if (verbose) {
            netLog.d(TAG, "→ POST $url\n  SOAPACTION: \"$action\"\n  Content-Type: text/xml; charset=\"utf-8\"\n  Body:\n$body")
        }

        val req = Request.Builder()
            .url(url)
            .header("Content-Type", "text/xml; charset=\"utf-8\"")
            .header("SOAPACTION", "\"$action\"")
            .post(body.toRequestBody("text/xml".toMediaType()))
            .build()

        return try {
            http.newCall(req).execute().use { resp ->
                val elapsed  = System.currentTimeMillis() - t0
                val code     = resp.code
                val respBody = runCatching { resp.body?.string() }.getOrNull() ?: ""
                if (verbose) {
                    netLog.d(TAG, "← HTTP $code en ${elapsed}ms  action=$action\n  Headers réponse: ${resp.headers}\n  Corps réponse:\n$respBody")
                } else {
                    netLog.d(TAG, "← ${action.substringAfter('#')} @ $ip → HTTP $code (${elapsed}ms)")
                }

                if (!resp.isSuccessful) {
                    val upnpCode = Regex("<errorCode>(\\d+)</errorCode>").find(respBody)?.groupValues?.getOrNull(1)
                    val upnpDesc = Regex("<errorDescription>(.*?)</errorDescription>").find(respBody)?.groupValues?.getOrNull(1)
                    netLog.e(TAG, "✗ SOAP ERREUR pour l'action '$action' vers $ip:$port : " +
                            "HTTP $code, UPnP errorCode=${upnpCode ?: "?"}, description=\"${upnpDesc ?: "?"}\"\n" +
                            "  Requête envoyée :\n$body\n" +
                            "  Réponse complète :\n$respBody")
                    throw SoapException(code, upnpCode?.toIntOrNull() ?: 0, respBody)
                }
                respBody
            }
        } catch (e: SoapException) {
            throw e
        } catch (e: Exception) {
            val elapsed = System.currentTimeMillis() - t0
            netLog.e(TAG, "✗ Exception réseau pour l'action '$action' vers $ip:$port après ${elapsed}ms " +
                    "(URL=$url) — pas de réponse HTTP du tout (timeout, connexion refusée, host injoignable...)", e)
            throw e
        }
    }

    class SoapException(
        val httpCode : Int,
        val upnpCode : Int,
        val detail   : String,
    ) : Exception("HTTP $httpCode UPnP $upnpCode: $detail")

    // ── Helpers ───────────────────────────────────────────────────────

    private fun envelope(service: String, action: String, args: String): String =
        """<?xml version="1.0"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
<s:Body>
<u:$action xmlns:u="$service">$args</u:$action>
</s:Body>
</s:Envelope>"""

    /** Contenu (décodé) de la balise [name] dans une réponse SOAP, ou null. */
    private fun tag(xml: String, name: String): String? =
        Regex("<$name>([\\s\\S]*?)</$name>").find(xml)?.groupValues?.getOrNull(1)?.let { xmlUnescape(it) }

    /** "H:MM:SS" (ou "H:MM:SS.mmm") → millisecondes ; "NOT_IMPLEMENTED"/vide → 0. */
    private fun parseHms(s: String?): Long {
        val parts = s?.substringBefore('.')?.split(':') ?: return 0L
        if (parts.size != 3) return 0L
        val h = parts[0].toLongOrNull() ?: return 0L
        val m = parts[1].toLongOrNull() ?: return 0L
        val sec = parts[2].toLongOrNull() ?: return 0L
        return ((h * 60 + m) * 60 + sec) * 1000L
    }

    companion object {
        const val DEFAULT_UPNP_PORT = 1400
        private const val PATH_AV   = "/MediaRenderer/AVTransport/Control"
        private const val PATH_RC   = "/MediaRenderer/RenderingControl/Control"
        private const val SVC_AV    = "urn:schemas-upnp-org:service:AVTransport:1"
        private const val SVC_RC    = "urn:schemas-upnp-org:service:RenderingControl:1"
        private const val PATH_GRC  = "/MediaRenderer/GroupRenderingControl/Control"
        private const val SVC_GRC   = "urn:schemas-upnp-org:service:GroupRenderingControl:1"

        fun xmlEscape(s: String): String = s
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&apos;")

        fun xmlUnescape(s: String): String = s
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&apos;", "'").replace("&amp;", "&")

        /** Métadonnées DIDL-Lite minimales d'une piste audio (titre/artiste affichés côté Sonos). */
        fun buildDidl(title: String, artist: String, mime: String, uri: String): String =
            "<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
                    "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" " +
                    "xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\" " +
                    "xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\">" +
                    "<item id=\"-1\" parentID=\"-1\" restricted=\"true\">" +
                    "<dc:title>${xmlEscape(title)}</dc:title>" +
                    "<dc:creator>${xmlEscape(artist)}</dc:creator>" +
                    "<upnp:class>object.item.audioItem.musicTrack</upnp:class>" +
                    "<res protocolInfo=\"http-get:*:$mime:*\">${xmlEscape(uri)}</res>" +
                    "</item></DIDL-Lite>"

        /** Version AFFICHÉE (traduite) de [describeError] : même diagnostic, texte de l'interface. */
        fun describeErrorUi(e: Throwable): UiText = when (e) {
            is SoapException -> {
                val meaning = when (e.upnpCode) {
                    401 -> R.string.cast_upnp_401; 402 -> R.string.cast_upnp_402; 501 -> R.string.cast_upnp_501
                    701 -> R.string.cast_upnp_701; 702 -> R.string.cast_upnp_702; 703 -> R.string.cast_upnp_703
                    704 -> R.string.cast_upnp_704; 705 -> R.string.cast_upnp_705; 710 -> R.string.cast_upnp_710
                    711 -> R.string.cast_upnp_711; 712 -> R.string.cast_upnp_712; 714 -> R.string.cast_upnp_714
                    715 -> R.string.cast_upnp_715; 716 -> R.string.cast_upnp_716; 718 -> R.string.cast_upnp_718
                    0 -> R.string.cast_upnp_0
                    else -> R.string.cast_upnp_other
                }
                UiText.res(R.string.cast_upnp_error, e.upnpCode, e.httpCode, UiText.res(meaning))
            }
            is java.net.SocketTimeoutException -> UiText.res(R.string.cast_net_timeout)
            is java.net.ConnectException -> UiText.res(R.string.cast_net_refused)
            is java.net.UnknownHostException -> UiText.res(R.string.cast_net_unknown_host)
            else -> UiText.raw("${e.javaClass.simpleName}: ${e.message}")
        }

        /** Traduit une exception d'envoi UPnP en phrase lisible FRANÇAISE (LOGS ; l'UI utilise [describeErrorUi]). */
        fun describeError(e: Throwable): String = when (e) {
            is SoapException -> {
                val meaning = when (e.upnpCode) {
                    401 -> "action inconnue"
                    402 -> "arguments invalides"
                    501 -> "l'action a échoué côté enceinte"
                    701 -> "transition impossible dans l'état actuel (ex. enceinte esclave d'un groupe, ou source verrouillée)"
                    702 -> "aucun contenu"
                    703 -> "erreur de lecture"
                    704 -> "format non pris en charge"
                    705 -> "transport verrouillé"
                    710 -> "mode de positionnement (seek) non pris en charge"
                    711 -> "cible de positionnement (seek) illégale"
                    712 -> "mode de lecture non pris en charge"
                    714 -> "type MIME refusé par l'enceinte"
                    715 -> "contenu occupé"
                    716 -> "ressource introuvable (l'enceinte n'a pas pu récupérer l'URL)"
                    718 -> "InstanceID invalide"
                    0   -> "code UPnP absent de la réponse"
                    else -> "code UPnP non répertorié ici"
                }
                "erreur UPnP ${e.upnpCode} (HTTP ${e.httpCode}) : $meaning"
            }
            is java.net.SocketTimeoutException -> "délai dépassé (l'enceinte ne répond pas)"
            is java.net.ConnectException       -> "connexion refusée (enceinte éteinte, IP changée ou réseau différent)"
            is java.net.UnknownHostException   -> "adresse de l'enceinte introuvable"
            else -> "${e.javaClass.simpleName}: ${e.message}"
        }
    }
}