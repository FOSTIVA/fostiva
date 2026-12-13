package com.fostiva.app.data.model

/**
 * Fostiva — Modèle domaine : Playlist
 *
 * Représente une liste de lecture créée par l'utilisateur.
 * Les pistes associées sont chargées séparément via [PlaylistRepository.getSongsForPlaylist].
 */
data class Playlist(
    val id: Long = 0,
    val name: String,
    /** Nombre de pistes (calculé via JOIN dans le DAO — pas stocké). */
    val songCount: Int = 0,
    /** Durée totale en millisecondes (calculée via JOIN). */
    val totalDurationMs: Long = 0,
    /** Artwork : URI de la première piste de la liste, ou null. */
    val artworkUri: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)
