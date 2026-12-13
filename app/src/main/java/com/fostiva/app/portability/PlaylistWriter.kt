package com.fostiva.app.portability

import com.fostiva.app.data.dao.PlaylistDao
import com.fostiva.app.data.dao.PlaylistSummary
import com.fostiva.app.data.entity.PlaylistEntity
import com.fostiva.app.share.data.LocalSongIndex
import com.fostiva.app.share.data.ReceivedItem
import com.fostiva.app.share.data.ShareSongDao
import com.fostiva.app.share.protocol.ManifestEntry
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Création d'une playlist à partir d'une liste d'identifiants de titres LOCAUX.
 *
 * Point unique utilisé par tous les chemins d'import : fichier M3U/PLS/XSPF, pack ZIP, dossier, et playlist
 * reçue par le partage téléphone à téléphone ([createFromShare]). Garantit les mêmes règles partout :
 * nom rendu unique (« Nom (2) »), titres dans l'ordre, et aucune playlist vide ou à moitié remplie laissée en base.
 */
@Singleton
class PlaylistWriter @Inject constructor(
    private val playlistDao: PlaylistDao,
    private val shareDao: ShareSongDao,
    private val log: PlaylistPortLog,
) {
    /** Crée la playlist (nom rendu unique) et y ajoute les titres dans l'ordre. Renvoie (id, nom final). */
    suspend fun create(name: String, songIds: List<Long>): Pair<Long, String> {
        val finalName = uniqueName(name)
        val id = playlistDao.insertPlaylist(PlaylistEntity(name = finalName))
        try {
            playlistDao.appendSongsToPlaylist(id, songIds)
        } catch (e: Exception) {
            runCatching { playlistDao.deletePlaylist(id) }
            log.e("PLAYLIST", "ajout des titres impossible, playlist id=$id supprimée", e)
            throw e
        }
        log.i("PLAYLIST", "créée : « $finalName » id=$id avec ${songIds.size} titre(s)${if (finalName != name) " (nom déjà pris : « $name »)" else ""}")
        return id to finalName
    }

    /**
     * Fin d'une réception Fostiva qui portait un nom de playlist : reconstitue la playlist dans l'ordre de
     * l'émetteur. Pour chaque entrée : le fichier tout juste reçu s'il existe, sinon la version locale déjà
     * présente (identique ou « même titre »). Ne lève jamais d'exception : un échec ici ne doit pas faire
     * échouer un transfert réussi. Renvoie le nom final, ou null si rien n'a pu être créé.
     */
    suspend fun createFromShare(
        name: String,
        entries: List<ManifestEntry>,
        localIds: Map<Int, Long>,
        received: List<ReceivedItem>,
    ): String? {
        log.begin("Playlist reçue par partage Fostiva")
        return try {
            val receivedIds = HashMap<Int, Long>()
            received.forEach { r -> shareDao.idByPath(r.path)?.let { receivedIds[r.header.index] = it } }

            val keys = LocalSongIndex(shareDao.getSongKeys())
            val ordered = LinkedHashSet<Long>()
            entries.forEach { e ->
                val id = receivedIds[e.index] ?: localIds[e.index] ?: keys.find(e.title, e.artist, e.durationMs)?.id
                if (id != null) ordered.add(id) else log.w("SHARE", "entrée #${e.index} '${e.title}' introuvable localement : absente de la playlist")
            }
            log.i("SHARE", "playlist « $name » : ${ordered.size} titre(s) retrouvés sur ${entries.size} (reçus=${receivedIds.size}, déjà présents=${localIds.size})")
            if (ordered.isEmpty()) null else create(name.trim().ifEmpty { "Playlist reçue" }, ordered.toList()).second
        } catch (e: Exception) {
            log.e("SHARE", "création de la playlist reçue impossible", e)
            null
        }
    }

    /** Bilan d'une mise à jour d'une playlist existante. */
    class UpdateResult(val added: Int, val alreadyThere: Int, val removed: Int, val total: Int)

    /**
     * Playlist locale portant le même nom que [name] au sens de [PlaylistNameMatcher.key] (casse, accents, ponctuation, « (2) » ignorés).
     * Plusieurs candidates : celle au nom identique (casse ignorée), sinon la plus ancienne (id le plus petit). null si aucune.
     */
    suspend fun findExisting(name: String): PlaylistSummary? {
        val key = PlaylistNameMatcher.key(name)
        if (key.isEmpty()) return null
        val candidates = playlistDao.getAllPlaylistSummaries().filter { PlaylistNameMatcher.key(it.name) == key }
        if (candidates.size > 1) log.i("PLAYLIST", "${candidates.size} playlists locales correspondent à « $name » : ${candidates.joinToString { "« ${it.name} » id=${it.id}" }}")
        return candidates.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } ?: candidates.minByOrNull { it.id }
    }

    /** Identifiants des titres d'une playlist, dans son ordre. */
    suspend fun songIdsOf(playlistId: Long): List<Long> = playlistDao.getOrderedSongIds(playlistId)

    /**
     * Met à jour la playlist existante [playlistId] avec [songIds] (ordre de la source).
     * [replace] = false : ajoute les titres manquants à la fin, ne retire rien. [replace] = true : contenu remplacé (même titres, même ordre).
     */
    suspend fun updateExisting(playlistId: Long, songIds: List<Long>, replace: Boolean): UpdateResult {
        val before = playlistDao.getOrderedSongIds(playlistId)
        val beforeSet = before.toHashSet()
        val wanted = songIds.distinct()
        val result = if (replace) {
            playlistDao.replaceSongs(playlistId, wanted)
            val added = wanted.count { it !in beforeSet }
            val wantedSet = wanted.toHashSet()
            UpdateResult(added, wanted.size - added, before.count { it !in wantedSet }, wanted.size)
        } else {
            val toAdd = wanted.filter { it !in beforeSet }
            if (toAdd.isNotEmpty()) playlistDao.appendSongsToPlaylist(playlistId, toAdd)
            UpdateResult(toAdd.size, wanted.size - toAdd.size, 0, before.size + toAdd.size)
        }
        log.i(
            "PLAYLIST",
            "mise à jour id=$playlistId (${if (replace) "REMPLACER" else "AJOUTER les manquants"}) : avant=${before.size} titre(s), " +
                    "source=${wanted.size}, ajoutés=${result.added}, déjà présents=${result.alreadyThere}, retirés=${result.removed}, après=${result.total}",
        )
        return result
    }

    private suspend fun uniqueName(base: String): String {
        val existing = playlistDao.getAllPlaylistSummaries().map { it.name.lowercase() }.toSet()
        if (base.lowercase() !in existing) return base
        var n = 2
        while ("$base ($n)".lowercase() in existing) n++
        return "$base ($n)"
    }
}