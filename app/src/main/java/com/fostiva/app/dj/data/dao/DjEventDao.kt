package com.fostiva.app.dj.data.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.fostiva.app.dj.data.entity.DjEventEntity

@Dao
interface DjEventDao {

    @Insert
    suspend fun insert(event: DjEventEntity)

    @Query("SELECT * FROM dj_event WHERE timestamp >= :sinceMs ORDER BY timestamp DESC")
    suspend fun getSince(sinceMs: Long): List<DjEventEntity>

    @Query("SELECT * FROM dj_event WHERE song_id = :songId ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getForSong(songId: Long, limit: Int = 20): List<DjEventEntity>

    @Query(
        "SELECT event_type, COUNT(*) as cnt FROM dj_event WHERE song_id = :songId GROUP BY event_type",
    )
    suspend fun getEventCountsForSong(songId: Long): List<EventTypeCount>

    @Query("DELETE FROM dj_event WHERE timestamp < :beforeMs")
    suspend fun deleteOlderThan(beforeMs: Long)

    @Query("SELECT COUNT(*) FROM dj_event")
    suspend fun count(): Int

    // ── PAGE STATISTIQUES ──────────────────────────────────────────────

    /** Timestamp du tout premier événement jamais enregistré — base de la couverture temporelle. */
    @Query("SELECT MIN(timestamp) FROM dj_event")
    suspend fun getFirstEventTimestamp(): Long?

    @Query(
        "SELECT * FROM dj_event WHERE timestamp BETWEEN :fromMs AND :toMs ORDER BY timestamp ASC",
    )
    suspend fun getInRange(fromMs: Long, toMs: Long): List<DjEventEntity>

    @Query(
        "SELECT * FROM dj_event WHERE event_type = :eventType AND timestamp BETWEEN :fromMs AND :toMs ORDER BY timestamp ASC",
    )
    suspend fun getInRangeByType(eventType: String, fromMs: Long, toMs: Long): List<DjEventEntity>

    /** Nombre total de lectures (PLAYED_FULL + SKIPPED) sur la plage — une ligne = une écoute d'un morceau. */
    @Query(
        """
        SELECT COUNT(*) FROM dj_event
        WHERE event_type IN ('PLAYED_FULL', 'SKIPPED') AND timestamp BETWEEN :fromMs AND :toMs
        """,
    )
    suspend fun countPlaysInRange(fromMs: Long, toMs: Long): Int

    @Query(
        """
        SELECT COUNT(*) FROM dj_event
        WHERE event_type = :eventType AND timestamp BETWEEN :fromMs AND :toMs
        """,
    )
    suspend fun countByTypeInRange(eventType: String, fromMs: Long, toMs: Long): Int

    /**
     * CORRECTIF PERFORMANCE (voir discussion — bibliothèques énormes, 45000+
     * morceaux) : remplace 5 appels séparés à [countByTypeInRange] (un par type
     * d'événement) par UNE SEULE requête groupée — 5 allers-retours disque en
     * moins par appel à getPeriodTotals(), multiplié par le nombre de périodes
     * chargées à chaque ouverture de l'écran Statistiques.
     */
    @Query(
        """
        SELECT event_type, COUNT(*) as cnt FROM dj_event
        WHERE timestamp BETWEEN :fromMs AND :toMs
        GROUP BY event_type
        """,
    )
    suspend fun countAllTypesInRange(fromMs: Long, toMs: Long): List<EventTypeCount>

    /** Toujours correct quelle que soit la taille de la période — voir SessionConfig et la
     * relecture externe §5 : jamais de somme de compteurs journaliers pour une valeur "distincte". */
    @Query(
        """
        SELECT COUNT(DISTINCT song_id) FROM dj_event
        WHERE event_type IN ('PLAYED_FULL', 'SKIPPED') AND timestamp BETWEEN :fromMs AND :toMs
        """,
    )
    suspend fun countDistinctSongsInRange(fromMs: Long, toMs: Long): Int

    /** Somme du temps réellement écouté (listened_ms : temps de lecture réel, voir DjEventEntity) sur la plage. */
    @Query(
        """
        SELECT COALESCE(SUM(listened_ms), 0) FROM dj_event
        WHERE event_type IN ('PLAYED_FULL', 'SKIPPED') AND timestamp BETWEEN :fromMs AND :toMs
        """,
    )
    suspend fun sumListenedMsInRange(fromMs: Long, toMs: Long): Long

    /** Classement des morceaux les plus joués (par nombre de lectures) sur la plage. */
    @Query(
        """
        SELECT song_id, COUNT(*) AS plays, SUM(listened_ms) AS listened_ms
        FROM dj_event
        WHERE event_type IN ('PLAYED_FULL', 'SKIPPED') AND timestamp BETWEEN :fromMs AND :toMs
        GROUP BY song_id
        ORDER BY plays DESC
        LIMIT :limit
        """,
    )
    suspend fun getTopSongsByPlaysInRange(fromMs: Long, toMs: Long, limit: Int = 10): List<SongPlayAggregate>

    /** Classement des morceaux les plus écoutés (par minutes cumulées) sur la plage. */
    @Query(
        """
        SELECT song_id, COUNT(*) AS plays, SUM(listened_ms) AS listened_ms
        FROM dj_event
        WHERE event_type IN ('PLAYED_FULL', 'SKIPPED') AND timestamp BETWEEN :fromMs AND :toMs
        GROUP BY song_id
        ORDER BY listened_ms DESC
        LIMIT :limit
        """,
    )
    suspend fun getTopSongsByMinutesInRange(fromMs: Long, toMs: Long, limit: Int = 10): List<SongPlayAggregate>

    /**
     * IDs de TOUS les morceaux ayant au moins un événement de lecture — jamais de
     * JOIN direct avec `songs` ici : cette table vit dans une base SQLite séparée
     * (FostivaDatabase), une jointure cross-DB n'est pas possible via Room. Le
     * diff avec la liste complète des morceaux (SongRepository) se fait côté
     * StatsRepository pour obtenir la "bibliothèque dormante".
     */
    @Query(
        """
        SELECT DISTINCT song_id FROM dj_event
        WHERE event_type IN ('PLAYED_FULL', 'SKIPPED')
        """,
    )
    suspend fun getDistinctPlayedSongIds(): List<Long>

    /**
     * "Découverte du moment" / "trésors retrouvés" (voir §15/16/18 de la relecture
     * externe) : morceaux dont le PREMIER événement remonte à moins de [recentWindowMs]
     * alors qu'ils sont dans la bibliothèque depuis longtemps — jointure faite côté
     * appelant (StatsRepository) avec songs.added_at, cette requête ne fait que
     * remonter la date de première lecture par morceau.
     */
    @Query(
        """
        SELECT song_id, MIN(timestamp) AS first_played_at
        FROM dj_event
        WHERE event_type IN ('PLAYED_FULL', 'SKIPPED')
        GROUP BY song_id
        """,
    )
    suspend fun getFirstPlayedAtBySong(): List<SongFirstPlayed>

    /** Nombre de "replays immédiats" (voir SessionConfig) sur la plage — utilisé par les totaux de période. */
    @Query(
        """
        SELECT COUNT(*) FROM dj_event
        WHERE event_type = 'SEEK_BACK'
          AND timestamp BETWEEN :fromMs AND :toMs
          AND position_ms <= :maxArrivalMs
          AND extra_ms >= duration_ms * :minJumpRatio
        """,
    )
    suspend fun countImmediateReplaysInRange(
        fromMs: Long,
        toMs: Long,
        maxArrivalMs: Long,
        minJumpRatio: Float,
    ): Int

    /** Candidats "replay immédiat" : SEEK_BACK arrivant près du début après un grand saut. */
    @Query(
        """
        SELECT song_id, COUNT(*) AS replay_count
        FROM dj_event
        WHERE event_type = 'SEEK_BACK'
          AND position_ms <= :maxArrivalMs
          AND extra_ms >= duration_ms * :minJumpRatio
        GROUP BY song_id
        ORDER BY replay_count DESC
        LIMIT :limit
        """,
    )
    suspend fun getMostReplayedSongs(
        maxArrivalMs: Long,
        minJumpRatio: Float,
        limit: Int = 5,
    ): List<SongReplayCount>

    /** Répartition par heure de la journée (0..23) sur la plage — "à quelle heure tu écoutes". */
    @Query(
        """
        SELECT hour_of_day AS hour, COUNT(*) AS cnt
        FROM dj_event
        WHERE event_type IN ('PLAYED_FULL', 'SKIPPED') AND timestamp BETWEEN :fromMs AND :toMs
        GROUP BY hour_of_day
        """,
    )
    suspend fun getHourOfDayDistribution(fromMs: Long, toMs: Long): List<HourCount>

    @Query(
        """
        SELECT song_id, COUNT(*) AS plays, SUM(listened_ms) AS listened_ms
        FROM dj_event
        WHERE event_type IN ('PLAYED_FULL', 'SKIPPED') AND timestamp BETWEEN :fromMs AND :toMs
        GROUP BY song_id
        """,
    )
    suspend fun getAllSongAggregatesInRange(fromMs: Long, toMs: Long): List<SongPlayAggregate>

    @Query(
        """
        SELECT * FROM dj_event
        WHERE event_type IN ('PLAYED_FULL', 'SKIPPED') AND song_id = :songId
        ORDER BY timestamp DESC LIMIT 1
        """,
    )
    suspend fun getLastPlayEventForSong(songId: Long): DjEventEntity?

    @Query("SELECT COUNT(DISTINCT (timestamp / 86400000)) FROM dj_event")
    suspend fun countDistinctDaysWithActivity(): Int

    /**
     * Temps d'écoute réel par jour calendaire LOCAL sur la plage — [tzOffsetMs] = décalage du
     * fuseau de l'utilisateur, ajouté avant la division par 86 400 000 (un jour en ms) pour
     * que « jour » soit le jour local et non le jour UTC. Sert aux graphes du Dashboard.
     */
    @Query(
        """
        SELECT ((timestamp + :tzOffsetMs) / 86400000) AS day, COALESCE(SUM(listened_ms), 0) AS listened_ms
        FROM dj_event
        WHERE event_type IN ('PLAYED_FULL', 'SKIPPED') AND timestamp BETWEEN :fromMs AND :toMs
        GROUP BY day
        ORDER BY day ASC
        """,
    )
    suspend fun getDailyListenedInRange(fromMs: Long, toMs: Long, tzOffsetMs: Long): List<DayListenedRow>
}

data class DayListenedRow(
    @ColumnInfo(name = "day") val day: Long,
    @ColumnInfo(name = "listened_ms") val listenedMs: Long,
)

data class EventTypeCount(val event_type: String, val cnt: Int)

data class SongPlayAggregate(
    @ColumnInfo(name = "song_id") val songId: Long,
    @ColumnInfo(name = "plays") val plays: Int,
    @ColumnInfo(name = "listened_ms") val listenedMs: Long,
)

data class SongFirstPlayed(
    @ColumnInfo(name = "song_id") val songId: Long,
    @ColumnInfo(name = "first_played_at") val firstPlayedAt: Long,
)

data class SongReplayCount(
    @ColumnInfo(name = "song_id") val songId: Long,
    @ColumnInfo(name = "replay_count") val replayCount: Int,
)

data class HourCount(
    @ColumnInfo(name = "hour") val hour: Int,
    @ColumnInfo(name = "cnt") val cnt: Int,
)