package com.fostiva.app.data.db

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import android.content.Context
import com.fostiva.app.data.dao.PlayHistoryDao
import com.fostiva.app.data.dao.PlaylistDao
import com.fostiva.app.data.dao.SongDao
import com.fostiva.app.data.dao.SongFeaturesDao
import com.fostiva.app.data.entity.PlayHistoryEntity
import com.fostiva.app.data.entity.PlaylistEntity
import com.fostiva.app.data.entity.PlaylistSongCrossRef
import com.fostiva.app.data.entity.SongEntity
import com.fostiva.app.data.entity.SongFeaturesEntity

/**
 * Fostiva — Base de données Room v3
 *
 * Version 2 : ajout des colonnes multi-dimensionnelles dans song_features
 *   (chroma_json, chroma_variance, spectral_centroid, spectral_rolloff,
 *    spectral_flux, zcr, harmonic_ratio, loudness, has_vocals,
 *    valence, arousal, tempo_confidence)
 *
 * Version 3 : ajout de effnet_embedding_json / musicnn_tags_json (DJ IA —
 *   EffNet-Discogs + MusiCNN). Colonnes nullable.
 *
 * ⚠️ CORRECTION IMPORTANTE (2026-07-22) — bug de migration destructive :
 *   Le commentaire précédent affirmait à tort que
 *   `fallbackToDestructiveMigration()` ne viderait QUE `song_features`.
 *   C'EST FAUX : cette méthode fait sauter et recréer TOUTES les tables
 *   de la base (songs, playlists, historique inclus) dès qu'un mismatch
 *   de version est détecté. Conséquence réelle constatée : au premier
 *   lancement après la mise à jour v2→v3, toute la table `songs` a été
 *   vidée puis repeuplée par le rescan automatique — dans un ORDRE
 *   DIFFÉRENT de l'ancien scan. Les ID auto-incrémentés ont donc été
 *   réattribués à d'autres chansons, et comme le cache disque des
 *   pochettes (voir ArtworkExtractor.kt) était indexé par cet ID (pas
 *   par le fichier), certaines pochettes se sont retrouvées décalées
 *   d'une position ou totalement mélangées.
 *
 *   FIX : vraie [Migration] SQL ciblée (MIGRATION_2_3) qui ajoute
 *   uniquement les 2 nouvelles colonnes, sans jamais toucher aux autres
 *   tables ni réattribuer le moindre ID. Plus de fallback destructif pour
 *   ce bump précis — la base entière reste intacte.
 *
 *   Correctif complémentaire : ArtworkExtractor met maintenant en cache
 *   les pochettes par hash du CHEMIN DE FICHIER (stable), plus par ID de
 *   base de données (mutable) — voir ArtworkExtractor.kt. Même si une
 *   migration destructive devait un jour être nécessaire, ce problème ne
 *   pourra plus se reproduire.
 */
private val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE song_features ADD COLUMN effnet_embedding_json TEXT")
        db.execSQL("ALTER TABLE song_features ADD COLUMN musicnn_tags_json TEXT")
    }
}

@Database(
    entities = [
        SongEntity::class,
        PlaylistEntity::class,
        PlaylistSongCrossRef::class,
        PlayHistoryEntity::class,
        SongFeaturesEntity::class,
    ],
    // v4 : songs.file_hash (partage de musique). Volontairement SANS Migration (reprise à zéro décidée) :
    // fallbackToDestructiveMigration() recrée la base. DjDatabase doit être réinitialisée en même temps
    // (ses lignes sont liées aux titres par song_id) → désinstaller / « Effacer les données » avant de tester.
    version = 4,
    exportSchema = true,
)
@TypeConverters(FostivaTypeConverters::class)
abstract class FostivaDatabase : RoomDatabase() {

    abstract fun songDao(): SongDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun playHistoryDao(): PlayHistoryDao
    abstract fun songFeaturesDao(): SongFeaturesDao
    abstract fun shareSongDao(): com.fostiva.app.share.data.ShareSongDao

    companion object {
        private const val DB_NAME = "fostiva.db"

        @Volatile
        private var INSTANCE: FostivaDatabase? = null

        fun getInstance(context: Context): FostivaDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context).also { INSTANCE = it }
            }

        private fun buildDatabase(context: Context): FostivaDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                FostivaDatabase::class.java,
                DB_NAME,
            )
                .addMigrations(MIGRATION_2_3)
                // Repli UNIQUEMENT pour un saut de version imprévu (ex: rollback
                // d'une build de dev sans migration écrite) — ne doit normalement
                // jamais s'activer en usage courant maintenant que MIGRATION_2_3
                // couvre le seul bump connu.
                .fallbackToDestructiveMigration()
                .build()
    }
}