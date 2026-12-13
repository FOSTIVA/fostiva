package com.fostiva.app.share.service

import android.content.Context
import com.fostiva.app.R
import com.fostiva.app.di.ApplicationScope
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.Acceptance
import com.fostiva.app.share.model.ShareCancelledException
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.model.ShareOffer
import com.fostiva.app.share.model.ShareRole
import com.fostiva.app.share.model.ShareStage
import com.fostiva.app.share.model.ShareSummary
import com.fostiva.app.share.model.ShareTransport
import com.fostiva.app.share.model.ShareUiState
import com.fostiva.app.share.nfc.NfcTokenHolder
import com.fostiva.app.share.token.ShareToken
import com.fostiva.app.share.token.ShareTokenCodec
import com.fostiva.app.share.token.ShareTokenFactory
import com.fostiva.app.share.transfer.EmitterSession
import com.fostiva.app.share.transfer.ReceiverSession
import com.fostiva.app.share.transfer.ShareStateSink
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * Chef d'orchestre du partage : UNE session à la fois (émetteur ou récepteur). Expose l'état à l'UI et à la
 * notification, démarre le service au premier plan, convertit chaque issue (fin, annulation, erreur) en
 * un état final lisible et loggue tout. Les sessions elles-mêmes ne connaissent que [ShareStateSink].
 */
@Singleton
class ShareSessionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
    private val emitterProvider: Provider<EmitterSession>,
    private val receiverProvider: Provider<ReceiverSession>,
    private val log: ShareLog,
) : ShareStateSink {

    private val _state = MutableStateFlow(ShareUiState())
    val state: StateFlow<ShareUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var acceptance: CompletableDeferred<Acceptance>? = null
    private var pendingToken: ShareToken? = null
    private var lastSongIds: List<Long> = emptyList()
    private var lastPlaylistName: String? = null

    @Volatile private var cancelReason: UiText? = null
    /** Motif d'annulation FRANÇAIS, réservé aux logs. */
    @Volatile private var cancelLogReason: String? = null
    @Volatile private var restartRequested = false
    @Volatile private var restartTransport: ShareTransport? = null

    val isBusy: Boolean get() = job?.isActive == true

    // ── ShareStateSink ──────────────────────────────────────────────

    override fun update(transform: (ShareUiState) -> ShareUiState) { _state.update(transform) }

    override suspend fun askAcceptance(offer: ShareOffer): Acceptance {
        val answer = CompletableDeferred<Acceptance>()
        acceptance = answer
        _state.update { it.copy(stage = ShareStage.AWAITING_ACCEPT, offer = offer, message = null) }
        val result = withTimeoutOrNull(ShareConfig.ACCEPT_WAIT_TIMEOUT_MS) { answer.await() } ?: Acceptance(false, true)
        acceptance = null
        log.i("MANAGER", "réponse du récepteur à l'offre: ${if (result.accepted) "ACCEPTÉ" else "refusé / sans réponse"} · ignorer les autres versions d'un même titre=${result.skipSimilar}")
        return result
    }

    // ── Commandes de l'UI ───────────────────────────────────────────

    /** [playlistName] non nul : l'émetteur partage une playlist entière, le récepteur la recréera. */
    fun startEmitter(songIds: List<Long>, preferred: ShareTransport? = null, playlistName: String? = null) {
        if (!ShareConfig.isSupported()) { log.w("MANAGER", "startEmitter ignoré: Android < 10"); return }
        if (isBusy) { log.w("MANAGER", "startEmitter ignoré: une session est déjà active"); return }
        launchEmitter(songIds, preferred, playlistName)
    }

    /** Appelé par le routeur d'intents (QR lu par l'appareil photo, tag NFC). */
    fun offerToken(url: String) {
        val current = _state.value
        if (isBusy || (current.stage != ShareStage.IDLE && !current.stage.isTerminal)) {
            log.w("MANAGER", "jeton ignoré: une session est déjà en cours (étape ${current.stage})")
            return
        }
        if (!ShareConfig.isSupported()) {
            _state.value = ShareUiState(role = ShareRole.RECEIVER, stage = ShareStage.FAILED, message = UiText.res(R.string.share_android_version_required))
            return
        }
        try {
            val token = ShareTokenCodec.decode(url)
            pendingToken = token
            log.setSession(token.sessionId)
            log.i("MANAGER", "jeton reçu et valide: ${token.describe()}")
            _state.value = ShareUiState(role = ShareRole.RECEIVER, stage = ShareStage.TOKEN_RECEIVED, sessionId = token.sessionId, transport = token.transport, tokenUrl = url)
        } catch (e: ShareException) {
            log.w("MANAGER", "jeton refusé: ${e.technical}")
            _state.value = ShareUiState(role = ShareRole.RECEIVER, stage = ShareStage.FAILED, message = e.userMessage, errorDetail = e.technical)
        }
    }

    /** Lance la réception une fois les prérequis (permission, Wi-Fi) remplis. */
    fun beginReceive() {
        val token = pendingToken ?: return
        if (_state.value.stage != ShareStage.TOKEN_RECEIVED || isBusy) return
        pendingToken = null
        launchSession(ShareRole.RECEIVER) { receiverProvider.get().run(this, token) }
    }

    fun decideAcceptance(accept: Boolean, skipSimilar: Boolean = true) { acceptance?.complete(Acceptance(accept, skipSimilar)) }

    /** Change de technique de lien pendant l'attente (null = automatique) : session relancée, hashs déjà en cache donc rapide. */
    fun switchTransport(transport: ShareTransport?) {
        val s = _state.value
        if (s.role != ShareRole.EMITTER || !isBusy || (s.stage != ShareStage.WAITING_PEER && s.stage != ShareStage.PREPARING)) return
        if (transport == s.preferredTransport) return
        log.i("MANAGER", "changement de mode demandé: ${transport?.name ?: "AUTO"}")
        restartTransport = transport
        restartRequested = true
        job?.cancel(CancellationException("changement de mode"))
    }

    /**
     * @param reason    motif AFFICHÉ (traduit) ;
     * @param logReason motif FRANÇAIS pour les logs.
     */
    fun cancel(reason: UiText = UiText.res(R.string.share_cancelled_default), logReason: String = "Partage annulé.") {
        log.i("MANAGER", "annulation demandée: $logReason · ${snapshot()}")
        cancelReason = reason
        cancelLogReason = logReason
        val running = job
        if (running != null && running.isActive) running.cancel(CancellationException(logReason)) else reset()
    }

    /** Retour à l'état de repos (fermeture de l'écran de résultat). */
    fun reset() {
        if (isBusy) return
        pendingToken = null
        _state.value = ShareUiState()
    }

    // ── Interne ─────────────────────────────────────────────────────

    private fun launchEmitter(songIds: List<Long>, preferred: ShareTransport?, playlistName: String? = null) {
        lastSongIds = songIds
        lastPlaylistName = playlistName
        val sid = ShareTokenFactory.newSessionId()
        log.setSession(sid)
        _state.value = ShareUiState(
            role = ShareRole.EMITTER, stage = ShareStage.PREPARING, sessionId = sid,
            preferredTransport = preferred, totalTracks = songIds.size, message = UiText.res(R.string.share_stage_preparing),
        )
        launchSession(ShareRole.EMITTER) { emitterProvider.get().run(this, sid, songIds, preferred, playlistName) }
    }

    private fun launchSession(role: ShareRole, block: suspend () -> ShareSummary) {
        cancelReason = null
        cancelLogReason = null
        ShareForegroundService.start(context)
        job = scope.launch(Dispatchers.IO) {
            try {
                val summary = block()
                _state.update { it.copy(stage = ShareStage.DONE, message = null, resultSummary = summary.toText(role)) }
            } catch (e: ShareCancelledException) {
                log.i("MANAGER", "session terminée par annulation du pair/utilisateur: ${e.technical}")
                _state.update { it.copy(stage = ShareStage.CANCELLED, message = e.reason) }
            } catch (e: CancellationException) {
                if (restartRequested) {
                    restartRequested = false
                    log.i("MANAGER", "relance de la session émetteur en mode ${restartTransport?.name ?: "AUTO"}")
                    launchEmitter(lastSongIds, restartTransport, lastPlaylistName)
                } else {
                    log.i("MANAGER", "session annulée: ${cancelLogReason ?: "sans motif"}")
                    _state.update { it.copy(stage = ShareStage.CANCELLED, message = cancelReason ?: UiText.res(R.string.share_cancelled_default)) }
                }
            } catch (e: Throwable) {
                val reason = cancelReason
                if (restartRequested) {
                    restartRequested = false
                    log.i("MANAGER", "relance de la session émetteur en mode ${restartTransport?.name ?: "AUTO"} (interruption réseau normale: ${e.javaClass.simpleName})")
                    launchEmitter(lastSongIds, restartTransport, lastPlaylistName)
                } else if (reason != null) {
                    log.i("MANAGER", "erreur réseau consécutive à l'annulation (${cancelLogReason ?: "sans motif"}): ${e.javaClass.simpleName}")
                    _state.update { it.copy(stage = ShareStage.CANCELLED, message = reason) }
                } else {
                    log.e("MANAGER", "session en échec · ${snapshot()}", e)
                    _state.update {
                        it.copy(
                            stage = ShareStage.FAILED, message = userMessageFor(e),
                            errorDetail = (e as? ShareException)?.technical ?: "${e.javaClass.simpleName}: ${e.message}",
                        )
                    }
                }
            } finally {
                acceptance?.cancel()
                acceptance = null
                NfcTokenHolder.clear()
            }
        }
    }

    /** Écrit une ligne NFC dans le fichier de logs depuis l'interface (qui n'a pas accès à ShareLog). */
    fun logNfc(message: String) = log.i("NFC", message)

    /** Où en était la session (utile pour comprendre une annulation ou une coupure en plein transfert). */
    private fun snapshot(): String {
        val s = _state.value
        return "état: étape=${s.stage} titres=${s.doneTracks}/${s.totalTracks} échecs=${s.failedTracks} octets=${s.bytesDone}/${s.bytesTotal} pair='${s.peerName}'"
    }

    private fun userMessageFor(e: Throwable): UiText = when (e) {
        is ShareException -> e.userMessage
        is SocketTimeoutException -> UiText.res(R.string.share_error_peer_silent)
        is EOFException, is SocketException -> UiText.res(R.string.share_error_connection_lost)
        is IOException -> UiText.res(R.string.share_error_communication)
        is SecurityException -> UiText.res(R.string.share_error_permission_missing)
        else -> UiText.res(R.string.share_error_unexpected)
    }
}