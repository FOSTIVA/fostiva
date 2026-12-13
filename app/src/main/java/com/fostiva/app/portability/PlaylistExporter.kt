package com.fostiva.app.portability

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.fostiva.app.R
import com.fostiva.app.data.dao.PlaylistDao
import com.fostiva.app.data.entity.SongEntity
import com.fostiva.app.i18n.UiText
import com.fostiva.app.portability.PlaylistPackFormat.PackManifest
import com.fostiva.app.portability.PlaylistPackFormat.PackTrack
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.data.FeaturesExporter
import com.fostiva.app.share.data.SongFileAccess
import com.fostiva.app.share.data.SongHashStore
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.protocol.ManifestEntry
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Export d'une playlist : liste seule (M3U8 par défaut, XSPF ou PLS), ou pack ZIP autonome
 * (voir [PlaylistPackFormat]).
 *
 * Réutilise ce qui existe déjà :
 *  - [PlaylistDao.getSongsForPlaylist] : pistes dans l'ordre de la playlist (les fichiers manquants sont exclus) ;
 *  - [SongHashStore] : SHA-256 par titre, calculé à la demande puis mis en cache dans `songs.file_hash` ;
 *  - [SongFileAccess] : lecture du fichier audio (URI MediaStore d'abord, chemin ensuite) ;
 *  - [FeaturesExporter] : analyses IA du titre (même format que le partage téléphone à téléphone).
 *
 * L'écriture se fait en flux vers un [OutputStream] fourni par l'appelant : soit le document choisi par
 * l'utilisateur (sélecteur Android), soit un fichier temporaire du cache pour la feuille de partage — aucune
 * copie intermédiaire du pack n'est nécessaire dans le premier cas.
 */
@Singleton
class PlaylistExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playlistDao: PlaylistDao,
    private val hashStore: SongHashStore,
    private val fileAccess: SongFileAccess,
    private val featuresExporter: FeaturesExporter,
    private val log: PlaylistPortLog,
) {
    /** [skipped] = titres exclus (fichier illisible au moment du calcul de l'empreinte). */
    class Result(val tracks: Int, val bytes: Long, val skipped: Int)

    // ── Liste seule (M3U8 / XSPF / PLS) ───────────────────────────────────────

    suspend fun exportList(playlistId: Long, name: String, kind: PlaylistTextCodec.Kind, out: OutputStream): Result =
        withContext(Dispatchers.IO) {
            log.section("Export $kind")
            val songs = loadSongs(playlistId)
            val items = songs.map { song ->
                M3uCodec.Item(
                    path = M3uCodec.relativePath(song.filePath),
                    title = displayTitle(song),
                    artist = M3uCodec.cleanTag(song.artist),
                    album = M3uCodec.cleanTag(song.album),
                    durationSecs = secs(song.durationMs),
                )
            }
            val bytes = PlaylistTextCodec.build(kind, name, items).toByteArray(Charsets.UTF_8)
            out.use { it.write(bytes) }
            log.i("LIST", "'$name' : $kind, ${items.size} titre(s), ${bytes.size} octet(s) écrits (UTF-8, chemins relatifs au stockage)")
            Result(items.size, bytes.size.toLong(), 0)
        }

    // ── Pack ZIP ──────────────────────────────────────────────────────────────

    suspend fun exportPack(
        playlistId: Long,
        name: String,
        out: OutputStream,
        onProgress: (PortProgress) -> Unit,
    ): Result = withContext(Dispatchers.IO) {
        val songs = loadSongs(playlistId)

        // 1. Empreintes SHA-256 (cache en base : seuls les titres jamais partagés sont lus en entier).
        log.section("Empreintes SHA-256")
        val usable = ArrayList<SongEntity>(songs.size)
        val hashes = HashMap<Long, String>(songs.size)
        var skipped = 0
        songs.forEachIndexed { i, song ->
            ensureActive()
            onProgress(PortProgress(UiText.res(R.string.port_progress_hashing), i, songs.size))
            val hash = try {
                hashStore.ensureHash(song)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.w("HASH", "titre exclu id=${song.id} '${song.title}' : ${e.message}")
                null
            }
            if (hash == null) {
                skipped++
            } else {
                usable += song
                hashes[song.id] = hash
            }
        }
        if (usable.isEmpty()) {
            throw ShareException(
                UiText.res(R.string.port_err_nothing_readable),
                "0 titre exploitable sur ${songs.size} (voir lignes HASH ci-dessus)",
            )
        }

        // 2. Manifeste.
        val width = maxOf(3, usable.size.toString().length)
        val tracks = usable.mapIndexed { k, song ->
            val ext = File(song.filePath).extension.lowercase().ifBlank { song.format.lowercase().ifBlank { "mp3" } }
            val entry = ManifestEntry(
                index = k,
                title = displayTitle(song),
                artist = M3uCodec.cleanTag(song.artist),
                album = M3uCodec.cleanTag(song.album),
                sizeBytes = song.fileSizeBytes,
                durationMs = song.durationMs,
                sha256 = hashes.getValue(song.id),
                ext = ext,
            )
            PackTrack(
                entry = entry,
                file = PlaylistPackFormat.trackFileName(k + 1, entry.artist, entry.title, ext, width),
                analysisFile = PlaylistPackFormat.analysisFileName(k + 1, width),
            )
        }
        val manifest = PackManifest(name, System.currentTimeMillis(), tracks)
        log.i("PACK", "'$name' : ${tracks.size} titre(s), ${tracks.sumOf { it.entry.sizeBytes }} octet(s) annoncés, $skipped exclu(s)")

        // 3. Écriture de l'archive (manifeste et M3U d'abord, puis analyse + audio de chaque titre).
        log.section("Écriture du ZIP")
        var audioBytes = 0L
        var analysesWritten = 0
        ZipOutputStream(BufferedOutputStream(out, 64 * 1024)).use { zip ->
            zip.setLevel(Deflater.DEFAULT_COMPRESSION)
            putText(zip, PlaylistPackFormat.MANIFEST_NAME, PlaylistPackFormat.manifestJson(manifest))
            putText(
                zip,
                PlaylistPackFormat.M3U_NAME,
                M3uCodec.build(
                    name,
                    tracks.map { t ->
                        M3uCodec.Item(
                            path = t.file,
                            title = t.entry.title,
                            artist = t.entry.artist,
                            album = t.entry.album,
                            durationSecs = secs(t.entry.durationMs),
                        )
                    },
                ),
            )
            tracks.forEachIndexed { k, track ->
                ensureActive()
                onProgress(PortProgress(UiText.res(R.string.port_progress_adding), k, tracks.size))
                val song = usable[k]

                val analysis = featuresExporter.export(song.id)
                if (analysis.featuresJson != null || analysis.djJson != null) {
                    val json = JSONObject()
                    analysis.featuresJson?.let { json.put("f", it) }
                    analysis.djJson?.let { json.put("j", it) }
                    zip.setLevel(Deflater.DEFAULT_COMPRESSION)
                    putText(zip, track.analysisFile, json.toString())
                    analysesWritten++
                }

                zip.setLevel(Deflater.NO_COMPRESSION) // audio déjà compressé : inutile de perdre du temps
                zip.putNextEntry(ZipEntry(track.file))
                val copied = fileAccess.open(song).use { copy(it, zip) }
                zip.closeEntry()
                audioBytes += copied
                if (copied != track.entry.sizeBytes) {
                    log.w("PACK", "taille copiée ${copied}o ≠ taille en base ${track.entry.sizeBytes}o pour '${track.entry.title}' (fichier modifié depuis le dernier scan ?)")
                }
                log.i("PACK", "${k + 1}/${tracks.size} '${track.entry.title}' → ${track.file} (${copied}o)")
            }
            onProgress(PortProgress(UiText.res(R.string.port_progress_finalizing), tracks.size, tracks.size))
        }
        log.i("PACK", "archive terminée : ${tracks.size} titre(s), $audioBytes octet(s) audio, $analysesWritten analyse(s) IA incluse(s)")
        Result(tracks.size, audioBytes, skipped)
    }

    /** Taille cumulée des fichiers audio de la playlist : sert à vérifier l'espace libre avant un export vers le cache. */
    suspend fun estimateBytes(playlistId: Long): Long = withContext(Dispatchers.IO) {
        playlistDao.getSongsForPlaylist(playlistId).sumOf { it.fileSizeBytes }
    }

    // ── Fichier temporaire + feuille de partage ───────────────────────────────

    /** Dossier du cache réservé aux exports à partager (déjà couvert par `cache-path` de file_provider_paths.xml). */
    private fun shareDir(): File = File(context.cacheDir, SHARE_SUBDIR).apply { mkdirs() }

    /** Supprime les exports précédents : un pack peut peser plusieurs centaines de Mo. */
    fun clearShareDir() {
        val removed = shareDir().listFiles()?.count { it.delete() } ?: 0
        if (removed > 0) log.i("CACHE", "$removed ancien(s) export(s) supprimé(s) du cache")
    }

    fun newShareFile(fileName: String): File {
        clearShareDir()
        return File(shareDir(), fileName)
    }

    fun hasCacheSpaceFor(bytes: Long): Boolean =
        context.cacheDir.usableSpace > bytes + ShareConfig.FREE_SPACE_MARGIN_BYTES

    fun shareIntent(file: File, mime: String, subject: String): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    // ── Interne ───────────────────────────────────────────────────────────────

    private suspend fun loadSongs(playlistId: Long): List<SongEntity> {
        val songs = playlistDao.getSongsForPlaylist(playlistId)
        val total = playlistDao.getSongCount(playlistId)
        log.i("LOAD", "playlist id=$playlistId : ${songs.size} titre(s) exportable(s) sur $total")
        if (total > songs.size) log.w("LOAD", "${total - songs.size} titre(s) ignoré(s) : fichier marqué manquant")
        if (songs.isEmpty()) {
            throw ShareException(UiText.res(R.string.port_err_nothing_exportable), "0 titre exportable (id=$playlistId)")
        }
        return songs
    }

    private fun displayTitle(song: SongEntity): String =
        song.title.trim().ifEmpty { M3uCodec.stem(M3uCodec.baseName(song.filePath)) }

    private fun secs(durationMs: Long): Int =
        if (durationMs > 0) (durationMs / 1000).toInt() else M3uCodec.UNKNOWN_DURATION

    private fun putText(zip: ZipOutputStream, name: String, text: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(text.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    /** Copie en vérifiant l'annulation à chaque paquet (un fichier FLAC peut peser 50 Mo). */
    private suspend fun copy(input: InputStream, out: OutputStream): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            total += n
        }
        return total
    }

    private companion object {
        const val SHARE_SUBDIR = "portability"
    }
}