package com.fostiva.app.portability

/**
 * Fostiva — Questions posées à l'utilisateur PENDANT un import de playlist (le ViewModel les affiche et attend la réponse).
 *
 *  - [askFavorites] : le nom de la playlist importée désigne les favoris → ajouter aux favoris (true) ou créer une playlist (false) ;
 *  - [askExistingPlaylist] : une playlist de même nom existe déjà → la mettre à jour ou en créer une nouvelle.
 *
 * Annuler = annulation de l'import entier (CancellationException relancée par l'implémentation).
 */
interface ImportPrompts {

    suspend fun askFavorites(playlistName: String): Boolean

    suspend fun askExistingPlaylist(info: ExistingPlaylistInfo): ExistingChoice

    companion object {
        /** Aucune question : comportement historique (une playlist est toujours créée, nom rendu unique). */
        val NONE: ImportPrompts = object : ImportPrompts {
            override suspend fun askFavorites(playlistName: String): Boolean = false
            override suspend fun askExistingPlaylist(info: ExistingPlaylistInfo): ExistingChoice = ExistingChoice.CREATE_NEW
        }
    }
}

/** Ce que l'utilisateur voit pour décider : la playlist locale déjà présente et ce que la liste importée y changerait. */
data class ExistingPlaylistInfo(
    val importedName: String,
    val existingName: String,
    val existingSongs: Int,
    val importedSongs: Int,
    /** Titres de la liste importée absents de la playlist locale. */
    val newSongs: Int,
)

/** Réponse à « une playlist de ce nom existe déjà ». */
enum class ExistingChoice {
    /** Ajoute à la playlist locale les titres qui lui manquent ; ne retire rien ; l'ordre local est conservé. */
    ADD_MISSING,

    /** Remplace le contenu de la playlist locale par celui de la liste importée (même titres, même ordre). */
    REPLACE,

    /** Crée une nouvelle playlist (nom rendu unique : « Nom (2) »). */
    CREATE_NEW,
}