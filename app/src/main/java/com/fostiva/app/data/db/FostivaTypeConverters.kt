package com.fostiva.app.data.db

import androidx.room.TypeConverter

/**
 * Fostiva — Room TypeConverters
 *
 * Convertisseurs pour les types non nativement supportés par Room.
 * Référencé par [@TypeConverters] dans [FostivaDatabase].
 */
class FostivaTypeConverters {

    // ── List<Float> ↔ String (MFCC dans SongFeaturesEntity) ──────────

    @TypeConverter
    fun fromFloatList(value: List<Float>?): String? =
        value?.joinToString(",")

    @TypeConverter
    fun toFloatList(value: String?): List<Float>? =
        value?.split(",")?.mapNotNull { it.toFloatOrNull() }

    // ── List<String> ↔ String (genres multiples, tags) ────────────────

    @TypeConverter
    fun fromStringList(value: List<String>?): String? =
        value?.joinToString("|")

    @TypeConverter
    fun toStringList(value: String?): List<String>? =
        value?.split("|")?.filter { it.isNotBlank() }
}