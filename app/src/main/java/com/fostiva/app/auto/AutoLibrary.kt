package com.fostiva.app.auto

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.fostiva.app.R
import com.fostiva.app.audio.FostivaMediaService
import com.fostiva.app.audio.notificationArtist
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.repository.FavoritesPlaylistManager
import com.fostiva.app.data.repository.PlayHistoryRepository
import com.fostiva.app.data.repository.PlaylistRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.util.AudioLibraryIndex
import com.fostiva.app.util.AudioSort
import com.fostiva.app.util.AudioSortKey
import com.fostiva.app.util.AudioTab
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Identifiants de l'arbre de navigation Android Auto (la voiture ne les voit jamais : elle ne manipule que des chaînes). */
internal object AutoIds {
    const val ROOT = "root"
    /** Racine renvoyée quand Android Auto demande « le dernier morceau écouté » (reprise à la connexion). */
    const val RECENT_ROOT = "recent_root"
    const val TAB_PLAYLISTS = "tab:playlists"
    const val TAB_ARTISTS = "tab:artists"
    const val TAB_ALBUMS = "tab:albums"
    const val TAB_LIBRARY = "tab:library"
    const val LIB_RECENTS = "lib:recents"
    const val LIB_GENRES = "lib:genres"
    const val LIB_TRACKS = "lib:tracks"
    const val PLAYLIST = "pl:"
    const val ARTIST = "ar:"
    const val ALBUM = "al:"
    const val GENRE = "ge:"
    /** Séparateur album / artiste dans l'identifiant d'un album (caractère de contrôle : absent des noms réels). */
    const val SEP = '\u001F'
    /** Une piste jouable = « <identifiant du conteneur>#<id de la piste> » ; « #all » = tout lire depuis le début. */
    const val SONG_SEP = '#'
    const val ALL = "all"
}

/** Demande de lecture résolue : la liste du conteneur et la position de départ. */
class AutoPlayRequest(val songs: List<Song>, val startIndex: Int, val label: String, val curated: Boolean)

/**
 * Fostiva — Android Auto : ARBRE DE NAVIGATION (même organisation et mêmes tris que l'application du téléphone).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER (remplace AutoBrowserTree + la partie « navigation » de l'ancien FostivaAutoMusicService)
 * ════════════════════════════════════════════════════════════════════
 * Onglets (4 au maximum côté voiture) : Playlists (dont Favoris) · Artistes · Albums · Bibliothèque (Récents, Genres, Toutes les pistes).
 * Les listes d'artistes / albums / pistes suivent les TRIS CHOISIS dans l'application (si « mémoriser les tris » est actif ; sinon ordre
 * alphabétique), grâce au même index [AudioLibraryIndex]. Les pochettes ne sont JAMAIS envoyées en bitmap (ancienne version : erreur
 * « transaction trop grosse » dès quelques centaines de morceaux) mais par adresse content:// ([AutoArtworkProvider]).
 * Listes limitées à [MAX_ITEMS] éléments (la voiture ne doit pas défiler indéfiniment).
 */
@UnstableApi
@Singleton
class AutoLibrary @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val songRepository: SongRepository,
    private val playlistRepository: PlaylistRepository,
    private val playHistoryRepository: PlayHistoryRepository,
    private val userPreferences: UserPreferences,
    private val log: AutoLog,
) {
    private class Cache(val index: AudioLibraryIndex, val songs: List<Song>, val builtAt: Long)
    private val cacheLock = Mutex()
    @Volatile private var cache: Cache? = null

    private fun ctx(): Context = LocaleManager.wrap(appContext)
    private fun str(id: Int) = ctx().getString(id)

    /** Index de la bibliothèque, reconstruit au plus toutes les [CACHE_MS] ms (la voiture enchaîne les requêtes). */
    private suspend fun index(): Cache = cacheLock.withLock {
        val c = cache
        if (c != null && System.currentTimeMillis() - c.builtAt < CACHE_MS) return@withLock c
        val t0 = System.currentTimeMillis()
        val songs = songRepository.observeAllSongs().first().filter { !it.isMissing }
        val built = Cache(AudioLibraryIndex.build(songs, c?.index), songs, System.currentTimeMillis())
        cache = built
        log.i("Bibliothèque", "index reconstruit : ${songs.size} morceau(x) en ${System.currentTimeMillis() - t0} ms")
        built
    }

    /** Tris de l'application (Audio › tri) : mêmes critères en voiture. Format stocké (identique à AudioViewModel) : « onglet,CLÉ,sens » séparés par « ; ». */
    private suspend fun sortFor(tab: Int): AudioSort {
        val remember = runCatching { userPreferences.rememberSorts.first() }.getOrDefault(false)
        if (!remember) return AudioSort()
        val stored = runCatching { userPreferences.sortsStored.first() }.getOrDefault("")
        stored.split(';').forEach { entry ->
            val f = entry.split(',')
            if (f.getOrNull(0)?.toIntOrNull() == tab) {
                val key = runCatching { AudioSortKey.valueOf(f.getOrNull(1) ?: "") }.getOrNull()
                if (key != null && key != AudioSortKey.MANUAL) return AudioSort(key, f.getOrNull(2) == "1")
            }
        }
        return AudioSort()
    }

    // ── Éléments ────────────────────────────────────────────────────────────────────────────────────────────────────

    private fun iconUri(drawable: Int): Uri = Uri.parse("android.resource://${appContext.packageName}/$drawable")

    private fun folder(id: String, title: String, subtitle: String?, mediaType: Int, art: Uri?): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title).setSubtitle(subtitle).setArtworkUri(art)
                    .setIsBrowsable(true).setIsPlayable(false).setMediaType(mediaType)
                    .build(),
            ).build()

    private fun songItem(song: Song, parentId: String): MediaItem =
        MediaItem.Builder()
            .setMediaId("$parentId${AutoIds.SONG_SEP}${song.id}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.displayTitle).setArtist(song.notificationArtist())
                    .setAlbumTitle(song.album.ifBlank { null }).setDurationMs(song.durationMs)
                    .setArtworkUri(AutoArtworkProvider.songUri(appContext, song.id))
                    .setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build(),
            ).build()

    private fun playAllItem(parentId: String): MediaItem =
        MediaItem.Builder()
            .setMediaId("$parentId${AutoIds.SONG_SEP}${AutoIds.ALL}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(str(R.string.auto_play_all)).setArtworkUri(iconUri(R.drawable.ic_auto_play_all))
                    .setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build(),
            ).build()

    private fun tracksText(n: Int) = ctx().resources.getQuantityString(R.plurals.count_tracks, n, n)

    fun rootItem(): MediaItem = folder(AutoIds.ROOT, str(R.string.app_name), null, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, null)
    fun recentRootItem(): MediaItem = folder(AutoIds.RECENT_ROOT, str(R.string.auto_root_recent), null, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, null)

    // ── Enfants d'un dossier ────────────────────────────────────────────────────────────────────────────────────────

    /** null = identifiant inconnu. */
    suspend fun children(parentId: String): List<MediaItem>? {
        val t0 = System.currentTimeMillis()
        val result: List<MediaItem>? = when {
            parentId == AutoIds.ROOT -> listOf(
                folder(AutoIds.TAB_PLAYLISTS, str(R.string.auto_root_playlists), str(R.string.auto_root_playlists_subtitle), MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, iconUri(R.drawable.ic_auto_playlist)),
                folder(AutoIds.TAB_ARTISTS, str(R.string.auto_root_artists), str(R.string.auto_root_artists_subtitle), MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS, iconUri(R.drawable.ic_auto_artist)),
                folder(AutoIds.TAB_ALBUMS, str(R.string.auto_root_albums), str(R.string.auto_root_albums_subtitle), MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, iconUri(R.drawable.ic_auto_album)),
                folder(AutoIds.TAB_LIBRARY, str(R.string.auto_root_library), str(R.string.auto_root_library_subtitle), MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, iconUri(R.drawable.ic_auto_library)),
            )
            parentId == AutoIds.RECENT_ROOT -> recentSong()?.let { listOf(songItem(it, AutoIds.LIB_RECENTS)) } ?: emptyList()
            parentId == AutoIds.TAB_PLAYLISTS -> playlistFolders()
            parentId == AutoIds.TAB_ARTISTS -> {
                val c = index()
                c.index.artists("", sortFor(AudioTab.ARTISTS), false).items.take(MAX_ITEMS).map { a ->
                    val art = a.songs.firstOrNull { it.artworkPath != null } ?: a.songs.firstOrNull()
                    folder("${AutoIds.ARTIST}${a.name}", a.label, tracksText(a.trackCount), MediaMetadata.MEDIA_TYPE_ARTIST,
                        art?.let { AutoArtworkProvider.songUri(appContext, it.id) } ?: iconUri(R.drawable.ic_auto_artist))
                }
            }
            parentId == AutoIds.TAB_ALBUMS -> {
                val c = index()
                c.index.albums("", sortFor(AudioTab.ALBUMS), false).items.take(MAX_ITEMS).map { al ->
                    val art = al.songs.firstOrNull { it.artworkPath != null } ?: al.firstSong
                    folder("${AutoIds.ALBUM}${al.name}${AutoIds.SEP}${al.artist}", al.name.ifBlank { str(R.string.auto_unknown_album) },
                        listOf(al.artist.ifBlank { null }, tracksText(al.trackCount)).filterNotNull().joinToString(" · "),
                        MediaMetadata.MEDIA_TYPE_ALBUM, AutoArtworkProvider.songUri(appContext, art.id))
                }
            }
            parentId == AutoIds.TAB_LIBRARY -> listOf(
                folder(AutoIds.LIB_RECENTS, str(R.string.auto_root_recent), str(R.string.auto_root_recent_subtitle), MediaMetadata.MEDIA_TYPE_PLAYLIST, iconUri(R.drawable.ic_auto_recent)),
                folder(AutoIds.LIB_GENRES, str(R.string.auto_library_genres), str(R.string.auto_library_genres_subtitle), MediaMetadata.MEDIA_TYPE_FOLDER_GENRES, iconUri(R.drawable.ic_auto_genre)),
                folder(AutoIds.LIB_TRACKS, str(R.string.auto_library_tracks), str(R.string.auto_library_tracks_subtitle), MediaMetadata.MEDIA_TYPE_PLAYLIST, iconUri(R.drawable.ic_auto_library)),
            )
            parentId == AutoIds.LIB_GENRES -> {
                val c = index()
                c.index.genres("", sortFor(AudioTab.GENRES), false).items.take(MAX_ITEMS).map { g ->
                    folder("${AutoIds.GENRE}${g.name}", g.name, tracksText(g.songs.size), MediaMetadata.MEDIA_TYPE_GENRE, iconUri(R.drawable.ic_auto_genre))
                }
            }
            isSongContainer(parentId) -> contextSongs(parentId)?.let { songs ->
                listOf(playAllItem(parentId)) + songs.take(MAX_ITEMS).map { songItem(it, parentId) }
            }
            else -> null
        }
        log.i("Navigation", "enfants de « $parentId » : ${result?.size ?: "identifiant inconnu"} élément(s) en ${System.currentTimeMillis() - t0} ms")
        return result
    }

    private suspend fun playlistFolders(): List<MediaItem> =
        playlistRepository.observePlaylistSummaries().first().map { p ->
            // « Favoris » est une playlist système dont le nom est traduit ; les autres gardent le nom choisi par l'utilisateur.
            val name = if (p.name == FavoritesPlaylistManager.FAVORITES_PLAYLIST_NAME) str(R.string.favorites_playlist_name) else p.name
            folder("${AutoIds.PLAYLIST}${p.id}", name, tracksText(p.songCount), MediaMetadata.MEDIA_TYPE_PLAYLIST,
                if (p.songCount > 0) AutoArtworkProvider.playlistUri(appContext, p.id) else iconUri(R.drawable.ic_auto_playlist))
        }

    private fun isSongContainer(id: String) =
        id.startsWith(AutoIds.PLAYLIST) || id.startsWith(AutoIds.ARTIST) || id.startsWith(AutoIds.ALBUM) ||
                id.startsWith(AutoIds.GENRE) || id == AutoIds.LIB_RECENTS || id == AutoIds.LIB_TRACKS

    /** Pistes d'un conteneur, dans l'ordre où l'application les présente. null = conteneur inconnu. */
    private suspend fun contextSongs(containerId: String): List<Song>? = when {
        containerId.startsWith(AutoIds.PLAYLIST) ->
            containerId.removePrefix(AutoIds.PLAYLIST).toLongOrNull()?.let { playlistRepository.getSongsForPlaylist(it).filter { s -> !s.isMissing } }
        containerId.startsWith(AutoIds.ARTIST) -> {
            val name = containerId.removePrefix(AutoIds.ARTIST)
            index().index.artists("", AudioSort(), false).items.firstOrNull { it.name == name }?.songs
                ?.sortedWith(compareBy({ it.album }, { it.discNumber }, { it.trackNumber }, { it.displayTitle }))
        }
        containerId.startsWith(AutoIds.ALBUM) -> {
            val parts = containerId.removePrefix(AutoIds.ALBUM).split(AutoIds.SEP, limit = 2)
            index().index.albums("", AudioSort(), false).items.firstOrNull { it.name == parts[0] && it.artist == parts.getOrElse(1) { "" } }?.songs
                ?.sortedWith(compareBy({ it.discNumber }, { it.trackNumber }, { it.displayTitle }))
        }
        containerId.startsWith(AutoIds.GENRE) -> {
            val name = containerId.removePrefix(AutoIds.GENRE)
            index().index.genres("", AudioSort(), false).items.firstOrNull { it.name == name }?.songs
        }
        containerId == AutoIds.LIB_RECENTS -> playHistoryRepository.getRecentSongs(RECENTS).filter { !it.isMissing }
        containerId == AutoIds.LIB_TRACKS -> index().index.tracks("", sortFor(AudioTab.TRACKS), false).songs
        else -> null
    }

    /** Dernier morceau écouté : le courant du service, sinon le plus récent de l'historique. */
    suspend fun recentSong(): Song? =
        FostivaMediaService.instance?.queueManager?.currentSong ?: playHistoryRepository.getRecentSongs(1).firstOrNull()

    // ── Élément isolé ───────────────────────────────────────────────────────────────────────────────────────────────

    suspend fun item(mediaId: String): MediaItem? {
        val sep = mediaId.lastIndexOf(AutoIds.SONG_SEP)
        if (sep > 0) {
            val tail = mediaId.substring(sep + 1)
            val parent = mediaId.substring(0, sep)
            if (tail == AutoIds.ALL) return playAllItem(parent)
            val id = tail.toLongOrNull() ?: return null
            val song = songRepository.getAllSongsByIdMap()[id] ?: return null
            return songItem(song, parent)
        }
        if (mediaId == AutoIds.ROOT) return rootItem()
        if (mediaId == AutoIds.RECENT_ROOT) return recentRootItem()
        // Dossiers : on retrouve l'élément dans la liste de son parent logique.
        return when {
            mediaId.startsWith("tab:") || mediaId.startsWith("lib:") -> children(AutoIds.ROOT)?.firstOrNull { it.mediaId == mediaId }
                ?: children(AutoIds.TAB_LIBRARY)?.firstOrNull { it.mediaId == mediaId }
            mediaId.startsWith(AutoIds.PLAYLIST) -> playlistFolders().firstOrNull { it.mediaId == mediaId }
            else -> null
        }
    }

    // ── Lecture ─────────────────────────────────────────────────────────────────────────────────────────────────────

    /** Résout « <conteneur>#<piste> » / « <conteneur>#all » en liste + position de départ. */
    suspend fun resolvePlay(mediaId: String): AutoPlayRequest? {
        val sep = mediaId.lastIndexOf(AutoIds.SONG_SEP)
        if (sep <= 0) return null
        val parent = mediaId.substring(0, sep)
        val tail = mediaId.substring(sep + 1)
        val songs = contextSongs(parent)?.takeIf { it.isNotEmpty() }
        val curated = parent.startsWith(AutoIds.PLAYLIST)
        if (tail == AutoIds.ALL) return songs?.let { AutoPlayRequest(it, 0, parent, curated) }
        val id = tail.toLongOrNull() ?: return null
        if (songs != null) {
            val idx = songs.indexOfFirst { it.id == id }
            if (idx >= 0) return AutoPlayRequest(songs, idx, parent, curated)
        }
        val single = songRepository.getAllSongsByIdMap()[id] ?: return null
        return AutoPlayRequest(listOf(single), 0, parent, false)
    }

    // ── Recherche (voix « Hey Google, mets … sur Fostiva » et champ de recherche de la voiture) ────────────────────

    suspend fun searchSongs(query: String): List<Song> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return index().index.tracks(q, AudioSort(), byRelevance = true).songs.take(MAX_SEARCH)
    }

    suspend fun searchItems(query: String): List<MediaItem> = searchSongs(query).map { songItem(it, SEARCH) }

    companion object {
        const val SEARCH = "search"
        private const val MAX_ITEMS = 500
        private const val MAX_SEARCH = 50
        private const val RECENTS = 30
        private const val CACHE_MS = 20_000L
    }
}