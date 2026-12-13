package com.fostiva.app.share.transfer

import com.fostiva.app.share.model.Acceptance
import com.fostiva.app.share.model.ShareOffer
import com.fostiva.app.share.model.ShareUiState

/** Ce qu'une session (émetteur ou récepteur) peut faire vers le gestionnaire : publier son état et demander l'accord. */
interface ShareStateSink {
    fun update(transform: (ShareUiState) -> ShareUiState)

    /** Affiche la proposition au récepteur et attend sa réponse (refus si délai dépassé). */
    suspend fun askAcceptance(offer: ShareOffer): Acceptance
}