package com.fostiva.app.share.ui

import android.content.Context
import android.widget.Toast
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.ShareConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Ouvre l'écran de partage depuis n'importe où (écran de lecture, menus d'actions) sans toucher aux
 * signatures des écrans existants : un état global observé par [ShareHost].
 *
 * CHANGEMENT — deux sortes d'ouverture :
 *  - menus d'actions ([open], [openPlaylist]) : la sélection est déjà faite → écran de confirmation direct ;
 *  - bouton partage du lecteur ([openFromPlayer]) : choix entre « le titre en cours » et « l'application ».
 */
object ShareOverlayController {

    /** [initialIds] : titres présélectionnés (vide = aucun titre, seul le partage de l'application est possible). */
    data class Request(
        val initialIds: List<Long>,
        val label: UiText,
        /** Non nul : on partage cette playlist entière (le récepteur la recréera). */
        val playlistId: Long? = null,
        val playlistName: String? = null,
        /** Vrai (bouton du lecteur) : propose aussi « partager l'application ». */
        val offerApp: Boolean = false,
    )

    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request.asStateFlow()

    fun open(context: Context, songs: List<Song> = emptyList()) {
        if (!ShareConfig.isSupported()) {
            Toast.makeText(context, R.string.share_android_version_required, Toast.LENGTH_LONG).show()
            return
        }
        _request.value = Request(songs.map { it.id }, labelFor(songs))
    }

    /**
     * Bouton partage du lecteur : le titre en cours ([song], null pour une entrée ligne) OU l'application.
     * Sous Android 10 le partage de titres n'existe pas : seul le partage de l'application (feuille de partage) reste proposé.
     */
    fun openFromPlayer(song: Song?) {
        val songs = if (ShareConfig.isSupported()) listOfNotNull(song) else emptyList()
        _request.value = Request(songs.map { it.id }, labelFor(songs), offerApp = true)
    }

    /** Partage d'une playlist entière (menu ⋮ d'une carte de l'onglet Playlists) : sélection préremplie, nom transmis. */
    fun openPlaylist(context: Context, playlistId: Long, playlistName: String) {
        if (!ShareConfig.isSupported()) {
            Toast.makeText(context, R.string.share_android_version_required, Toast.LENGTH_LONG).show()
            return
        }
        _request.value = Request(emptyList(), UiText.res(R.string.share_scope_title_playlist, playlistName), playlistId, playlistName)
    }

    fun close() { _request.value = null }

    private fun labelFor(songs: List<Song>): UiText = when (songs.size) {
        0 -> UiText.raw("")
        1 -> UiText.res(R.string.share_scope_title_one_track, songs[0].title)
        else -> UiText.res(R.string.share_scope_title_tracks, songs.size)
    }
}