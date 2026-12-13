package com.fostiva.app.util

import androidx.annotation.StringRes
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import kotlin.math.abs
import kotlin.math.max

/**
 * Fostiva — Index de la bibliothèque pour la page Audio : recherche PAR SOUS-PAGE + tri.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER (voir discussion — tri + recherche par sous-page)
 * ════════════════════════════════════════════════════════════════════
 * Fonctions pures, aucune dépendance Android : tout se calcule hors du thread principal
 * (voir AudioViewModel) et reste testable seul.
 *
 * Avant : un seul filtre (titre + artiste + album + genre) appliqué à la liste de
 * morceaux ; Artistes / Albums / Genres re-groupaient ensuite ces morceaux DANS le
 * composable, à chaque recomposition. Maintenant :
 *  - l'index regroupe UNE fois (au changement de bibliothèque) les artistes, albums et
 *    genres avec leurs totaux (pistes, durée, date de modification la plus récente) ;
 *  - chaque sous-page cherche UNIQUEMENT dans son propre champ :
 *      Pistes   → titre, artiste, album, genre ET nom de fichier (recherche la plus complète)
 *      Artistes → nom de l'artiste          Albums → nom de l'album
 *      Genres   → nom du genre
 *  - le tri (alphabétique / récence / durée, croissant ou décroissant) est appliqué ici ;
 *    le critère secondaire est TOUJOURS alphabétique, quel que soit le sens du principal.
 *
 * ════════════════════════════════════════════════════════════════════
 * PERTINENCE (système de proximité conservé, plus précis car un seul champ à la fois)
 * ════════════════════════════════════════════════════════════════════
 *   1.00 égalité exacte             0.90 début d'un mot (« beat » → « The Beatles »)
 *   0.95 début du champ             0.85 tous les mots de la requête commencent un mot
 *   0.75 sous-chaîne au milieu      0.72 sans espaces/ponctuation (« jai » → « J'ai »)
 *   0.70 tous les mots présents, dans n'importe quel ordre
 *   ≤0.65 faute de frappe (Jaro-Winkler) — SEULEMENT s'il n'y a aucun résultat direct
 * Pour les pistes, le score du meilleur champ est pondéré (titre 1.0, fichier 0.95,
 * artiste 0.85, album 0.70, genre 0.55) — mêmes poids que [FuzzyMatcher.scoreSong].
 *
 * NOUVEAUX CRITÈRES DE TRI (tous tirés de métadonnées DÉJÀ présentes, aucune lecture de fichier en plus) :
 *   Pistes / playlist : titre, artiste, album, année, date d'ajout, taille du fichier, qualité (débit) ;
 *   Albums : artiste, année, nombre de pistes, date d'ajout ; Artistes et genres : nombre de pistes, date d'ajout.
 * Les valeurs inconnues (année 0, débit 0, texte vide) sont TOUJOURS en fin de liste, quel que soit le sens choisi.
 *
 * Le classement par pertinence n'est utilisé que pendant la saisie ; hors saisie (même
 * barre pleine), c'est le tri choisi par l'utilisateur qui s'applique (voir AudioScreen).
 */

// ─── Tri ──────────────────────────────────────────────────────────────────────

enum class AudioSortKey {
    ALPHA, RECENT, DURATION,
    /** Nouveaux critères (voir l'en-tête du fichier) — chacun n'est proposé que dans les sous-pages où il a un sens. */
    TITLE, ARTIST, ALBUM, YEAR, ADDED, SIZE, QUALITY, COUNT,
    /** Ordre propre à une playlist (position choisie par l'utilisateur) — jamais proposé sur la page Audio. */
    MANUAL,
}

/** Tri d'une sous-page. Par défaut : alphabétique croissant (A → Z). */
data class AudioSort(
    val key: AudioSortKey = AudioSortKey.ALPHA,
    val descending: Boolean = false,
) {
    val isDefault: Boolean get() = key == AudioSortKey.ALPHA && !descending

    companion object {
        /** Tri par défaut d'une playlist : son propre ordre, rien n'est réordonné tant que l'utilisateur ne trie pas. */
        val PLAYLIST_DEFAULT = AudioSort(AudioSortKey.MANUAL)
    }
}

/** Indices des sous-pages de la page Audio (ordre des onglets). */
object AudioTab {
    const val TRACKS = 0
    const val ARTISTS = 1
    const val ALBUMS = 2
    const val GENRES = 3
    /** Pseudo-sous-page : le panneau de tri ([AudioSortSheet]) sert aussi à l'écran d'une playlist. */
    const val PLAYLIST = 4
    /** Noms FRANÇAIS des sous-pages : réservés aux logs. */
    val LABELS = listOf("Pistes", "Artistes", "Albums", "Genres")
    /** Noms AFFICHÉS (traduits), même ordre que [LABELS]. */
    @StringRes val LABEL_RES = listOf(R.string.audio_tab_tracks, R.string.audio_tab_artists, R.string.audio_tab_albums, R.string.audio_tab_genres)
}

// ─── Modèles exposés à l'UI ───────────────────────────────────────────────────

class ArtistEntry(
    /** Nom brut ("" si inconnu) — clé de navigation vers le détail. */
    val name: String,
    /** Libellé affiché ([AudioLibraryIndex.UNKNOWN_ARTIST_LABEL] si le nom est vide). */
    val label: String,
    val albumCount: Int,
    val trackCount: Int,
    val artworkPath: String?,
    val songs: List<Song>,
    val durationMs: Long,
    val lastModifiedAt: Long,
    /** Lettre de section / de la barre alphabétique ('#' si pas une lettre). */
    val letter: Char,
    internal val key: String,
) {
    /** Date d'ajout la plus récente parmi les pistes (tri « date d'ajout »). */
    val addedAt: Long = songs.maxOfOrNull { it.addedAt } ?: 0L
}

class AlbumEntry(
    val name: String,
    val artist: String,
    val artworkUri: String?,
    val trackCount: Int,
    val firstSong: Song,
    val songs: List<Song>,
    val durationMs: Long,
    val lastModifiedAt: Long,
    internal val key: String,
    internal val artistKey: String,
) {
    /** Année de l'album (la plus récente de ses pistes ; 0 = inconnue) et date d'ajout la plus récente. */
    val year: Int = songs.maxOfOrNull { it.year } ?: 0
    val addedAt: Long = songs.maxOfOrNull { it.addedAt } ?: 0L
}

class GenreEntry(
    /** Nom affiché ([AudioLibraryIndex.NO_GENRE_LABEL] si vide) — sert aussi de clé. */
    val name: String,
    /** Pistes du genre, TOUJOURS par ordre alphabétique (nom de fichier). */
    val songs: List<Song>,
    val durationMs: Long,
    val lastModifiedAt: Long,
    val letter: Char,
    internal val key: String,
) {
    val addedAt: Long = songs.maxOfOrNull { it.addedAt } ?: 0L
}

/** Une section alphabétique de la liste des pistes. */
class TrackSection(val letter: Char, val songs: List<Song>)

/**
 * Résultat Pistes. [sections] != null ⇔ l'ordre affiché est alphabétique (en-têtes collants +
 * barre alphabétique possibles) ; null ⇔ liste à plat (pertinence, récence ou durée).
 */
class TrackListing(val songs: List<Song>, val sections: List<TrackSection>?) {
    val alphabetical: Boolean get() = sections != null
}

/** Résultat Artistes / Albums / Genres. [alphabetical] ⇔ barre alphabétique pertinente. */
class Listing<T>(val items: List<T>, val alphabetical: Boolean)

// ─── Index ────────────────────────────────────────────────────────────────────

class AudioLibraryIndex private constructor(
    /** Bibliothèque complète, non filtrée, dans l'ordre d'entrée. */
    val songs: List<Song>,
    private val tracks: List<TrackEntry>,
    private val artists: List<ArtistEntry>,
    private val albums: List<AlbumEntry>,
    private val genres: List<GenreEntry>,
) {

    companion object {
        const val UNKNOWN_ARTIST_LABEL = "Artiste inconnu"
        const val NO_GENRE_LABEL = "Sans genre"

        /** Longueur minimale (en caractères normalisés) d'une requête pour la tolérance aux fautes de frappe. */
        private const val FUZZY_MIN_QUERY = 3
        /** Similarité Jaro-Winkler minimale d'un mot pour être retenu comme « faute de frappe ». */
        private const val FUZZY_MIN_JW = 0.84f
        /** Fréquence (en éléments) de vérification de l'annulation pendant les boucles longues. */
        private const val CHECK_EVERY = 256

        /**
         * Construit l'index. [previous] : les morceaux dont les champs textuels n'ont pas changé
         * réutilisent leurs chaînes déjà normalisées (un simple favori ne refait pas toute la
         * normalisation de la bibliothèque).
         */
        fun build(songs: List<Song>, previous: AudioLibraryIndex? = null): AudioLibraryIndex {
            val cache: Map<Long, TrackEntry> = previous?.tracks?.associateBy { it.song.id } ?: emptyMap()
            val entries = ArrayList<TrackEntry>(songs.size)
            for (s in songs) {
                val old = cache[s.id]
                entries += if (old != null && old.sameSource(s)) old.withSong(s) else TrackEntry.create(s)
            }

            // ── Artistes ──────────────────────────────────────────────────────
            val byArtist = LinkedHashMap<String, MutableList<Song>>()
            val byAlbum = LinkedHashMap<String, MutableList<Song>>()
            val byGenre = LinkedHashMap<String, MutableList<TrackEntry>>()
            for (e in entries) {
                val s = e.song
                byArtist.getOrPut(s.artist) { ArrayList() } += s
                byAlbum.getOrPut("${s.album}|${s.artist}") { ArrayList() } += s
                byGenre.getOrPut(s.genre.ifBlank { NO_GENRE_LABEL }) { ArrayList() } += e
            }

            val artistEntries = byArtist.map { (name, list) ->
                val label = name.ifBlank { UNKNOWN_ARTIST_LABEL }
                val key = FuzzyMatcher.normalizeLoose(label)
                ArtistEntry(
                    name = name,
                    label = label,
                    albumCount = list.mapTo(HashSet()) { it.album }.size,
                    trackCount = list.size,
                    // Même règle qu'ArtistDetailScreen : 1re pochette trouvée dans l'ordre de la bibliothèque.
                    artworkPath = list.firstOrNull { !it.artworkPath.isNullOrBlank() }?.artworkPath,
                    songs = list,
                    durationMs = list.sumOf { it.durationMs },
                    lastModifiedAt = list.maxOf { it.lastModifiedAt },
                    letter = letterOf(key),
                    key = key,
                )
            }

            val albumEntries = byAlbum.values.map { list ->
                val first = list.first()
                AlbumEntry(
                    name = first.album,
                    artist = first.artist,
                    artworkUri = first.artworkPath,
                    trackCount = list.size,
                    firstSong = first,
                    songs = list,
                    durationMs = list.sumOf { it.durationMs },
                    lastModifiedAt = list.maxOf { it.lastModifiedAt },
                    key = FuzzyMatcher.normalizeLoose(first.album),
                    artistKey = FuzzyMatcher.normalizeLoose(first.artist),
                )
            }

            val genreEntries = byGenre.map { (name, list) ->
                val key = FuzzyMatcher.normalizeLoose(name)
                // Sous-résultats d'un genre : TOUJOURS alphabétiques (nom de fichier).
                val ordered = list.sortedWith(TRACK_ALPHA)
                GenreEntry(
                    name = name,
                    songs = ordered.map { it.song },
                    durationMs = ordered.sumOf { it.song.durationMs },
                    lastModifiedAt = ordered.maxOf { it.song.lastModifiedAt },
                    letter = letterOf(key),
                    key = key,
                )
            }

            return AudioLibraryIndex(songs, entries, artistEntries, albumEntries, genreEntries)
        }


        internal val TRACK_ALPHA: Comparator<TrackEntry> =
            Comparator<TrackEntry> { a, b -> naturalCompare(a.file, b.file) }
                .thenBy { it.song.id }

        internal val ARTIST_ALPHA: Comparator<ArtistEntry> =
            Comparator<ArtistEntry> { a, b -> naturalCompare(a.key, b.key) }
                .then(Comparator { a, b -> a.name.compareTo(b.name) })

        internal val ALBUM_ALPHA: Comparator<AlbumEntry> =
            Comparator<AlbumEntry> { a, b -> naturalCompare(a.key, b.key) }
                .then(Comparator { a, b -> naturalCompare(a.artistKey, b.artistKey) })
                .then(Comparator { a, b -> a.name.compareTo(b.name) })

        internal val GENRE_ALPHA: Comparator<GenreEntry> =
            Comparator<GenreEntry> { a, b -> naturalCompare(a.key, b.key) }
                .then(Comparator { a, b -> a.name.compareTo(b.name) })

        /**
         * Ordre voulu : alphabétique (sens au choix) ou récence / durée (sens au choix) avec, pour
         * départager, TOUJOURS l'ordre alphabétique croissant — jamais inversé avec le sens principal.
         */
        internal fun <T> orderBy(
            items: List<T>,
            sort: AudioSort,
            alpha: Comparator<T>,
            recent: (T) -> Long,
            duration: (T) -> Long,
            extra: (AudioSortKey, Boolean) -> Comparator<T>? = { _, _ -> null },
        ): List<T> {
            val cmp: Comparator<T> = when (sort.key) {
                AudioSortKey.ALPHA, AudioSortKey.MANUAL -> if (sort.descending) alpha.reversed() else alpha
                AudioSortKey.RECENT -> byLong(recent, sort.descending).then(alpha)
                AudioSortKey.DURATION -> byLong(duration, sort.descending).then(alpha)
                // Nouveaux critères : comparateur fourni par la sous-page (valeurs inconnues en fin) ; critère secondaire alphabétique.
                else -> extra(sort.key, sort.descending)?.then(alpha) ?: alpha
            }
            return items.sortedWith(cmp)
        }

        /** Nombre : sens au choix, valeurs inconnues (≤ 0) TOUJOURS en fin de liste. */
        private fun <T> numKnownFirst(selector: (T) -> Long, descending: Boolean): Comparator<T> = Comparator { a, b ->
            val x = selector(a); val y = selector(b)
            val ux = x <= 0L; val uy = y <= 0L
            when {
                ux && uy -> 0
                ux -> 1
                uy -> -1
                descending -> y.compareTo(x)
                else -> x.compareTo(y)
            }
        }

        /** Texte normalisé : ordre « naturel », sens au choix, valeurs vides TOUJOURS en fin de liste. */
        private fun <T> textKnownFirst(selector: (T) -> String, descending: Boolean): Comparator<T> = Comparator { a, b ->
            val x = selector(a); val y = selector(b)
            when {
                x.isEmpty() && y.isEmpty() -> 0
                x.isEmpty() -> 1
                y.isEmpty() -> -1
                descending -> naturalCompare(y, x)
                else -> naturalCompare(x, y)
            }
        }

        internal val TRACK_EXTRA: (AudioSortKey, Boolean) -> Comparator<TrackEntry>? = { key, desc ->
            when (key) {
                AudioSortKey.TITLE -> textKnownFirst({ it.title }, desc)
                AudioSortKey.ARTIST -> textKnownFirst({ it.artist }, desc)
                AudioSortKey.ALBUM -> textKnownFirst({ it.album }, desc)
                AudioSortKey.YEAR -> numKnownFirst({ it.song.year.toLong() }, desc)
                AudioSortKey.ADDED -> numKnownFirst({ it.song.addedAt }, desc)
                AudioSortKey.SIZE -> numKnownFirst({ it.song.fileSizeBytes }, desc)
                AudioSortKey.QUALITY -> numKnownFirst({ it.song.bitrate.toLong() }, desc)
                else -> null
            }
        }
        internal val ARTIST_EXTRA: (AudioSortKey, Boolean) -> Comparator<ArtistEntry>? = { key, desc ->
            when (key) {
                AudioSortKey.COUNT -> numKnownFirst({ it.trackCount.toLong() }, desc)
                AudioSortKey.ADDED -> numKnownFirst({ it.addedAt }, desc)
                else -> null
            }
        }
        internal val ALBUM_EXTRA: (AudioSortKey, Boolean) -> Comparator<AlbumEntry>? = { key, desc ->
            when (key) {
                AudioSortKey.ARTIST -> textKnownFirst({ it.artistKey }, desc)
                AudioSortKey.YEAR -> numKnownFirst({ it.year.toLong() }, desc)
                AudioSortKey.COUNT -> numKnownFirst({ it.trackCount.toLong() }, desc)
                AudioSortKey.ADDED -> numKnownFirst({ it.addedAt }, desc)
                else -> null
            }
        }
        internal val GENRE_EXTRA: (AudioSortKey, Boolean) -> Comparator<GenreEntry>? = { key, desc ->
            when (key) {
                AudioSortKey.COUNT -> numKnownFirst({ it.songs.size.toLong() }, desc)
                AudioSortKey.ADDED -> numKnownFirst({ it.addedAt }, desc)
                else -> null
            }
        }

        private fun <T> byLong(selector: (T) -> Long, descending: Boolean): Comparator<T> =
            if (descending) Comparator { a, b -> selector(b).compareTo(selector(a)) }
            else Comparator { a, b -> selector(a).compareTo(selector(b)) }

        /**
         * Trie une liste de pistes déjà établie (ex. celle d'une playlist) avec les mêmes règles que la page Audio
         * (nom de fichier « naturel », récence, durée ; critère secondaire alphabétique).
         * [AudioSortKey.MANUAL] = ordre d'entrée (inversé si [AudioSort.descending]).
         */
        fun sortSongs(songs: List<Song>, sort: AudioSort): List<Song> {
            if (sort.key == AudioSortKey.MANUAL) return if (sort.descending) songs.asReversed() else songs
            val entries = songs.map { TrackEntry.create(it) }
            return orderBy(entries, sort, TRACK_ALPHA, { it.song.lastModifiedAt }, { it.song.durationMs }, TRACK_EXTRA).map { it.song }
        }

        /** Lettre de section : 1re lettre (majuscule) de la clé normalisée, '#' sinon (chiffre, vide…). */
        internal fun letterOf(key: String): Char {
            val c = key.firstOrNull() ?: return '#'
            return if (c.isLetter()) c.uppercaseChar() else '#'
        }

        /**
         * Comparaison « naturelle » : les suites de chiffres se comparent comme des nombres
         * (« 2 - x » avant « 10 - x », comme dans un gestionnaire de fichiers).
         * Les clés sont déjà normalisées (minuscules, sans accents).
         */
        internal fun naturalCompare(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                val ca = a[i]
                val cb = b[j]
                if (ca.isDigit() && cb.isDigit()) {
                    var si = i; while (si < a.length && a[si] == '0') si++
                    var sj = j; while (sj < b.length && b[sj] == '0') sj++
                    var ei = si; while (ei < a.length && a[ei].isDigit()) ei++
                    var ej = sj; while (ej < b.length && b[ej].isDigit()) ej++
                    val la = ei - si
                    val lb = ej - sj
                    if (la != lb) return la.compareTo(lb)
                    for (k in 0 until la) {
                        val d = a[si + k].compareTo(b[sj + k])
                        if (d != 0) return d
                    }
                    // On avance après les deux suites de chiffres (zéros de tête compris).
                    i = ei
                    j = ej
                } else {
                    if (ca != cb) return ca.compareTo(cb)
                    i++; j++
                }
            }
            return (a.length - i).compareTo(b.length - j)
        }

        // ── Scores de pertinence d'un champ (déjà normalisé) ──────────────────

        internal fun fieldScore(field: String, q: Query): Float {
            if (field.isEmpty()) return 0f
            val l = q.loose
            if (field == l) return 1.00f
            if (field.startsWith(l)) return 0.95f
            if (field.contains(q.spaced)) return 0.90f
            if (field.contains(l)) return 0.75f

            if (q.tokens.size > 1) {
                var allIn = true
                var allWordStart = true
                for (idx in q.tokens.indices) {
                    val t = q.tokens[idx]
                    if (!field.contains(t)) { allIn = false; break }
                    if (!(field.startsWith(t) || field.contains(q.spacedTokens[idx]))) allWordStart = false
                }
                if (allIn) return if (allWordStart) 0.85f else 0.70f
            }

            // « jai » ↔ « j ai » (apostrophes) / « daft punk » ↔ « daftpunk »
            if (q.tight.length >= 2) {
                val ft = if (field.indexOf(' ') < 0) field else field.replace(" ", "")
                if (ft.contains(q.tight)) return 0.72f
            }
            return 0f
        }

        /** Tolérance aux fautes de frappe (plafonnée à 0.65 : jamais au-dessus d'un vrai match). */
        internal fun fuzzyFieldScore(field: String, q: Query): Float {
            if (field.isEmpty()) return 0f
            val words = field.split(' ')

            var best = 0f
            // Chaque mot de la requête doit ressembler à un mot du champ.
            var sum = 0f
            var ok = true
            for (t in q.tokens) {
                var bw = 0f
                for (w in words) {
                    if (w.length < t.length - 2) continue
                    if (abs(w.length - t.length) <= 2) bw = max(bw, FuzzyMatcher.jaroWinkler(t, w))
                    // Saisie en cours d'un mot mal orthographié : on compare aussi au début du mot.
                    if (w.length > t.length) bw = max(bw, FuzzyMatcher.jaroWinkler(t, w.substring(0, t.length)) * 0.95f)
                }
                if (bw < FUZZY_MIN_JW) { ok = false; break }
                sum += bw
            }
            if (ok) best = sum / q.tokens.size

            // Fautes autour des espaces (« dafpunk » ↔ « daft punk »).
            if (q.tokens.size > 1 || words.size > 1) {
                val ft = field.replace(" ", "")
                if (abs(ft.length - q.tight.length) <= 2) {
                    best = max(best, FuzzyMatcher.jaroWinkler(q.tight, ft) * 0.95f)
                }
            }
            return if (best >= FUZZY_MIN_JW) best * 0.65f else 0f
        }

        /** Index vide (état initial avant le premier chargement). Doit rester le DERNIER membre : initialisation dans l'ordre du texte. */
        val EMPTY: AudioLibraryIndex = build(emptyList())
    }

    // ── Pistes ────────────────────────────────────────────────────────────────

    /**
     * @param byRelevance true pendant la saisie (barre de recherche active) : classement par
     *   pertinence. false : tri [sort] (c'est aussi le cas barre pleine mais recherche quittée).
     * @param check appelé régulièrement ; peut lever (ex. `ensureActive()`) pour annuler le calcul.
     */
    fun tracks(query: String, sort: AudioSort, byRelevance: Boolean, check: () -> Unit = {}): TrackListing {
        val q = Query(query)
        if (q.isEmpty) return trackListing(tracks, sort)

        var hits = ArrayList<Scored<TrackEntry>>()
        for ((i, e) in tracks.withIndex()) {
            if (i % CHECK_EVERY == 0) check()
            if (!e.matchesDirect(q)) continue
            hits += Scored(e, e.relevance(q))
        }
        if (hits.isEmpty() && q.loose.length >= FUZZY_MIN_QUERY) {
            hits = ArrayList()
            for ((i, e) in tracks.withIndex()) {
                if (i % CHECK_EVERY == 0) check()
                val s = e.fuzzyRelevance(q)
                if (s > 0f) hits += Scored(e, s)
            }
        }

        return if (byRelevance) {
            val ordered = hits.sortedWith(
                compareByDescending<Scored<TrackEntry>> { it.score }.then(Comparator { a, b -> TRACK_ALPHA.compare(a.item, b.item) }),
            )
            TrackListing(ordered.map { it.item.song }, sections = null)
        } else {
            trackListing(hits.map { it.item }, sort)
        }
    }

    private fun trackListing(entries: List<TrackEntry>, sort: AudioSort): TrackListing {
        val ordered = orderBy(entries, sort, TRACK_ALPHA, { it.song.lastModifiedAt }, { it.song.durationMs }, TRACK_EXTRA)
        val songs = ordered.map { it.song }
        if (sort.key != AudioSortKey.ALPHA) return TrackListing(songs, sections = null)

        // Ordre alphabétique → sections consécutives (l'ordre est déjà celui de l'affichage, croissant ou décroissant).
        val sections = ArrayList<TrackSection>()
        var currentLetter = '\u0000'
        var bucket = ArrayList<Song>()
        for (e in ordered) {
            if (bucket.isNotEmpty() && e.letter != currentLetter) {
                sections += TrackSection(currentLetter, bucket)
                bucket = ArrayList()
            }
            currentLetter = e.letter
            bucket += e.song
        }
        if (bucket.isNotEmpty()) sections += TrackSection(currentLetter, bucket)
        return TrackListing(songs, sections)
    }

    // ── Artistes / Albums / Genres ────────────────────────────────────────────

    fun artists(query: String, sort: AudioSort, byRelevance: Boolean, check: () -> Unit = {}): Listing<ArtistEntry> =
        single(
            all = artists, query = query, sort = sort, byRelevance = byRelevance, check = check,
            keyOf = { it.key },
            alpha = ARTIST_ALPHA, recent = { it.lastModifiedAt }, duration = { it.durationMs },
            extra = ARTIST_EXTRA,
        )

    fun albums(query: String, sort: AudioSort, byRelevance: Boolean, check: () -> Unit = {}): Listing<AlbumEntry> =
        single(
            all = albums, query = query, sort = sort, byRelevance = byRelevance, check = check,
            keyOf = { it.key },   // l'album seul : le nom de l'artiste n'est PAS cherché
            alpha = ALBUM_ALPHA, recent = { it.lastModifiedAt }, duration = { it.durationMs },
            extra = ALBUM_EXTRA,
        )

    fun genres(query: String, sort: AudioSort, byRelevance: Boolean, check: () -> Unit = {}): Listing<GenreEntry> =
        single(
            all = genres, query = query, sort = sort, byRelevance = byRelevance, check = check,
            keyOf = { it.key },
            alpha = GENRE_ALPHA, recent = { it.lastModifiedAt }, duration = { it.durationMs },
            extra = GENRE_EXTRA,
        )

    private fun <T> single(
        all: List<T>,
        query: String,
        sort: AudioSort,
        byRelevance: Boolean,
        check: () -> Unit,
        keyOf: (T) -> String,
        alpha: Comparator<T>,
        recent: (T) -> Long,
        duration: (T) -> Long,
        extra: (AudioSortKey, Boolean) -> Comparator<T>? = { _, _ -> null },
    ): Listing<T> {
        val q = Query(query)
        if (q.isEmpty) {
            return Listing(orderBy(all, sort, alpha, recent, duration, extra), alphabetical = sort.key == AudioSortKey.ALPHA)
        }

        var hits = ArrayList<Scored<T>>()
        for ((i, item) in all.withIndex()) {
            if (i % CHECK_EVERY == 0) check()
            val s = fieldScore(keyOf(item), q)
            if (s > 0f) hits += Scored(item, s)
        }
        if (hits.isEmpty() && q.loose.length >= FUZZY_MIN_QUERY) {
            hits = ArrayList()
            for ((i, item) in all.withIndex()) {
                if (i % CHECK_EVERY == 0) check()
                val s = fuzzyFieldScore(keyOf(item), q)
                if (s > 0f) hits += Scored(item, s)
            }
        }

        return if (byRelevance) {
            val ordered = hits.sortedWith(
                compareByDescending<Scored<T>> { it.score }.then(Comparator { a, b -> alpha.compare(a.item, b.item) }),
            )
            Listing(ordered.map { it.item }, alphabetical = false)
        } else {
            Listing(orderBy(hits.map { it.item }, sort, alpha, recent, duration, extra), alphabetical = sort.key == AudioSortKey.ALPHA)
        }
    }

    // ── Entrée interne d'une piste ────────────────────────────────────────────

    internal class TrackEntry private constructor(
        val song: Song,
        /** Nom du fichier SANS extension, normalisé — clé du tri alphabétique et champ « fichier ». */
        val file: String,
        val title: String,
        val artist: String,
        val album: String,
        val genre: String,
        /** Tous les champs normalisés, séparés par des espaces (recherche multi-mots). */
        val line: String,
        /** Idem sans espaces ni ponctuation, champs séparés par '|' (recherche « jai » → « j'ai »). */
        val tightLine: String,
        val letter: Char,
    ) {
        fun sameSource(s: Song): Boolean =
            s.title == song.title && s.artist == song.artist && s.album == song.album &&
                    s.genre == song.genre && s.filePath == song.filePath

        fun withSong(s: Song): TrackEntry =
            if (s === song) this else TrackEntry(s, file, title, artist, album, genre, line, tightLine, letter)

        /** Candidat « direct » : tous les mots de la requête apparaissent quelque part, ou version sans espaces. */
        fun matchesDirect(q: Query): Boolean {
            var all = true
            for (t in q.tokens) if (!line.contains(t)) { all = false; break }
            return all || (q.tight.length >= 2 && tightLine.contains(q.tight))
        }

        fun relevance(q: Query): Float {
            val best = maxOf(
                fieldScore(title, q) * 1.00f,
                fieldScore(file, q) * 0.95f,
                fieldScore(artist, q) * 0.85f,
                fieldScore(album, q) * 0.70f,
                fieldScore(genre, q) * 0.55f,
            )
            // Mots répartis sur plusieurs champs (« daft one more ») : pertinent, mais sous un vrai match de champ.
            return if (best > 0f) best else 0.45f
        }

        fun fuzzyRelevance(q: Query): Float = maxOf(
            fuzzyFieldScore(title, q) * 1.00f,
            fuzzyFieldScore(file, q) * 0.95f,
            fuzzyFieldScore(artist, q) * 0.85f,
            fuzzyFieldScore(album, q) * 0.70f,
            fuzzyFieldScore(genre, q) * 0.55f,
        )

        companion object {
            fun create(s: Song): TrackEntry {
                val fileName = s.filePath.substringAfterLast('/').substringAfterLast('\\')
                val dot = fileName.lastIndexOf('.')
                val baseName = if (dot > 0) fileName.substring(0, dot) else fileName
                val file = FuzzyMatcher.normalizeLoose(baseName.ifBlank { s.displayTitle })
                val title = FuzzyMatcher.normalizeLoose(s.title)
                val artist = FuzzyMatcher.normalizeLoose(s.artist)
                val album = FuzzyMatcher.normalizeLoose(s.album)
                val genre = FuzzyMatcher.normalizeLoose(s.genre)
                val line = listOf(title, artist, album, genre, file).filter { it.isNotEmpty() }.joinToString(" ")
                val tight = listOf(title, artist, album, genre, file)
                    .filter { it.isNotEmpty() }.joinToString("|") { it.replace(" ", "") }
                return TrackEntry(s, file, title, artist, album, genre, line, tight, letterOf(file))
            }
        }
    }

    // ── Requête normalisée (calculée UNE fois par frappe, pas par morceau) ────

    internal class Query(raw: String) {
        val loose: String = FuzzyMatcher.normalizeLoose(raw)
        val tight: String = loose.replace(" ", "")
        val tokens: List<String> = if (loose.isEmpty()) emptyList() else loose.split(' ')
        val isEmpty: Boolean get() = loose.isEmpty()
        /** " requête" — début de mot, précalculé pour ne pas concaténer à chaque comparaison. */
        val spaced: String = " $loose"
        val spacedTokens: List<String> = tokens.map { " $it" }
    }

    private class Scored<T>(val item: T, val score: Float)

    // ── Tri / comparateurs ────────────────────────────────────────────────────
}