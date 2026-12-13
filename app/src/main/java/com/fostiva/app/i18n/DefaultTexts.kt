package com.fostiva.app.i18n

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.fostiva.app.R
import com.fostiva.app.data.repository.FavoritesPlaylistManager

/**
 * Fostiva — Textes par défaut utilisés quand une information manque (« Artiste inconnu », « Album inconnu »…).
 *
 * Ces textes sont demandés par des propriétés du modèle (ex. `Song.displayArtist`) qui n'ont pas de contexte :
 * ils sont donc mémorisés ici, dans la langue COURANTE, et rafraîchis au démarrage de FostivaApp puis à chaque
 * changement de langue. Rien n'est stocké en base dans une langue donnée : les données restent neutres, seul
 * l'affichage est traduit.
 */
object DefaultTexts {
    @Volatile var unknownArtist: String = "Artiste inconnu"; private set
    @Volatile var unknownAlbum: String = "Album inconnu"; private set

    /** Relit les textes dans la langue choisie. [context] : n'importe quel contexte (il est ré-enveloppé ici). */
    fun refresh(context: Context) {
        val localized = LocaleManager.wrap(context)
        unknownArtist = localized.getString(R.string.unknown_artist)
        unknownAlbum = localized.getString(R.string.unknown_album)
    }
}

/**
 * Nom AFFICHÉ d'une playlist. La playlist des favoris est enregistrée en base sous un nom fixe
 * ([FavoritesPlaylistManager.FAVORITES_PLAYLIST_NAME]) : on affiche sa version traduite ; les autres playlists
 * gardent le nom choisi par l'utilisateur.
 */
@Composable
fun playlistDisplayName(name: String): String =
    if (name == FavoritesPlaylistManager.FAVORITES_PLAYLIST_NAME) "❤ " + stringResource(R.string.favorites_playlist_name) else name