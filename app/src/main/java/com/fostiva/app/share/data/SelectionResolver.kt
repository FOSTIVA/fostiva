package com.fostiva.app.share.data

import com.fostiva.app.R
import com.fostiva.app.data.dao.PlaylistDao
import com.fostiva.app.i18n.UiText
import com.fostiva.app.data.entity.SongEntity
import javax.inject.Inject
import javax.inject.Singleton

/** Transforme un [SelectionScope] en liste de titres (hors fichiers manquants), en réutilisant les DAO existants. */
@Singleton
class SelectionResolver @Inject constructor(
    private val playlistDao: PlaylistDao,
    private val shareDao: ShareSongDao,
) {
    suspend fun resolve(scope: SelectionScope): List<SongEntity> = when (scope) {
        is SelectionScope.Ids -> byIds(scope.ids)
        is SelectionScope.Playlist -> playlistDao.getSongsForPlaylist(scope.id)
    }.filter { !it.isMissing }

    /** Conserve l'ordre demandé ; découpe en paquets pour rester sous la limite de variables SQLite. */
    suspend fun byIds(ids: List<Long>): List<SongEntity> {
        if (ids.isEmpty()) return emptyList()
        val byId = ids.distinct().chunked(500).flatMap { shareDao.getByIds(it) }.associateBy { it.id }
        return ids.distinct().mapNotNull { byId[it] }
    }

    /** Libellé AFFICHÉ (traduit). */
    fun label(scope: SelectionScope): UiText = when (scope) {
        is SelectionScope.Ids -> scope.label
        is SelectionScope.Playlist -> UiText.res(R.string.share_scope_title_playlist, scope.name)
    }

    /** Libellé FRANÇAIS réservé aux logs. */
    fun logLabel(scope: SelectionScope): String = when (scope) {
        is SelectionScope.Ids -> "titres choisis (${scope.ids.size})"
        is SelectionScope.Playlist -> "Playlist « ${scope.name} »"
    }
}