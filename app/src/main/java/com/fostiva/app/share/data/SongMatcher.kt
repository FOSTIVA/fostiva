package com.fostiva.app.share.data

import androidx.room.ColumnInfo
import java.text.Normalizer
import kotlin.math.abs

/** Identité « musicale » d'un titre local, lue en base SANS ouvrir le fichier (id, titre, artiste, durée, taille). */
data class SongKeyRow(
    val id: Long,
    val title: String,
    val artist: String,
    @ColumnInfo(name = "duration_ms") val durationMs: Long,
    @ColumnInfo(name = "file_size_bytes") val sizeBytes: Long,
)

/**
 * Compare deux titres comme le ferait une oreille : même titre + même artiste (sans accents, casse ni ponctuation)
 * et durée quasi identique. Sert à repérer « la même chanson sous un autre fichier » (autre encodage, étiquettes
 * réécrites…), que le SHA-256 ne peut pas voir. Volontairement prudent : « Song (Live) » n'est PAS « Song ».
 */
object SongMatcher {

    private val DIACRITICS = Regex("\\p{Mn}+")
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")

    fun normalize(raw: String): String =
        Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD).replace(DIACRITICS, "").replace(NON_ALNUM, " ").trim()

    /** null si le titre est vide (on ne compare jamais sans titre). */
    fun key(title: String, artist: String): String? {
        val t = normalize(title)
        return if (t.isEmpty()) null else t + "|" + normalize(artist)
    }

    /** Écart toléré : 2 s, ou 1,5 % de la durée si c'est plus grand. Durée inconnue = jamais identique. */
    fun sameDuration(a: Long, b: Long): Boolean {
        if (a <= 0 || b <= 0) return false
        return abs(a - b) <= maxOf(2_000L, maxOf(a, b) * 15 / 1000)
    }
}

/** Index en mémoire de toute la bibliothèque locale (tous dossiers confondus), construit une fois par dédoublonnage. */
class LocalSongIndex(rows: List<SongKeyRow>) {
    private val byKey: Map<String, List<SongKeyRow>> =
        rows.mapNotNull { row -> SongMatcher.key(row.title, row.artist)?.let { it to row } }
            .groupBy({ it.first }, { it.second })

    val size: Int = rows.size

    fun find(title: String, artist: String, durationMs: Long): SongKeyRow? {
        val key = SongMatcher.key(title, artist) ?: return null
        return byKey[key]?.firstOrNull { SongMatcher.sameDuration(it.durationMs, durationMs) }
    }
}