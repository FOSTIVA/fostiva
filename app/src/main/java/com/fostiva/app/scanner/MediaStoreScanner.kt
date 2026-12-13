package com.fostiva.app.scanner

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import com.fostiva.app.data.model.Song
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Scanner : MediaStore
 *
 * CORRECTION enrichWithMetadataRetriever — SecurityException Android 10+ :
 *
 *   L'ancienne version utilisait :
 *     retriever.setDataSource(song.filePath)   ← chemin absolu
 *
 *   Sur Android 10+ (Scoped Storage), les chemins absolus vers le stockage
 *   externe sont inaccessibles directement → SecurityException dans
 *   MediaMetadataRetriever → le sampleRate reste 0, et surtout l'artwork
 *   ne peut pas être extrait depuis le fichier → NullPointerException
 *   silencieux → artworkPath = null pour toutes les chansons.
 *
 *   CORRECTION :
 *     retriever.setDataSource(context, Uri.parse(song.mediaStoreUri))
 *   → Utilise le ContentResolver avec la permission READ_MEDIA_AUDIO déjà
 *     accordée. Fonctionne sur toutes les versions Android (26+).
 *
 * CORRECTION extraction artwork — ID=0 race condition :
 *   ArtworkExtractor était appelé depuis ScanDiffEngine avec song.id=0
 *   (avant l'insert Room). Fix dans ScanDiffEngine (fichier séparé).
 *   Ici, enrichWithMetadataRetriever ne fait plus d'extraction artwork —
 *   c'est ArtworkExtractor.extractAndCache() qui s'en charge APRÈS l'insert.
 */
@Singleton
class MediaStoreScanner @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    companion object {
        /**
         * Formats que le moteur de lecture (Media3 / ExoPlayer) sait réellement décoder — SOURCE UNIQUE :
         *  - le scan ne retient QUE ces extensions (aucun fichier illisible n'entre dans la bibliothèque) ;
         *  - la page Préférences › Bibliothèque affiche exactement cette liste comme « formats pris en charge ».
         * WMA, APE, DSF et DFF ne figurent pas dans les conteneurs gérés par ExoPlayer : ils sont donc ignorés.
         * Le scan explore TOUT le stockage, aucun dossier n'est à inclure.
         */
        val SUPPORTED_EXTENSIONS = linkedSetOf(
            "mp3", "flac", "aac", "m4a", "ogg", "opus", "wav", "mp4", "3gp", "mka",
        )
    }

    private val PROJECTION = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.DATA,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.ALBUM,
        MediaStore.Audio.Media.ALBUM_ARTIST,
        MediaStore.Audio.Media.GENRE,
        MediaStore.Audio.Media.DURATION,
        MediaStore.Audio.Media.TRACK,
        MediaStore.Audio.Media.YEAR,
        MediaStore.Audio.Media.SIZE,
        MediaStore.Audio.Media.DATE_ADDED,
        MediaStore.Audio.Media.DATE_MODIFIED,
        MediaStore.Audio.Media.MIME_TYPE,
        MediaStore.Audio.Media.BITRATE,
    )

    /**
     * @param minDurationMs durée minimale d'un morceau (Préférences › Bibliothèque › Durée minimale ;
     *        30 s par défaut). Appliquée directement dans la requête MediaStore.
     */
    suspend fun scanAll(minDurationMs: Long): List<Song> = withContext(Dispatchers.IO) {
        val songs = mutableListOf<Song>()

        val cursor = context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            PROJECTION,
            "${MediaStore.Audio.Media.DURATION} >= ?",
            arrayOf(minDurationMs.toString()),
            "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
        ) ?: return@withContext emptyList<Song>()

        cursor.use { c ->
            val idxId          = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val idxData        = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val idxTitle       = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val idxArtist      = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val idxAlbum       = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val idxAlbumArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ARTIST)
            val idxGenre       = c.getColumnIndexOrThrow(MediaStore.Audio.Media.GENRE)
            val idxDuration    = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val idxTrack       = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
            val idxYear        = c.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
            val idxSize        = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val idxAdded       = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val idxModified    = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            val idxMime        = c.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            val idxBitrate     = c.getColumnIndexOrThrow(MediaStore.Audio.Media.BITRATE)

            while (c.moveToNext()) {
                val filePath = c.getString(idxData) ?: continue
                val ext = filePath.substringAfterLast('.', "").lowercase()
                if (ext !in SUPPORTED_EXTENSIONS) continue

                val mediaId  = c.getLong(idxId)
                val uri      = "${MediaStore.Audio.Media.EXTERNAL_CONTENT_URI}/$mediaId"
                val rawTrack = c.getInt(idxTrack)
                val trackNumber = rawTrack % 1000
                val discNumber  = if (rawTrack > 1000) rawTrack / 1000 else 1

                val song = Song(
                    mediaStoreUri  = uri,
                    filePath       = filePath,
                    title          = c.getString(idxTitle)?.takeIf { it.isNotBlank() }
                        ?: filePath.substringAfterLast('/'),
                    artist         = sanitize(c.getString(idxArtist)),
                    albumArtist    = sanitize(c.getString(idxAlbumArtist)),
                    album          = sanitize(c.getString(idxAlbum)),
                    genre          = sanitize(c.getString(idxGenre)),
                    durationMs     = c.getLong(idxDuration),
                    trackNumber    = trackNumber,
                    discNumber     = discNumber,
                    year           = c.getInt(idxYear),
                    fileSizeBytes  = c.getLong(idxSize),
                    format         = mimeToFormat(c.getString(idxMime)),
                    bitrate        = c.getInt(idxBitrate) / 1000,
                    addedAt        = c.getLong(idxAdded) * 1000L,
                    lastModifiedAt = c.getLong(idxModified) * 1000L,
                )
                songs.add(song)
            }
        }

        Timber.d("MediaStore scan: ${songs.size} pistes (durée minimale ${minDurationMs / 1000}s)")
        songs
    }

    /**
     * Enrichit une Song avec le sampleRate via MediaMetadataRetriever.
     *
     * CORRECTION : utilise setDataSource(context, Uri) au lieu de setDataSource(filePath).
     *   → Compatible Android 10+ (Scoped Storage).
     *   → Plus de SecurityException silencieuse.
     */
    suspend fun enrichWithMetadataRetriever(song: Song): Song = withContext(Dispatchers.IO) {
        if (song.mediaStoreUri.isBlank()) return@withContext song

        val retriever = MediaMetadataRetriever()
        return@withContext try {
            // CORRECTION : URI content:// via ContentResolver, pas filePath absolu
            retriever.setDataSource(context, Uri.parse(song.mediaStoreUri))

            val sampleRate = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                ?.toIntOrNull() ?: song.sampleRate

            song.copy(sampleRate = sampleRate)

        } catch (e: Exception) {
            Timber.v(e, "MetadataRetriever échoué pour: ${song.mediaStoreUri}")
            song
        } finally {
            retriever.release()
        }
    }

    private fun sanitize(value: String?): String {
        if (value.isNullOrBlank()) return ""
        val lower = value.lowercase()
        if (lower.startsWith("<") || lower == "null" || lower == "unknown") return ""
        return value.trim()
    }

    private fun mimeToFormat(mime: String?): String = when (mime) {
        "audio/mpeg"     -> "mp3"
        "audio/flac"     -> "flac"
        "audio/aac",
        "audio/mp4"      -> "aac"
        "audio/ogg"      -> "ogg"
        "audio/opus"     -> "opus"
        "audio/x-wav",
        "audio/wav"      -> "wav"
        else             -> mime?.removePrefix("audio/") ?: ""
    }
}