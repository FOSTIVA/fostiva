package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Fostiva — Page Statistiques : cache du clustering d'artistes réalisé par
 * com.fostiva.app.dj.stats.normalize.ArtistNormalizer.
 *
 * Une ligne par variante distincte rencontrée dans `songs.artist` (après
 * repli feat./ponctuation/casse — voir TextNormalizationUtils.foldForCompare).
 * [canonicalKey] regroupe plusieurs [foldedKey] considérées comme le même
 * artiste (ex: "the weeknd" et "the weeknd feat x" partagent le même
 * canonicalKey). Ce cache évite de refaire le clustering flou (coût O(n) sur
 * la liste des artistes déjà vus) à chaque nouvel événement.
 *
 * N'affecte JAMAIS songs.artist ni le moteur DJ IA existant (EpisodicMemory,
 * FeatureVectorBuilder, etc. continuent d'utiliser la chaîne brute) — cette
 * table sert UNIQUEMENT à la page Statistiques.
 */
@Entity(
    tableName = "normalized_artist",
    indices = [Index(value = ["canonical_key"])],
)
data class NormalizedArtistEntity(
    /** Clé pliée de la variante rencontrée (voir TextNormalizationUtils.foldForCompare). */
    @PrimaryKey
    @ColumnInfo(name = "folded_key")
    val foldedKey: String,

    /** Clé canonique du groupe auquel cette variante appartient. */
    @ColumnInfo(name = "canonical_key")
    val canonicalKey: String,

    /** Nom d'affichage retenu pour le groupe (première orthographe rencontrée). */
    @ColumnInfo(name = "canonical_display_name")
    val canonicalDisplayName: String,

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis(),
)