package com.fostiva.app.share.model

/** Proposition affichée au récepteur avant de commencer (après déduplication). */
data class ShareOffer(
    val emitterName: String,
    val totalTracks: Int,
    val totalBytes: Long,
    /** Fichiers IDENTIQUES déjà présents (même SHA-256) : toujours ignorés. */
    val duplicates: Int,
    /** Même titre / artiste / durée déjà présents mais dans un AUTRE fichier : ignorés par défaut, au choix de l'utilisateur. */
    val similar: Int,
    /** Titres vraiment nouveaux. */
    val newTracks: Int,
    val newBytes: Long,
    val similarBytes: Long,
    val freeBytes: Long,
) {
    fun tracksToReceive(skipSimilar: Boolean): Int = newTracks + if (skipSimilar) 0 else similar
    fun bytesToReceive(skipSimilar: Boolean): Long = newBytes + if (skipSimilar) 0L else similarBytes

    /** freeBytes < 0 = espace libre inconnu (on ne bloque pas). */
    fun enoughSpace(skipSimilar: Boolean): Boolean = freeBytes < 0 || bytesToReceive(skipSimilar) <= freeBytes
}