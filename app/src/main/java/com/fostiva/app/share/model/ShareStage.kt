package com.fostiva.app.share.model

/** Étape courante d'une session (même enum pour l'émetteur et le récepteur). */
enum class ShareStage {
    IDLE,
    PREPARING,
    WAITING_PEER,
    TOKEN_RECEIVED,
    JOINING_LINK,
    CONNECTING,
    HANDSHAKE,
    AWAITING_ACCEPT,
    TRANSFERRING,
    FINALIZING,
    DONE,
    FAILED,
    CANCELLED;

    val isTerminal: Boolean get() = this == DONE || this == FAILED || this == CANCELLED
}