package com.fostiva.app.data.entity

import com.fostiva.app.data.model.Playlist
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.model.SongFeatures
import com.google.gson.Gson

/**
 * Fostiva — Mappeurs entité ↔ modèle domaine
 *
 * Fonctions d'extension pures (aucune dépendance Android) pour convertir
 * entre les entités Room et les modèles domaine.
 *
 * v2 : Mappeurs SongFeaturesEntity mis à jour pour les nouveaux champs
 *      (chroma, spectre, mood, voix, harmonicRatio, loudness).
 */

private val gson = Gson()

// ════════════════════════════════════════════════════════════════════════════
// SongEntity ↔ Song
// ════════════════════════════════════════════════════════════════════════════

fun SongEntity.toDomain(): Song = Song(
    id                      = id,
    mediaStoreUri           = mediaStoreUri,
    filePath                = filePath,
    title                   = title,
    artist                  = artist,
    albumArtist             = albumArtist,
    album                   = album,
    genre                   = genre,
    trackNumber             = trackNumber,
    discNumber              = discNumber,
    year                    = year,
    isrc                    = isrc,
    durationMs              = durationMs,
    fileSizeBytes           = fileSizeBytes,
    format                  = format,
    bitrate                 = bitrate,
    sampleRate              = sampleRate,
    artworkPath             = artworkPath,
    isFavorite              = isFavorite,
    isMissing               = isMissing,
    isSmartShuffleAnalyzed  = isSmartShuffleAnalyzed,
    bpm                     = bpm,
    addedAt                 = addedAt,
    lastModifiedAt          = lastModifiedAt,
)

fun Song.toEntity(): SongEntity = SongEntity(
    id                      = id,
    mediaStoreUri           = mediaStoreUri,
    filePath                = filePath,
    title                   = title,
    artist                  = artist,
    albumArtist             = albumArtist,
    album                   = album,
    genre                   = genre,
    trackNumber             = trackNumber,
    discNumber              = discNumber,
    year                    = year,
    isrc                    = isrc,
    durationMs              = durationMs,
    fileSizeBytes           = fileSizeBytes,
    format                  = format,
    bitrate                 = bitrate,
    sampleRate              = sampleRate,
    artworkPath             = artworkPath,
    isFavorite              = isFavorite,
    isMissing               = isMissing,
    isSmartShuffleAnalyzed  = isSmartShuffleAnalyzed,
    bpm                     = bpm,
    addedAt                 = addedAt,
    lastModifiedAt          = lastModifiedAt,
)

// ════════════════════════════════════════════════════════════════════════════
// PlaylistEntity ↔ Playlist
// ════════════════════════════════════════════════════════════════════════════

fun PlaylistEntity.toDomain(
    songCount: Int = 0,
    totalDurationMs: Long = 0,
    artworkUri: String? = null,
): Playlist = Playlist(
    id              = id,
    name            = name,
    songCount       = songCount,
    totalDurationMs = totalDurationMs,
    artworkUri      = artworkUri,
    createdAt       = createdAt,
    updatedAt       = updatedAt,
)

fun Playlist.toEntity(): PlaylistEntity = PlaylistEntity(
    id        = id,
    name      = name,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

// ════════════════════════════════════════════════════════════════════════════
// SongFeaturesEntity ↔ SongFeatures  (v2 — multi-dimensionnel)
// ════════════════════════════════════════════════════════════════════════════

fun SongFeaturesEntity.toDomain(): SongFeatures = SongFeatures(
    songId           = songId,
    bpm              = bpm,
    tempoConfidence  = tempoConfidence,
    mfcc             = runCatching {
        gson.fromJson(mfccJson, FloatArray::class.java) ?: FloatArray(SongFeatures.MFCC_SIZE)
    }.getOrDefault(FloatArray(SongFeatures.MFCC_SIZE)),
    spectralCentroid = spectralCentroid,
    spectralRolloff  = spectralRolloff,
    spectralFlux     = spectralFlux,
    zeroCrossingRate = zeroCrossingRate,
    chromaMean       = runCatching {
        gson.fromJson(chromaJson, FloatArray::class.java) ?: FloatArray(SongFeatures.CHROMA_SIZE)
    }.getOrDefault(FloatArray(SongFeatures.CHROMA_SIZE)),
    chromaVariance   = chromaVariance,
    musicalKey       = musicalKey,
    mode             = mode,
    energyRms        = energyRms,
    harmonicRatio    = harmonicRatio,
    loudnessLufs     = loudnessLufs,
    hasVocals        = hasVocals,
    valence          = valence,
    arousal          = arousal,
    effnetEmbedding  = effnetEmbeddingJson?.let {
        runCatching { gson.fromJson(it, FloatArray::class.java) }.getOrNull()
    },
    musicnnTags      = musicnnTagsJson?.let {
        runCatching { gson.fromJson(it, FloatArray::class.java) }.getOrNull()
    },
    analysisVersion  = analysisVersion,
    analyzedAt       = analyzedAt,
)

fun SongFeatures.toEntity(): SongFeaturesEntity = SongFeaturesEntity(
    songId           = songId,
    bpm              = bpm,
    tempoConfidence  = tempoConfidence,
    mfccJson         = gson.toJson(mfcc),
    spectralCentroid = spectralCentroid,
    spectralRolloff  = spectralRolloff,
    spectralFlux     = spectralFlux,
    zeroCrossingRate = zeroCrossingRate,
    chromaJson       = gson.toJson(chromaMean),
    chromaVariance   = chromaVariance,
    musicalKey       = musicalKey,
    mode             = mode,
    energyRms        = energyRms,
    harmonicRatio    = harmonicRatio,
    loudnessLufs     = loudnessLufs,
    hasVocals        = hasVocals,
    valence          = valence,
    arousal          = arousal,
    effnetEmbeddingJson = effnetEmbedding?.let { gson.toJson(it) },
    musicnnTagsJson     = musicnnTags?.let { gson.toJson(it) },
    analysisVersion  = analysisVersion,
    analyzedAt       = analyzedAt,
)

// ════════════════════════════════════════════════════════════════════════════
// Extension utilitaires sur les listes
// ════════════════════════════════════════════════════════════════════════════

fun List<SongEntity>.toDomainList(): List<Song> = map { it.toDomain() }
fun List<Song>.toEntityList(): List<SongEntity>  = map { it.toEntity() }