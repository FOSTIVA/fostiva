package com.fostiva.app.metadata

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import dagger.hilt.android.qualifiers.ApplicationContext
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jaudiotagger.tag.TagOptionSingleton
import org.jaudiotagger.tag.images.ArtworkFactory
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Écriture des tags audio (JAudioTagger) sur une copie de travail.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER
 * ════════════════════════════════════════════════════════════════════
 * Pourquoi une copie de travail ? Sur Android 10+ (stockage cloisonné) l'app n'accède pas aux fichiers
 * audio par chemin en écriture : on passe par l'URI MediaStore (autorisation donnée par
 * MediaStore.createWriteRequest, voir [SongMetadataManager]). JAudioTagger, lui, ne sait travailler que
 * sur un [File]. Déroulement, pour UN fichier :
 *  1. copie de SAUVEGARDE de l'original (cache de l'app) ;
 *  2. copie de TRAVAIL, modifiée par JAudioTagger (tags + pochette) ;
 *  3. RELECTURE de la copie de travail : c'est elle — pas ce qu'on avait demandé — qui fait foi pour la
 *     base (si un format normalise une valeur, la base reflète le fichier réel) ;
 *  4. seulement si tout est bon : la copie de travail remplace le contenu du fichier d'origine ;
 *  5. si l'écriture finale échoue en cours de route, l'original est RESTAURÉ depuis la sauvegarde.
 * Un échec avant l'étape 4 ne touche donc jamais au fichier d'origine.
 *
 * Champs écrits avec les [FieldKey] standard de JAudioTagger (qui choisit la bonne étiquette selon le
 * format : TIT2/TPE1/TPE2/TALB/TCON/TYER-TDRC/TRCK/TPOS/TCOM/COMM pour l'ID3, champs Vorbis pour FLAC/OGG,
 * atomes iTunes pour M4A) — compatible avec les autres lecteurs.
 */
@Singleton
class SongTagWriter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: TagsLog,
) {

    /** Valeurs RELUES dans le fichier après écriture. */
    data class Readback(
        val title: String,
        val artist: String,
        val albumArtist: String,
        val album: String,
        val genre: String,
        val year: Int,
        val trackNumber: Int,
        val discNumber: Int,
        val composer: String,
        val comment: String,
        val artworkCount: Int,
    )

    sealed interface Result {
        data class Ok(val readback: Readback, val newSizeBytes: Long, val millis: Long) : Result

        /** [originalTouched] = false : le fichier d'origine n'a jamais été modifié. */
        data class Failed(val reason: String, val originalTouched: Boolean = false, val userReason: UiText = UiText.raw(reason)) : Result
    }

    companion object {
        private const val TAG = "Écriture"
        private const val WORK_DIR = "tag_edit"
        private const val SPACE_MARGIN = 16L * 1024 * 1024
    }

    init {
        // JAudioTagger : pas de javax.imageio sur Android → AndroidArtwork (BitmapFactory) ; logs java.util.logging coupés.
        runCatching { TagOptionSingleton.getInstance().isAndroid = true }
        runCatching { java.util.logging.Logger.getLogger("org.jaudiotagger").level = java.util.logging.Level.OFF }
    }

    fun write(
        uri: Uri,
        ext: String,
        songId: Long,
        patch: TagPatch,
        artwork: ArtworkAction,
        artworkFile: File?,
    ): Result {
        val t0 = SystemClock.elapsedRealtime()
        val dir = File(context.cacheDir, WORK_DIR).apply { mkdirs() }
        val backup = File(dir, "$songId.orig.$ext")
        val work = File(dir, "$songId.work.$ext")
        var finalWriteStarted = false
        var keepBackup = false   // vrai seulement si la restauration a échoué : la sauvegarde est alors la dernière copie saine

        try {
            // 1. Sauvegarde de l'original
            val size = copyFromUri(uri, backup)
            log.i(TAG, "#$songId sauvegarde de l'original : $size octets (${SystemClock.elapsedRealtime() - t0} ms)")
            if (dir.usableSpace < size + SPACE_MARGIN) {
                return Result.Failed("espace libre insuffisant pour la copie de travail (${dir.usableSpace / 1024} Ko libres, $size octets nécessaires)", userReason = UiText.res(R.string.meta_fail_space))
            }

            // 2. Copie de travail + écriture
            backup.copyTo(work, overwrite = true)
            val audio = AudioFileIO.read(work)
            val tag = audio.tagOrCreateAndSetDefault
            log.i(TAG, "#$songId tag lu : ${tag.javaClass.simpleName} (format=$ext)")
            applyPatch(tag, patch)
            applyArtwork(tag, artwork, artworkFile)
            audio.commit()
            log.i(TAG, "#$songId copie de travail enregistrée par JAudioTagger (${work.length()} octets)")

            // 3. Relecture de vérification
            val rb = readback(work)
            val problem = checkReadback(patch, artwork, rb)
            if (problem != null) {
                return Result.Failed("vérification après écriture : $problem", userReason = UiText.res(R.string.meta_fail_verify))
            }
            logDifferences(songId, patch, rb)

            // 4. Remplacement du fichier d'origine
            finalWriteStarted = true
            val written = copyToUri(work, uri)
            log.i(TAG, "#$songId fichier d'origine remplacé : $written octets écrits (total ${SystemClock.elapsedRealtime() - t0} ms)")
            return Result.Ok(rb, written, SystemClock.elapsedRealtime() - t0)

        } catch (t: Throwable) {
            log.e(TAG, "#$songId échec de l'écriture des tags (écriture finale commencée=$finalWriteStarted)", t)
            if (finalWriteStarted && backup.exists()) {
                // 5. L'original a pu être tronqué : on le restaure.
                return try {
                    copyToUri(backup, uri)
                    log.w(TAG, "#$songId original RESTAURÉ depuis la sauvegarde")
                    Result.Failed("écriture interrompue — fichier d'origine restauré (${t.message ?: t.javaClass.simpleName})", false, UiText.res(R.string.meta_fail_interrupted_restored))
                } catch (r: Throwable) {
                    keepBackup = true
                    log.e(TAG, "#$songId RESTAURATION IMPOSSIBLE — la sauvegarde reste dans ${backup.absolutePath}", r)
                    Result.Failed("écriture interrompue ET restauration impossible (${r.message})", true, UiText.res(R.string.meta_fail_interrupted_not_restored))
                }
            }
            return Result.Failed(t.message ?: t.javaClass.simpleName, false)
        } finally {
            work.delete()
            if (!keepBackup) backup.delete()
        }
    }

    // ── Application des champs ────────────────────────────────────────

    private fun applyPatch(tag: Tag, p: TagPatch) {
        p.title?.let { tag.put(FieldKey.TITLE, it) }
        p.artist?.let { tag.put(FieldKey.ARTIST, it) }
        p.albumArtist?.let { tag.put(FieldKey.ALBUM_ARTIST, it) }
        p.album?.let { tag.put(FieldKey.ALBUM, it) }
        p.genre?.let { tag.put(FieldKey.GENRE, it) }
        p.composer?.let { tag.put(FieldKey.COMPOSER, it) }
        p.comment?.let { tag.put(FieldKey.COMMENT, it) }
        p.year?.let { if (it <= 0) tag.remove(FieldKey.YEAR) else tag.put(FieldKey.YEAR, it.toString()) }
        p.trackNumber?.let { n ->
            val total = tag.safe(FieldKey.TRACK_TOTAL)          // « 3/12 » : on garde le « /12 »
            if (n <= 0) tag.remove(FieldKey.TRACK) else tag.put(FieldKey.TRACK, n.toString())
            if (n > 0 && total.isNotBlank()) runCatching { tag.setField(FieldKey.TRACK_TOTAL, total) }
        }
        p.discNumber?.let { n ->
            val total = tag.safe(FieldKey.DISC_TOTAL)
            if (n <= 0) tag.remove(FieldKey.DISC_NO) else tag.put(FieldKey.DISC_NO, n.toString())
            if (n > 0 && total.isNotBlank()) runCatching { tag.setField(FieldKey.DISC_TOTAL, total) }
        }
    }

    private fun applyArtwork(tag: Tag, action: ArtworkAction, file: File?) {
        when (action) {
            ArtworkAction.KEEP -> Unit
            ArtworkAction.REMOVE -> tag.removeArtwork()
            ArtworkAction.REPLACE -> {
                val f = file ?: throw IOException("fichier de pochette manquant")
                tag.removeArtwork()
                val art = ArtworkFactory.createArtworkFromFile(f)
                art.pictureType = 3 // « Cover (front) »
                tag.setField(art)
            }
        }
    }

    // ── Relecture / vérification ──────────────────────────────────────

    private fun readback(file: File): Readback {
        val tag = AudioFileIO.read(file).tag ?: throw IllegalStateException("aucun tag trouvé après écriture")
        return Readback(
            title = tag.safe(FieldKey.TITLE),
            artist = tag.safe(FieldKey.ARTIST),
            albumArtist = tag.safe(FieldKey.ALBUM_ARTIST),
            album = tag.safe(FieldKey.ALBUM),
            genre = tag.safe(FieldKey.GENRE),
            year = Regex("""\d{4}""").find(tag.safe(FieldKey.YEAR))?.value?.toIntOrNull() ?: 0,
            trackNumber = leadingInt(tag.safe(FieldKey.TRACK)),
            discNumber = leadingInt(tag.safe(FieldKey.DISC_NO)).let { if (it <= 0) 1 else it },
            composer = tag.safe(FieldKey.COMPOSER),
            comment = tag.safe(FieldKey.COMMENT),
            artworkCount = runCatching { tag.artworkList?.size ?: 0 }.getOrDefault(0),
        )
    }

    /** Un champ demandé non vide mais relu vide = l'écriture n'a pas pris : on n'écrase pas l'original. */
    private fun checkReadback(p: TagPatch, art: ArtworkAction, rb: Readback): String? {
        fun miss(name: String, wanted: String?, got: String) =
            if (!wanted.isNullOrBlank() && got.isBlank()) name else null
        val missing = listOfNotNull(
            miss("titre", p.title, rb.title), miss("artiste", p.artist, rb.artist),
            miss("artiste de l'album", p.albumArtist, rb.albumArtist), miss("album", p.album, rb.album),
            miss("genre", p.genre, rb.genre), miss("compositeur", p.composer, rb.composer),
            miss("commentaire", p.comment, rb.comment),
            if ((p.year ?: 0) > 0 && rb.year == 0) "année" else null,
            if ((p.trackNumber ?: 0) > 0 && rb.trackNumber == 0) "n° de piste" else null,
            if (art == ArtworkAction.REPLACE && rb.artworkCount == 0) "pochette" else null,
        )
        if (missing.isNotEmpty()) return "champ(s) non enregistré(s) : ${missing.joinToString(", ")}"
        if (art == ArtworkAction.REMOVE && rb.artworkCount != 0) return "la pochette n'a pas été supprimée"
        return null
    }

    private fun logDifferences(songId: Long, p: TagPatch, rb: Readback) {
        fun cmp(name: String, wanted: String?, got: String) {
            if (wanted != null && wanted != got) log.w(TAG, "#$songId « $name » : demandé='$wanted' mais relu='$got' (le fichier fait foi)")
        }
        cmp("titre", p.title, rb.title); cmp("artiste", p.artist, rb.artist)
        cmp("artiste de l'album", p.albumArtist, rb.albumArtist); cmp("album", p.album, rb.album)
        cmp("genre", p.genre, rb.genre); cmp("compositeur", p.composer, rb.composer)
        cmp("commentaire", p.comment, rb.comment)
        p.year?.let { if (it != rb.year) log.w(TAG, "#$songId « année » : demandé=$it relu=${rb.year}") }
        p.trackNumber?.let { if (it != rb.trackNumber) log.w(TAG, "#$songId « piste » : demandé=$it relu=${rb.trackNumber}") }
        log.i(
            TAG, "#$songId relecture : titre='${rb.title}' artiste='${rb.artist}' albumArtiste='${rb.albumArtist}' " +
                    "album='${rb.album}' genre='${rb.genre}' année=${rb.year} piste=${rb.trackNumber} disque=${rb.discNumber} " +
                    "compositeur='${rb.composer}' commentaire='${rb.comment.take(40)}' pochettes=${rb.artworkCount}",
        )
    }

    // ── Helpers ───────────────────────────────────────────────────────

    private fun leadingInt(s: String): Int = Regex("""^\s*(\d+)""").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    private fun Tag.put(key: FieldKey, value: String) {
        if (value.isBlank()) remove(key) else setField(key, value)
    }

    private fun Tag.remove(key: FieldKey) {
        try { deleteField(key) } catch (_: Exception) { /* champ absent : rien à supprimer */ }
    }

    private fun Tag.removeArtwork() {
        try { deleteArtworkField() } catch (_: Exception) { /* pas de pochette */ }
    }

    private fun Tag.safe(key: FieldKey): String =
        try { getFirst(key)?.trim() ?: "" } catch (_: Exception) { "" }

    private fun copyFromUri(uri: Uri, dest: File): Long =
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out -> input.copyTo(out) }
        } ?: throw IOException("lecture impossible : openInputStream a renvoyé null pour $uri")

    private fun copyToUri(src: File, uri: Uri): Long =
        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            src.inputStream().use { input -> input.copyTo(out) }
        } ?: throw IOException("écriture impossible : openOutputStream a renvoyé null pour $uri")
}