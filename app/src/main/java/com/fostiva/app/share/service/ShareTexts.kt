package com.fostiva.app.share.service

import android.content.Context
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.model.ShareRole
import com.fostiva.app.share.model.ShareStage
import com.fostiva.app.share.model.ShareUiState

/**
 * Textes d'état partagés par l'écran et la notification (un seul endroit pour les formulations).
 * INTERNATIONALISATION : les libellés sont des [UiText] (traduits par l'appelant avec son contexte localisé) ;
 * les formats de taille prennent un contexte pour utiliser les unités de la langue courante.
 */
object ShareTexts {

    /** Libellé de l'étape, ou null au repos (rien à afficher). */
    fun stageLabel(s: ShareUiState): UiText? = when (s.stage) {
        ShareStage.IDLE -> null
        ShareStage.PREPARING -> UiText.res(R.string.share_stage_preparing)
        ShareStage.WAITING_PEER -> UiText.res(R.string.share_stage_waiting_peer)
        ShareStage.TOKEN_RECEIVED -> UiText.res(R.string.share_stage_token_received)
        ShareStage.JOINING_LINK -> UiText.res(R.string.share_stage_joining_link)
        ShareStage.CONNECTING -> UiText.res(R.string.share_stage_connecting)
        ShareStage.HANDSHAKE -> UiText.res(R.string.share_stage_handshake)
        ShareStage.AWAITING_ACCEPT ->
            if (s.role == ShareRole.EMITTER) {
                UiText.res(
                    R.string.share_stage_awaiting_accept_emitter,
                    if (s.peerName.isBlank()) UiText.res(R.string.share_peer_default_name) else UiText.raw(s.peerName),
                )
            } else UiText.res(R.string.share_stage_awaiting_accept_receiver)
        ShareStage.TRANSFERRING -> UiText.res(R.string.share_stage_transferring, s.doneTracks + s.failedTracks, s.totalTracks)
        ShareStage.FINALIZING -> UiText.res(R.string.share_stage_finalizing)
        ShareStage.DONE -> UiText.res(R.string.share_stage_done)
        ShareStage.FAILED -> UiText.res(R.string.share_stage_failed)
        ShareStage.CANCELLED -> UiText.res(R.string.share_stage_cancelled)
    }

    fun formatBytes(context: Context, bytes: Long): String = when {
        bytes >= 1_073_741_824L -> context.getString(R.string.size_gigabytes, bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> context.getString(R.string.size_megabytes, bytes / 1_048_576.0)
        bytes >= 1_024L -> context.getString(R.string.size_kilobytes, bytes / 1_024.0)
        else -> context.getString(R.string.size_bytes, bytes)
    }

    fun formatSpeed(context: Context, bytesPerSec: Long): String =
        if (bytesPerSec <= 0) "" else context.getString(R.string.size_per_second, formatBytes(context, bytesPerSec))
}