package com.fostiva.app.share.model

import com.fostiva.app.i18n.UiText

/** État complet observé par l'UI et la notification. Une seule session à la fois. */
data class ShareUiState(
    val role: ShareRole? = null,
    val stage: ShareStage = ShareStage.IDLE,
    val sessionId: String = "",
    val peerName: String = "",
    val transport: ShareTransport? = null,
    val preferredTransport: ShareTransport? = null,
    val tokenUrl: String? = null,
    val message: UiText? = null,
    val offer: ShareOffer? = null,
    val totalTracks: Int = 0,
    val doneTracks: Int = 0,
    val skippedTracks: Int = 0,
    val failedTracks: Int = 0,
    val currentTitle: String = "",
    val bytesDone: Long = 0L,
    val bytesTotal: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    /** Wi-Fi à rejoindre à la main si la connexion automatique ne marche pas (émetteur : à donner ; récepteur : à rejoindre). */
    val linkSsid: String = "",
    val linkPassphrase: String = "",
    /** Le récepteur attend que l'utilisateur rejoigne lui-même le réseau. */
    val manualJoin: Boolean = false,
    /** Fréquence du Wi-Fi connecté côté émetteur (MHz, -1 si aucun) : sert à conseiller l'utilisateur. */
    val homeWifiMhz: Int = -1,
    val resultSummary: UiText? = null,
    val errorDetail: String = "",
) {
    val progressFraction: Float
        get() = if (bytesTotal > 0) (bytesDone.toDouble() / bytesTotal).toFloat().coerceIn(0f, 1f) else 0f
}