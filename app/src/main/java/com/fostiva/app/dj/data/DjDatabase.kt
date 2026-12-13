package com.fostiva.app.dj.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.fostiva.app.dj.data.dao.DjClusterDao
import com.fostiva.app.dj.data.dao.DjEpisodeDao
import com.fostiva.app.dj.data.dao.DjEventDao
import com.fostiva.app.dj.data.dao.DjKnnEdgeDao
import com.fostiva.app.dj.data.dao.DjPersonalizationDao
import com.fostiva.app.dj.data.dao.DjSongFeaturesDao
import com.fostiva.app.dj.data.dao.DjTransitionOutcomeDao
import com.fostiva.app.dj.data.dao.DjUserSequenceDao
import com.fostiva.app.dj.data.dao.DjWorldModelStateDao
import com.fostiva.app.dj.data.dao.ListeningSessionDao
import com.fostiva.app.dj.data.dao.NormalizedArtistDao
import com.fostiva.app.dj.data.dao.NormalizedGenreDao
import com.fostiva.app.dj.data.dao.StatsAggregateDao
import com.fostiva.app.dj.data.entity.DjClusterEntity
import com.fostiva.app.dj.data.entity.DjEpisodeEntity
import com.fostiva.app.dj.data.entity.DjEventEntity
import com.fostiva.app.dj.data.entity.DjKnnEdgeEntity
import com.fostiva.app.dj.data.entity.DjPersonalizationEntity
import com.fostiva.app.dj.data.entity.DjSongFeaturesEntity
import com.fostiva.app.dj.data.entity.DjTransitionOutcomeEntity
import com.fostiva.app.dj.data.entity.DjUserSequenceEntity
import com.fostiva.app.dj.data.entity.DjWorldModelStateEntity
import com.fostiva.app.dj.data.entity.ListeningSessionEntity
import com.fostiva.app.dj.data.entity.NormalizedArtistEntity
import com.fostiva.app.dj.data.entity.NormalizedGenreEntity
import com.fostiva.app.dj.data.entity.StatsDailyEntity
import com.fostiva.app.dj.data.entity.StatsDayHourEntity
import com.fostiva.app.dj.data.entity.StatsSongDayEntity
import com.fostiva.app.dj.data.entity.StatsSongEntity

/**
 * Fostiva — DJ IA : base de données Room DÉDIÉE, totalement séparée de [com.fostiva.app.data.db.FostivaDatabase].
 *
 * Aucune migration : l'app n'est pas déployée, toute la base peut être détruite et
 * reconstruite librement (fallbackToDestructiveMigration). Voir PLAN_DJ_AI_Fostiva.md §0.
 *
 * Isolation volontaire : si le module DJ IA doit être réinitialisé/débogué, on peut
 * supprimer uniquement ce fichier .db sans jamais toucher à la bibliothèque principale.
 */
@Database(
    entities = [
        DjSongFeaturesEntity::class,
        DjClusterEntity::class,
        DjKnnEdgeEntity::class,
        DjEventEntity::class,
        DjTransitionOutcomeEntity::class,
        // v4 : enchaînements A→B choisis par l'utilisateur (file manuelle) — voir DjUserSequenceEntity
        DjUserSequenceEntity::class,
        DjEpisodeEntity::class,
        DjWorldModelStateEntity::class,
        DjPersonalizationEntity::class,
        // ── Page Statistiques (voir Fostiva_Page_Statistiques_Cahier_des_charges.md) ──
        ListeningSessionEntity::class,
        NormalizedArtistEntity::class,
        NormalizedGenreEntity::class,
        // ── Agrégats précalculés des statistiques (voir StatsAggregateEntities.kt) ──
        StatsDailyEntity::class,
        StatsDayHourEntity::class,
        StatsSongDayEntity::class,
        StatsSongEntity::class,
    ],
    // v4 : + table dj_user_sequence. fallbackToDestructiveMigration => la base DJ est RECRÉÉE (analyses vidées) :
    // voulu, car les analyses précédentes étaient faussées (voir MelSpectrogramExtractor v2).
    // v5 : + tables d'agrégats des statistiques (stats_daily, stats_day_hour, stats_song_day, stats_song). Même principe : base recréée
    // (désinstaller puis réinstaller), aucune migration ; les agrégats se reconstruisent depuis dj_event si besoin.
    version = 5,
    exportSchema = false,
)
abstract class DjDatabase : RoomDatabase() {

    abstract fun songFeaturesDao(): DjSongFeaturesDao
    abstract fun clusterDao(): DjClusterDao
    abstract fun knnEdgeDao(): DjKnnEdgeDao
    abstract fun eventDao(): DjEventDao
    abstract fun transitionOutcomeDao(): DjTransitionOutcomeDao
    abstract fun userSequenceDao(): DjUserSequenceDao
    abstract fun episodeDao(): DjEpisodeDao
    abstract fun worldModelStateDao(): DjWorldModelStateDao
    abstract fun personalizationDao(): DjPersonalizationDao
    abstract fun listeningSessionDao(): ListeningSessionDao
    abstract fun normalizedArtistDao(): NormalizedArtistDao
    abstract fun normalizedGenreDao(): NormalizedGenreDao
    abstract fun statsAggregateDao(): StatsAggregateDao

    companion object {
        private const val DB_NAME = "fostiva_dj.db"

        @Volatile
        private var INSTANCE: DjDatabase? = null

        fun getInstance(context: Context): DjDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    DjDatabase::class.java,
                    DB_NAME,
                )
                    .fallbackToDestructiveMigration()
                    .build().also { INSTANCE = it }
            }

        /** Supprime entièrement la base DJ IA (réinitialisation complète, debug). */
        fun wipe(context: Context) {
            synchronized(this) {
                INSTANCE?.close()
                INSTANCE = null
                context.deleteDatabase(DB_NAME)
            }
        }
    }
}