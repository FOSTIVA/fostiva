package com.fostiva.app.share.web

import android.content.Context
import com.fostiva.app.R
import com.fostiva.app.data.entity.SongEntity
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.apk.ApkSource
import com.fostiva.app.share.data.SongFileAccess
import com.fostiva.app.share.link.EmitterLink
import com.fostiva.app.share.link.HotspotEmitterProvider
import com.fostiva.app.share.link.LocalAddressFinder
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareException
import dagger.hilt.android.qualifiers.ApplicationContext
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Ce que le petit serveur local met à disposition du navigateur de l'autre téléphone. */
sealed interface WebShareContent {
    /** L'installateur de Fostiva (méthode B du partage de l'application). */
    data object App : WebShareContent

    /** Des titres de la bibliothèque, téléchargeables un par un ou en ZIP (« Sans Fostiva »). */
    data class Songs(val songs: List<SongEntity>, val logLabel: String) : WebShareContent
}

/** Nature du partage en cours (sert aux textes de l'écran des QR codes). */
enum class WebShareKind { APP, SONGS }

/** Étapes d'un partage par Wi-Fi + QR codes. */
enum class WebShareStage { IDLE, PREPARING, READY, FAILED }

/**
 * État affiché par l'écran des QR codes.
 * [wifiQr] = QR standard « WIFI:… » (lu par l'appareil photo de n'importe quel Android : rejoint le hotspot) ;
 * [url] = adresse HTTP à ouvrir dans le navigateur de l'autre téléphone (l'APK, ou la liste des titres).
 * [downloadsStarted] = demandes de téléchargement reçues ; [itemsCompleted] = fichiers entièrement envoyés
 * (un titre = 1, un ZIP = le nombre de titres qu'il contient, l'APK = 1).
 */
data class WebShareState(
    val stage: WebShareStage = WebShareStage.IDLE,
    val kind: WebShareKind = WebShareKind.APP,
    val ssid: String? = null,
    val passphrase: String? = null,
    val wifiQr: String? = null,
    val url: String? = null,
    val downloadsStarted: Int = 0,
    val itemsCompleted: Int = 0,
    val error: UiText? = null,
)

/**
 * Fostiva — Partage HORS LIGNE par navigateur, SANS rien d'installé côté récepteur : l'application (méthode B) et
 * désormais aussi les TITRES (mode « Sans Fostiva / sans Internet »).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — remplace ApkShareManager (supprimé) : même moteur, deux contenus possibles
 * ════════════════════════════════════════════════════════════════════
 * Déroulé (identique pour l'application et pour les titres) :
 *  1. ouverture du hotspot local (sans Internet) via [HotspotEmitterProvider] ;
 *  2. démarrage d'un [WebShareHttpServer] qui sert le contenu choisi ;
 *  3. deux QR codes : « rejoindre le Wi-Fi » puis « ouvrir l'adresse » ;
 *  4. fermeture automatique après [ttlFor] ou à l'arrêt demandé ; hotspot et serveur sont toujours refermés
 *     dans le `finally` (annulation, erreur, expiration).
 * Tout est écrit dans le fichier de logs commun (catégorie SHARE, étiquettes WEB / WEB-HTTP).
 */
@Singleton
class LocalWebShareManager @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val apkSource: ApkSource,
    private val fileAccess: SongFileAccess,
    private val hotspot: HotspotEmitterProvider,
    private val log: ShareLog,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(WebShareState())
    val state: StateFlow<WebShareState> = _state.asStateFlow()
    private var job: Job? = null

    fun start(content: WebShareContent) {
        if (job?.isActive == true) {
            log.w("WEB", "démarrage ignoré : un partage par navigateur est déjà en cours")
            return
        }
        job = scope.launch { run(content) }
    }

    /** Arrête le partage (hotspot + serveur fermés) et remet l'état à zéro. Sans effet s'il n'y a rien en cours. */
    fun stop(reason: String) {
        val running = job?.isActive == true
        job?.cancel()
        job = null
        if (running || _state.value.stage != WebShareStage.IDLE) log.i("WEB", "arrêt du partage par navigateur — $reason")
        _state.value = WebShareState()
    }

    private fun kindOf(content: WebShareContent) = if (content is WebShareContent.App) WebShareKind.APP else WebShareKind.SONGS

    /** Les titres peuvent demander plus de temps (beaucoup de fichiers) que l'APK (un seul fichier). */
    private fun ttlFor(content: WebShareContent) =
        if (content is WebShareContent.App) ShareConfig.SESSION_TTL_MS else ShareConfig.WEB_SONGS_TTL_MS

    private suspend fun run(content: WebShareContent) {
        val kind = kindOf(content)
        log.setSession("web-" + UUID.randomUUID().toString().take(6))
        log.banner(if (kind == WebShareKind.APP) "PARTAGE DE L'APPLICATION (hotspot + QR + HTTP)" else "PARTAGE DE TITRES SANS Fostiva (hotspot + QR + HTTP)")
        _state.value = WebShareState(stage = WebShareStage.PREPARING, kind = kind)

        var link: EmitterLink? = null
        var server: WebShareHttpServer? = null
        try {
            val source = prepareSource(content)

            link = withTimeoutOrNull(ShareConfig.EMITTER_LINK_TIMEOUT_MS) { hotspot.open() }
                ?: throw ShareException(UiText.res(R.string.share_error_hotspot_failed), "hotspot : délai de ${ShareConfig.EMITTER_LINK_TIMEOUT_MS} ms dépassé")
            val ip = link.ipHint
                ?: throw ShareException(UiText.res(R.string.share_app_error_no_ip), "adresse IP du hotspot non détectée (adresses vues : ${LocalAddressFinder.describeAll()})")

            server = WebShareHttpServer(
                source = source,
                fileAccess = fileAccess,
                log = log,
                onDownloadStarted = { client ->
                    _state.update { it.copy(downloadsStarted = it.downloadsStarted + 1) }
                    log.i("WEB", "téléchargement commencé par $client")
                },
                onDownloadFinished = { client, bytes, items ->
                    _state.update { it.copy(itemsCompleted = it.itemsCompleted + items) }
                    log.i("WEB", "téléchargement TERMINÉ par $client ($items fichier(s), $bytes octets)")
                },
            ).also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }

            val url = if (source is WebShareSource.Apk) "http://$ip:${server.port}/${ApkSource.APK_FILE_NAME}" else "http://$ip:${server.port}/"
            log.i("WEB", "prêt — ssid=${link.ssid} sécurité=WPA${link.security} caché=${link.hidden} url=$url durée=${ttlFor(content) / 1000} s")
            _state.value = WebShareState(
                stage = WebShareStage.READY,
                kind = kind,
                ssid = link.ssid,
                passphrase = link.passphrase,
                wifiQr = wifiQrPayload(link.ssid, link.passphrase, link.security, link.hidden),
                url = url,
            )

            delay(ttlFor(content))
            log.i("WEB", "durée maximale atteinte (${ttlFor(content) / 1000} s) : fermeture")
            _state.value = WebShareState(stage = WebShareStage.FAILED, kind = kind, error = UiText.res(R.string.share_app_expired))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ShareException) {
            log.e("WEB", "échec : ${e.technical}", e)
            _state.value = WebShareState(stage = WebShareStage.FAILED, kind = kind, error = e.userMessage)
        } catch (e: Exception) {
            log.e("WEB", "échec inattendu : ${e.javaClass.simpleName} ${e.message}", e)
            _state.value = WebShareState(stage = WebShareStage.FAILED, kind = kind, error = UiText.res(R.string.share_error_unexpected))
        } finally {
            runCatching { server?.stop() }
            link?.close()
            log.i("WEB", "serveur et hotspot fermés")
        }
    }

    /** Prépare ce que le serveur va servir (localise l'APK, ou construit la page des titres dans la langue de l'application). */
    private fun prepareSource(content: WebShareContent): WebShareSource = when (content) {
        is WebShareContent.App -> {
            val apk = when (val located = apkSource.locate()) {
                is ApkSource.Located.Ok -> located
                is ApkSource.Located.Unavailable -> throw ShareException(UiText.res(R.string.share_app_unavailable), "APK non partageable : ${located.technical}")
            }
            log.i("WEB", "APK à servir : ${apk.file.length()} octets (signature=${apk.signature})")
            WebShareSource.Apk(apk.file)
        }
        is WebShareContent.Songs -> {
            if (content.songs.isEmpty()) throw ShareException(UiText.res(R.string.share_hub_notice_empty), "aucun titre à servir (${content.logLabel})")
            val localized = LocaleManager.wrap(appContext)
            val language = LocaleManager.effectiveLanguage(appContext)
            val names = WebShareNames.forSongs(content.songs)
            val html = WebSharePage.build(localized, language, content.songs, names)
            log.i("WEB", "titres à servir : ${content.songs.size} (${content.logLabel}) · page ${html.length} caractères · langue=${language.code}")
            WebShareSource.Songs(content.songs, names, html)
        }
    }

    /**
     * Charge utile du QR « rejoindre le Wi-Fi » au format standard (ZXing / appareil photo Android) :
     * `WIFI:T:WPA;S:ssid;P:mot_de_passe;H:false;;`. Les caractères `\ ; , : "` sont échappés par `\`.
     * WPA3 (SAE) est annoncé `SAE`, sinon `WPA` (qui couvre WPA/WPA2).
     */
    private fun wifiQrPayload(ssid: String, pass: String, security: Int, hidden: Boolean): String {
        fun esc(s: String) = buildString {
            s.forEach { c -> if (c in "\\;,:\"") append('\\'); append(c) }
        }
        val type = if (security == 3) "SAE" else "WPA"
        return "WIFI:T:$type;S:${esc(ssid)};P:${esc(pass)};H:$hidden;;"
    }
}