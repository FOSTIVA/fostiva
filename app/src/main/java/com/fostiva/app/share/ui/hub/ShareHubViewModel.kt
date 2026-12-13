package com.fostiva.app.share.ui.hub

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.apk.ApkSource
import com.fostiva.app.share.data.SelectionResolver
import com.fostiva.app.share.data.SelectionScope
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.service.ShareSessionManager
import com.fostiva.app.share.ui.ShareOverlayController
import com.fostiva.app.share.web.LocalWebShareManager
import com.fostiva.app.share.web.WebShareContent
import com.fostiva.app.share.web.WebShareState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Sélection courante de l'écran d'accueil du partage : libellé, identifiants des titres et taille totale. */
class SelectionSummary(val label: UiText, val logLabel: String, val ids: List<Long>, val totalBytes: Long, val playlistName: String? = null)

/**
 * Accueil du partage.
 *
 * CHANGEMENT — le ViewModel n'observe plus la bibliothèque (artistes, albums, genres, playlists, titres) : le
 * choix d'une sélection se fait dans les menus d'actions des onglets. Il garde seulement :
 *  - la sélection reçue à l'ouverture (titres ou playlist) et le démarrage de l'émission ;
 *  - le partage de l'APPLICATION : feuille de partage Android (méthode A) ou hotspot + QR codes (méthode B,
 *    voir [LocalWebShareManager]) ;
 *  - le partage de TITRES « Sans Fostiva / sans Internet » : même hotspot + QR codes, le navigateur de l'autre
 *    téléphone télécharge les fichiers (voir [startSongsWifi]).
 */
@HiltViewModel
class ShareHubViewModel @Inject constructor(
    private val resolver: SelectionResolver,
    private val manager: ShareSessionManager,
    private val webManager: LocalWebShareManager,
    private val apkSource: ApkSource,
    private val log: ShareLog,
) : ViewModel() {

    var summary by mutableStateOf<SelectionSummary?>(null)
        private set
    var notice by mutableStateOf<UiText?>(null)
        private set

    /** Message d'erreur de la page « partager l'application » (APK non partageable…). */
    var appNotice by mutableStateOf<UiText?>(null)
        private set

    /** État du partage par navigateur en cours (application ou titres). */
    val webState: StateFlow<WebShareState> = webManager.state

    private var handled: ShareOverlayController.Request? = null

    /** Appelé à chaque ouverture : réinitialise la sélection (le ViewModel survit entre deux ouvertures). */
    fun init(request: ShareOverlayController.Request) {
        if (handled === request) return
        handled = request
        summary = null
        notice = null
        appNotice = null
        log.i("HUB", "ouverture du partage — playlist=${request.playlistId ?: "non"} · titres présélectionnés=${request.initialIds.size} · choix application=${request.offerApp}")
        val playlistId = request.playlistId
        if (playlistId != null) select(SelectionScope.Playlist(playlistId, request.playlistName.orEmpty()))
        else if (request.initialIds.isNotEmpty()) select(SelectionScope.Ids(request.initialIds, request.label))
    }

    private fun select(scope: SelectionScope) {
        viewModelScope.launch {
            val resolved = resolver.resolve(scope)
            if (resolved.isEmpty()) {
                summary = null
                notice = UiText.res(R.string.share_hub_notice_empty)
                log.w("HUB", "sélection vide: ${resolver.logLabel(scope)}")
                return@launch
            }
            notice = null
            summary = SelectionSummary(
                resolver.label(scope), resolver.logLabel(scope), resolved.map { it.id }, resolved.sumOf { it.fileSizeBytes },
                (scope as? SelectionScope.Playlist)?.name,
            )
            log.i("HUB", "sélection: ${summary?.logLabel} → ${resolved.size} titre(s), ${summary?.totalBytes} octets")
        }
    }

    fun start() {
        val s = summary ?: return
        log.i("HUB", "démarrage du partage: ${s.logLabel} (${s.ids.size} titres) · playlist=${s.playlistName ?: "non"}")
        ShareOverlayController.close()
        manager.startEmitter(s.ids, playlistName = s.playlistName)
    }

    fun logChoice(message: String) = log.i("HUB", message)

    // ── Partage de l'application ────────────────────────────────────────────────────────────────

    /** Méthode A : feuille de partage Android (Quick Share, Bluetooth, messageries…) avec l'APK installé. */
    fun shareAppViaApps(context: Context) {
        appNotice = null
        log.i("APK", "méthode A : préparation de l'APK pour la feuille de partage Android")
        viewModelScope.launch {
            val uri = apkSource.shareUri()
            if (uri == null) {
                appNotice = UiText.res(R.string.share_app_unavailable)
                log.w("APK", "méthode A impossible : APK non partageable (voir les lignes précédentes)")
                return@launch
            }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = ApkSource.APK_MIME
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, context.getString(R.string.share_app_chooser_title))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(chooser) }
                .onSuccess { log.i("APK", "feuille de partage Android ouverte (uri=$uri)") }
                .onFailure {
                    appNotice = UiText.res(R.string.share_error_unexpected)
                    log.e("APK", "ouverture de la feuille de partage impossible : ${it.javaClass.simpleName} ${it.message}", it)
                }
        }
    }

    /** Méthode B : hotspot local + serveur HTTP + QR codes. */
    fun startAppWifi() {
        appNotice = null
        log.i("APK", "méthode B : démarrage du partage par Wi-Fi + QR codes")
        webManager.start(WebShareContent.App)
    }

    // ── Partage de titres « Sans Fostiva / sans Internet » ───────────────────────────────────────

    /** Hotspot local + serveur HTTP + QR codes pour la sélection courante : l'autre téléphone télécharge depuis son navigateur. */
    fun startSongsWifi() {
        val s = summary ?: return
        log.i("WEB", "mode « Sans Fostiva » : démarrage pour ${s.logLabel} (${s.ids.size} titres)")
        viewModelScope.launch {
            val songs = resolver.byIds(s.ids)
            webManager.start(WebShareContent.Songs(songs, s.logLabel))
        }
    }

    /** Arrête le partage par navigateur (application ou titres) : hotspot et serveur fermés. */
    fun stopWebShare(reason: String) = webManager.stop(reason)
}