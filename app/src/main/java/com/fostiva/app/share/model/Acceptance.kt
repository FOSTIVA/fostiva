package com.fostiva.app.share.model

/** Réponse du récepteur à l'offre : accepter ou non, et s'il ignore aussi les titres déjà présents sous une autre version de fichier. */
class Acceptance(val accepted: Boolean, val skipSimilar: Boolean)