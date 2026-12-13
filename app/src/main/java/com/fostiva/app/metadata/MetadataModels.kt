package com.fostiva.app.metadata

import android.os.Build
import android.os.Environment
import com.fostiva.app.data.model.Song

/**
 * Fostiva — Modèles et règles communes de la modification des métadonnées.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER
 * ════════════════════════════════════════════════════════════════════
 * Principe directeur : la base Fostiva et le fichier réel doivent TOUJOURS dire la même chose.
 * Une modification n'est donc jamais « simulée » en base : elle est d'abord écrite dans le
 * fichier, puis la base reprend ce qui a été RELU dans le fichier.
 */

/** Ce qu'on fait de la pochette embarquée. */
enum class ArtworkAction { KEEP, REPLACE, REMOVE }

/** Déplacement du fichier : aucun / dossier choisi / « Music/Artiste/Album » calculé pour chaque piste. */
enum class MoveMode { NONE, FIXED, ARTIST_ALBUM }

/**
 * Champs à modifier. `null` = ne pas toucher ; pour les textes, "" = effacer le champ ; pour les
 * nombres, 0 = effacer le champ.
 */
data class TagPatch(
    val title: String? = null,
    val artist: String? = null,
    val albumArtist: String? = null,
    val album: String? = null,
    val genre: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val composer: String? = null,
    val comment: String? = null,
) {
    fun isEmpty(): Boolean = title == null && artist == null && albumArtist == null && album == null &&
            genre == null && year == null && trackNumber == null && discNumber == null &&
            composer == null && comment == null

    /** Résumé lisible pour les logs. */
    fun describe(): String = buildList {
        title?.let { add("titre='$it'") }
        artist?.let { add("artiste='$it'") }
        albumArtist?.let { add("artisteAlbum='$it'") }
        album?.let { add("album='$it'") }
        genre?.let { add("genre='$it'") }
        year?.let { add("année=$it") }
        trackNumber?.let { add("piste=$it") }
        discNumber?.let { add("disque=$it") }
        composer?.let { add("compositeur='$it'") }
        comment?.let { add("commentaire='${it.take(60)}'") }
    }.ifEmpty { listOf("(aucun champ)") }.joinToString(", ")
}

/** Destination du fichier. [baseDir] ∈ [TagSupport.moveBaseDirs] ; [subPath] = sous-dossiers libres. */
data class MoveSpec(
    val mode: MoveMode = MoveMode.NONE,
    val baseDir: String = "Music",
    val subPath: String = "",
)

/**
 * Une demande d'édition complète. Sérialisée en JSON (Gson) pour la file d'attente du morceau en cours
 * de lecture — ne contient donc que des types simples.
 */
data class EditRequest(
    val songIds: List<Long>,
    val patch: TagPatch = TagPatch(),
    val artwork: ArtworkAction = ArtworkAction.KEEP,
    /** Chemin d'un JPEG déjà préparé (voir [SongMetadataManager.importArtwork]). */
    val artworkFile: String? = null,
    /** Nouveau nom de fichier SANS extension (mode une seule piste). null = inchangé. */
    val renameTo: String? = null,
    val move: MoveSpec = MoveSpec(),
) {
    val hasTagWork: Boolean get() = !patch.isEmpty() || artwork != ArtworkAction.KEEP
    val hasFileWork: Boolean get() = renameTo != null || move.mode != MoveMode.NONE

    fun describe(): String =
        "pistes=${songIds.size} | tags: ${patch.describe()} | pochette=$artwork | " +
                "renommer=${renameTo ?: "non"} | déplacer=${move.mode}" +
                if (move.mode == MoveMode.FIXED) "(${move.baseDir}/${move.subPath})" else ""
}

/** Règles de compatibilité et utilitaires de chemin / nom de fichier. */
object TagSupport {

    /**
     * Formats dont l'écriture des tags est fiable avec JAudioTagger. Les autres (opus, wav, wma, ape, dsf,
     * aac brut…) sont REFUSÉS : mieux vaut ne rien modifier que créer une divergence fichier ↔ base.
     */
    val EDITABLE_EXTENSIONS: Set<String> = setOf("mp3", "flac", "ogg", "m4a")

    const val EDITABLE_LABEL = "MP3, FLAC, OGG, M4A"

    /** Dossiers racine autorisés par MediaStore pour un fichier audio (Recordings : Android 12+). */
    val moveBaseDirs: List<String>
        get() = buildList {
            add("Music"); add("Podcasts"); add("Audiobooks")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add("Recordings")
        }

    /** Android 11 (API 30) minimum : MediaStore.createWriteRequest. Même logique que le partage Fostiva (API 29). */
    fun isDeviceSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun extensionOf(song: Song): String = song.filePath.substringAfterLast('.', "").lowercase()

    fun isEditable(song: Song): Boolean = !song.isMissing && extensionOf(song) in EDITABLE_EXTENSIONS

    /** Nom de fichier valide : sans caractères interdits, sans extension, 120 caractères max. */
    fun sanitizeFileName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
            .trim()
            .take(120)

    /** Un nom de dossier (artiste, album, sous-dossier) ; "" si rien d'exploitable. */
    fun sanitizeFolder(name: String): String = sanitizeFileName(name)

    /** "Rock / ../ Live" → "Rock/Live" : segments nettoyés, vides et ".." supprimés. */
    fun normalizeSubPath(sub: String): String =
        sub.split('/', '\\').map { sanitizeFolder(it) }.filter { it.isNotEmpty() && it != "." && it != ".." }.joinToString("/")

    /** Dossier relatif du fichier, au format MediaStore ("Music/Rock/"), "" si indéterminable. */
    fun relativeDirOf(filePath: String): String {
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStorageDirectory().absolutePath + "/"
        val rel = if (filePath.startsWith(root)) {
            filePath.removePrefix(root)
        } else {
            Regex("^/storage/[^/]+/(.*)$").find(filePath)?.groupValues?.get(1) ?: return ""
        }
        val dir = rel.substringBeforeLast('/', "")
        return if (dir.isEmpty()) "" else "$dir/"
    }

    /** "Music" + "Rock/Live" → "Music/Rock/Live/". */
    fun buildRelativePath(baseDir: String, subPath: String): String {
        val sub = normalizeSubPath(subPath)
        return if (sub.isEmpty()) "$baseDir/" else "$baseDir/$sub/"
    }
}