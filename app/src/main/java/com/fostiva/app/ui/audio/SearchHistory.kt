package com.fostiva.app.ui.audio

import androidx.compose.runtime.staticCompositionLocalOf
import com.fostiva.app.data.model.Song
import com.fostiva.app.util.AudioLibraryIndex

/**
 * Fostiva — HISTORIQUE DE RECHERCHE de la page Audio (modèle, stockage, résolution, enregistreur).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER
 * ════════════════════════════════════════════════════════════════════
 * Principe : on mémorise les [SearchHistoryCodec.LIMIT] dernières recherches RÉUSSIES, c'est-à-dire ce à quoi
 * elles ont mené (une chanson lancée, un artiste ou un album ouvert, un genre lu…) — pas le texte tapé.
 *
 * Une recherche est RÉUSSIE quand, la barre contenant du texte (même validée : le filtre reste affiché),
 * l'utilisateur :
 *  - lance une chanson (appui sur la ligne, aperçu d'un artiste / d'un genre, ▶ d'un album) ;
 *  - ouvre un artiste ou un album (ligne, « Voir tout », « Aller à l'artiste / l'album » du ⋮ d'une chanson) ;
 *  - lit un genre (▶ de l'en-tête du genre) ;
 *  - ajoute à la file de lecture (glissé vers la droite, ⋮, menu d'un artiste / album / genre).
 * Ne comptent PAS : filtrer, trier, favoris, playlist, partage, infos, sélection multiple.
 * Quand la liste d'historique est affichée (barre active et vide), les mêmes actions faites DEPUIS l'historique
 * font simplement remonter l'élément en tête.
 *
 * STOCKAGE : un seul texte compact dans les préférences (voir [SearchHistoryCodec]), du plus récent au plus ancien,
 * sans doublon (un élément déjà présent remonte en tête). Les éléments sont retrouvés par identifiant / nom dans la
 * bibliothèque actuelle ([SearchHistoryResolver]) : une chanson supprimée du téléphone n'est plus affichée.
 */

// ─── Cibles mémorisées ────────────────────────────────────────────────────────

/** Ce à quoi une recherche a mené. L'égalité des cases ([data class]) sert à dédoublonner. */
sealed interface SearchTarget {
    /** Clé stable (clé de liste Compose, journal). */
    val storageKey: String

    /** Une chanson (identifiant Room). */
    data class Track(val id: Long) : SearchTarget {
        override val storageKey get() = "T:$id"
    }

    /** Un artiste (nom BRUT, "" = artiste inconnu — même clé que la navigation vers le détail). */
    data class Artist(val name: String) : SearchTarget {
        override val storageKey get() = "A:$name"
    }

    /** Un album (nom + artiste, comme le regroupement de l'index). */
    data class Album(val name: String, val artist: String) : SearchTarget {
        override val storageKey get() = "B:$name|$artist"
    }

    /** Un genre LU (▶ de son en-tête) — nom affiché, qui sert aussi de clé. */
    data class GenrePlay(val name: String) : SearchTarget {
        override val storageKey get() = "G:$name"
    }
}

/** Libellé court d'une cible pour le journal (français). */
internal fun SearchTarget.describe(): String = when (this) {
    is SearchTarget.Track     -> "chanson id=$id"
    is SearchTarget.Artist    -> "artiste « ${name.ifBlank { AudioLibraryIndex.UNKNOWN_ARTIST_LABEL }} »"
    is SearchTarget.Album     -> "album « $name » ($artist)"
    is SearchTarget.GenrePlay -> "lecture du genre « $name »"
}

// ─── Stockage (texte compact) ─────────────────────────────────────────────────

/**
 * Format : enregistrements séparés par U+001E, champs séparés par U+001F (caractères de contrôle absents des noms
 * de fichiers et de métadonnées ; s'il s'en glissait un, il est retiré à l'encodage). Exemples d'enregistrements :
 * « T␟123 », « A␟Daft Punk », « B␟Discovery␟Daft Punk », « G␟Rock ».
 * Un enregistrement illisible est simplement ignoré (jamais d'exception).
 */
object SearchHistoryCodec {
    /** Nombre maximal de recherches réussies conservées. */
    const val LIMIT = 30

    private const val RECORD = '\u001E'
    private const val FIELD = '\u001F'

    private fun clean(s: String) = s.replace(RECORD, ' ').replace(FIELD, ' ')

    fun encode(targets: List<SearchTarget>): String = targets.joinToString(RECORD.toString()) { t ->
        when (t) {
            is SearchTarget.Track     -> "T$FIELD${t.id}"
            is SearchTarget.Artist    -> "A$FIELD${clean(t.name)}"
            is SearchTarget.Album     -> "B$FIELD${clean(t.name)}$FIELD${clean(t.artist)}"
            is SearchTarget.GenrePlay -> "G$FIELD${clean(t.name)}"
        }
    }

    fun decode(text: String): List<SearchTarget> {
        if (text.isBlank()) return emptyList()
        return text.split(RECORD).mapNotNull { record ->
            val f = record.split(FIELD)
            when (f.firstOrNull()) {
                "T" -> f.getOrNull(1)?.toLongOrNull()?.let { SearchTarget.Track(it) }
                "A" -> f.getOrNull(1)?.let { SearchTarget.Artist(it) }
                "B" -> if (f.size >= 3) SearchTarget.Album(f[1], f[2]) else null
                "G" -> f.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { SearchTarget.GenrePlay(it) }
                else -> null
            }
        }.distinct().take(LIMIT)
    }

    /** [target] en tête, sans doublon, limité à [LIMIT] éléments. */
    fun withFront(current: List<SearchTarget>, target: SearchTarget): List<SearchTarget> =
        (listOf(target) + current.filterNot { it == target }).take(LIMIT)
}

// ─── Éléments affichables (cibles retrouvées dans la bibliothèque) ───────────

/** Un élément de l'historique prêt à être affiché ; [songs] sert à l'ajout à la file de lecture. */
sealed interface SearchHistoryItem {
    val target: SearchTarget
    val songs: List<Song>
}

class TrackHistoryItem(override val target: SearchTarget, val song: Song) : SearchHistoryItem {
    override val songs: List<Song> get() = listOf(song)
}

class ArtistHistoryItem(
    override val target: SearchTarget,
    /** Nom brut — clé de navigation vers le détail. */
    val name: String,
    /** Nom affiché (libellé « artiste inconnu » si vide). */
    val label: String,
    val albumCount: Int,
    val artworkPath: String?,
    override val songs: List<Song>,
) : SearchHistoryItem {
    val trackCount: Int get() = songs.size
}

class AlbumHistoryItem(
    override val target: SearchTarget,
    val name: String,
    val artist: String,
    val artworkPath: String?,
    override val songs: List<Song>,
) : SearchHistoryItem {
    val trackCount: Int get() = songs.size
}

class GenreHistoryItem(
    override val target: SearchTarget,
    val name: String,
    override val songs: List<Song>,
) : SearchHistoryItem {
    val trackCount: Int get() = songs.size
}

/** Retrouve les cibles mémorisées dans la bibliothèque ACTUELLE (celles qui n'existent plus sont omises). */
object SearchHistoryResolver {

    fun resolve(targets: List<SearchTarget>, library: List<Song>): List<SearchHistoryItem> {
        if (targets.isEmpty() || library.isEmpty()) return emptyList()
        val byId by lazy(LazyThreadSafetyMode.NONE) { library.associateBy { it.id } }
        return targets.mapNotNull { t ->
            when (t) {
                is SearchTarget.Track -> byId[t.id]?.let { TrackHistoryItem(t, it) }

                is SearchTarget.Artist -> {
                    val songs = library.filter { it.artist == t.name }
                    if (songs.isEmpty()) null else ArtistHistoryItem(
                        target = t,
                        name = t.name,
                        label = t.name.ifBlank { AudioLibraryIndex.UNKNOWN_ARTIST_LABEL },
                        albumCount = songs.mapTo(HashSet()) { it.album }.size,
                        // Même règle que l'index : 1re pochette trouvée dans l'ordre de la bibliothèque.
                        artworkPath = songs.firstOrNull { !it.artworkPath.isNullOrBlank() }?.artworkPath,
                        songs = songs,
                    )
                }

                is SearchTarget.Album -> {
                    val songs = library.filter { it.album == t.name && it.artist == t.artist }
                    if (songs.isEmpty()) null else AlbumHistoryItem(
                        target = t,
                        name = t.name,
                        artist = t.artist,
                        artworkPath = songs.first().artworkPath,   // même règle que AlbumEntry.artworkUri
                        songs = songs,
                    )
                }

                is SearchTarget.GenrePlay -> {
                    val songs = library
                        .filter { it.genre.ifBlank { AudioLibraryIndex.NO_GENRE_LABEL } == t.name }
                        // Même ordre que la sous-page Genres : alphabétique (nom de fichier).
                        .sortedBy { it.filePath.substringAfterLast('/').lowercase() }
                    if (songs.isEmpty()) null else GenreHistoryItem(t, t.name, songs)
                }
            }
        }
    }
}

// ─── Enregistreur de succès (composables → ViewModel) ─────────────────────────

/**
 * Passerelle donnée aux composables de la page Audio (via [LocalSearchSuccess]) pour signaler un succès sans
 * connaître le ViewModel. Le ViewModel décide seul s'il faut enregistrer (barre non vide, ou historique affiché,
 * réglage activé).
 *
 * Gère le cas particulier de l'ajout à la file : le menu d'un artiste / album / genre ([GroupMenuHost]) signale
 * d'abord la cible ([group]), puis appelle l'action de file ([queued]) qui ne doit alors PAS enregistrer en plus la
 * chanson quand le groupe n'en contient qu'une seule.
 */
class SearchSuccessRecorder(private val onRecord: (SearchTarget, String) -> Unit) {

    private var skipSingleSongOnce = false

    /** Succès sur un artiste / album / genre entier (null = groupe sans cible : sélection multiple → ignoré). */
    fun group(target: SearchTarget?, songCount: Int, origin: String) {
        skipSingleSongOnce = false
        if (target == null) return
        skipSingleSongOnce = songCount == 1
        onRecord(target, origin)
    }

    /** Ajout à la file : seul le cas d'UNE chanson est un succès « chanson » (une sélection multiple ne l'est pas). */
    fun queued(songs: List<Song>, origin: String) {
        if (skipSingleSongOnce) { skipSingleSongOnce = false; return }
        if (songs.size == 1) onRecord(SearchTarget.Track(songs[0].id), origin)
    }
}

/** Fourni par [AudioScreen] ; `null` partout ailleurs (les menus de groupe des autres écrans n'enregistrent rien). */
val LocalSearchSuccess = staticCompositionLocalOf<SearchSuccessRecorder?> { null }