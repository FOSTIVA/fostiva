package com.fostiva.app.share.data

import com.fostiva.app.data.entity.SongEntity
import com.fostiva.app.share.log.ShareLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * Hash SHA-256 par titre, calculé À LA DEMANDE puis mis en cache dans songs.file_hash.
 * Le scan réécrit la ligne (hash remis à null) si le fichier a changé : le cache ne peut donc pas périmer.
 */
@Singleton
class SongHashStore @Inject constructor(
    private val dao: ShareSongDao,
    private val access: SongFileAccess,
    private val log: ShareLog,
) {
    suspend fun ensureHash(song: SongEntity): String {
        song.fileHash?.takeIf { it.length == 64 }?.let { return it }
        val start = System.currentTimeMillis()
        val hash = withContext(Dispatchers.IO) { access.sha256(song) }
        dao.setHash(song.id, hash)
        log.i("HASH", "calculé id=${song.id} '${song.title}' ${song.fileSizeBytes}o en ${System.currentTimeMillis() - start}ms")
        return hash
    }

    suspend fun ensureAll(songs: List<SongEntity>, onProgress: (done: Int, total: Int) -> Unit): Map<Long, String> {
        val result = HashMap<Long, String>(songs.size)
        songs.forEachIndexed { i, song ->
            coroutineContext.ensureActive()
            result[song.id] = ensureHash(song)
            onProgress(i + 1, songs.size)
        }
        return result
    }
}