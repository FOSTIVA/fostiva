package com.fostiva.app.data.model

import com.fostiva.app.i18n.DefaultTexts

/**
 * Fostiva — Modèle domaine : Piste audio
 *
 * Data class utilisée dans tous les ViewModels et Composables.
 * Distincte de [SongEntity] (Room) — la conversion se fait dans [SongRepository].
 *
 * Principe : les couches UI et ViewModel ne connaissent jamais les entités Room.
 */
data class Song(

    // ── Identifiants ──────────────────────────────────────────────────
    /** ID unique Room (auto-généré à l'insert). */
    val id: Long = 0,
    /** URI MediaStore (content://media/external/audio/media/…). */
    val mediaStoreUri: String,
    /** Chemin absolu sur le système de fichiers. */
    val filePath: String,

    // ── Métadonnées principales ───────────────────────────────────────
    val title: String,
    val artist: String,
    val albumArtist: String = "",
    val album: String,
    val genre: String = "",
    val trackNumber: Int = 0,
    val discNumber: Int = 1,
    val year: Int = 0,
    val isrc: String = "",

    // ── Données techniques ────────────────────────────────────────────
    /** Durée en millisecondes. */
    val durationMs: Long,
    /** Taille du fichier en octets. */
    val fileSizeBytes: Long = 0,
    /** Format : "mp3", "flac", "aac", "ogg", etc. */
    val format: String = "",
    /** Débit en kbps. */
    val bitrate: Int = 0,
    /** Fréquence d'échantillonnage en Hz (ex: 44100). */
    val sampleRate: Int = 0,

    // ── Artwork ───────────────────────────────────────────────────────
    /**
     * Chemin vers l'artwork dans le cache Coil (extrait par [ArtworkExtractor]).
     * Null = fallback gradient généré par [ArtworkFallbackGenerator].
     */
    val artworkPath: String? = null,

    // ── État utilisateur ──────────────────────────────────────────────
    val isFavorite: Boolean = false,
    /**
     * True si le fichier n'existe plus sur le stockage.
     * Marqué par [ScanDiffEngine], affiché en grisé dans l'UI.
     */
    val isMissing: Boolean = false,

    // ── Smart Shuffle ─────────────────────────────────────────────────
    /** True si [AudioFeatureExtractor] a analysé cette piste. */
    val isSmartShuffleAnalyzed: Boolean = false,
    /** BPM détecté par TarsosDSP. 0 si non analysé. */
    val bpm: Float = 0f,

    // ── Horodatages ───────────────────────────────────────────────────
    /** Timestamp Unix (ms) de l'ajout en DB. */
    val addedAt: Long = System.currentTimeMillis(),
    /** Timestamp Unix (ms) de la dernière modification du fichier. */
    val lastModifiedAt: Long = 0,
) {
    // ── Propriétés calculées ──────────────────────────────────────────

    /** Artiste à afficher : albumArtist en priorité, sinon artist. */
    val displayArtist: String
        get() = albumArtist.ifBlank { artist }.ifBlank { DefaultTexts.unknownArtist }

    /** Titre à afficher : fallback sur le nom de fichier si vide. */
    val displayTitle: String
        get() = title.ifBlank { filePath.substringAfterLast("/") }

    /** Album à afficher. */
    val displayAlbum: String
        get() = album.ifBlank { DefaultTexts.unknownAlbum }

    /** Index pour la génération du fallback artwork (hash stable). */
    val fallbackPaletteIndex: Int
        get() = ((title + artist).hashCode() and Int.MAX_VALUE) % 16
}