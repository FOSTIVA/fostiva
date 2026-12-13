package com.fostiva.app.widget

import com.fostiva.app.audio.QueueManager
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.repository.FavoritesPlaylistManager
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.playback.DjPlaybackController
import com.fostiva.app.dj.session.SkipDetector
import com.fostiva.app.dj.util.DjLogger
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Fostiva — Point d'entrée Hilt du widget.
 *
 * [WidgetActionCallback] et [FostivaWidgetContent] (Glance) sont instanciés par le framework, pas par
 * Hilt : ils ne peuvent donc pas recevoir de dépendances par injection. Même solution que
 * ShuffleWorkerEntryPoint / DjWorkerEntryPoint : résolution manuelle via
 * EntryPointAccessors.fromApplication(...).
 *
 * Sert :
 *  - au bouton cœur du grand widget : il doit appliquer EXACTEMENT les mêmes effets que le cœur de la
 *    page de lecture (PlayerViewModel.toggleFavorite), c'est-à-dire basculer le favori ET la playlist
 *    "❤ Favoris" via [FavoritesPlaylistManager], puis tracer l'événement DJ (FAVORITED) ;
 *  - NOUVEAU — à [WidgetLog] : accès au [DjLogger] (fichier de log commun, catégorie WIDGET) depuis le
 *    code Glance, qui n'est pas injecté.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun songRepository(): SongRepository
    /** AJOUT (fonds) : mode de fond et fond d'écran personnalisé, lus à chaque dessin du widget. */
    fun userPreferences(): UserPreferences
    fun favoritesPlaylistManager(): FavoritesPlaylistManager
    fun queueManager(): QueueManager
    fun djPlaybackController(): DjPlaybackController
    fun djSkipDetector(): SkipDetector
    fun djLogger(): DjLogger
}