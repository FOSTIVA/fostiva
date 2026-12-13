package com.fostiva.app.share.model

import com.fostiva.app.i18n.UiText

/** Erreur « métier » du partage : message lisible par l'utilisateur + détail technique pour les logs. */

/**
 * Erreur de partage. INTERNATIONALISATION : [userMessage] est un [UiText] (affiché à l'utilisateur, traduit) ;
 * [technical] est le détail FRANÇAIS réservé aux logs et à l'écran de diagnostic.
 */
open class ShareException(val userMessage: UiText, val technical: String, cause: Throwable? = null) :
    Exception(technical, cause)

class ShareCancelledException(val reason: UiText, technical: String = "annulation du partage") : ShareException(reason, technical)