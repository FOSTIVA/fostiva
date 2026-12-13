package com.fostiva.app.dj.data.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query

/**
 * Fostiva — Page Statistiques : accès aux AGRÉGATS PRÉCALCULÉS (voir StatsAggregateEntities.kt).
 *
 * NOUVEAU FICHIER. Écriture : « INSERT OR IGNORE » (crée la ligne à zéro) puis « UPDATE … = … + n » — jamais d'UPSERT
 * (SQLite < 3.24 sur Android 8.0/8.1). Lecture : sommes par plage de JOURS LOCAUX (bornes incluses).
 * Les classes de résultat [HourCount], [DayListenedRow], [SongPlayAggregate], [SongFirstPlayed] et [SongReplayCount]
 * sont celles de [DjEventDao] : StatsRepository garde donc exactement les mêmes types en aval.
 */
@Dao
interface StatsAggregateDao {

    // ── Écriture incrémentale (à appeler dans UNE transaction, voir StatsAggregateWriter) ──────────────────

    @Query("INSERT OR IGNORE INTO stats_daily(day) VALUES (:day)")
    suspend fun ensureDay(day: Long)

    @Query(
        """
        UPDATE stats_daily SET
            played_full = played_full + :playedFull, skipped = skipped + :skipped, seek_back = seek_back + :seekBack,
            paused_long = paused_long + :pausedLong, favorited = favorited + :favorited,
            immediate_replays = immediate_replays + :immediateReplays, listened_ms = listened_ms + :listenedMs
        WHERE day = :day
        """,
    )
    suspend fun addToDay(
        day: Long, playedFull: Int, skipped: Int, seekBack: Int, pausedLong: Int, favorited: Int,
        immediateReplays: Int, listenedMs: Long,
    )

    @Query("INSERT OR IGNORE INTO stats_day_hour(day, hour) VALUES (:day, :hour)")
    suspend fun ensureDayHour(day: Long, hour: Int)

    @Query("UPDATE stats_day_hour SET plays = plays + 1 WHERE day = :day AND hour = :hour")
    suspend fun incrementDayHour(day: Long, hour: Int)

    @Query("INSERT OR IGNORE INTO stats_song_day(day, song_id) VALUES (:day, :songId)")
    suspend fun ensureSongDay(day: Long, songId: Long)

    @Query("UPDATE stats_song_day SET plays = plays + 1, listened_ms = listened_ms + :listenedMs WHERE day = :day AND song_id = :songId")
    suspend fun addToSongDay(day: Long, songId: Long, listenedMs: Long)

    @Query("INSERT OR IGNORE INTO stats_song(song_id) VALUES (:songId)")
    suspend fun ensureSong(songId: Long)

    /** [plays] vaut 0 ou 1 ; [timestamp] ne sert à la « première lecture » que si [plays] = 1. */
    @Query(
        """
        UPDATE stats_song SET
            plays = plays + :plays,
            immediate_replays = immediate_replays + :immediateReplays,
            first_played_at = CASE WHEN :plays > 0 AND (first_played_at = 0 OR :timestamp < first_played_at) THEN :timestamp ELSE first_played_at END
        WHERE song_id = :songId
        """,
    )
    suspend fun addToSong(songId: Long, plays: Int, immediateReplays: Int, timestamp: Long)

    // ── Cohérence / reconstruction ───────────────────────────────────────────────────────────────────────

    @Query("SELECT COUNT(*) FROM stats_daily")
    suspend fun countDays(): Int

    /** Total des lectures connu des agrégats (comparé au nombre de lectures de dj_event pour détecter une dérive). */
    @Query("SELECT COALESCE(SUM(played_full + skipped), 0) FROM stats_daily")
    suspend fun totalPlays(): Int

    @Query("DELETE FROM stats_daily") suspend fun clearDaily()
    @Query("DELETE FROM stats_day_hour") suspend fun clearDayHour()
    @Query("DELETE FROM stats_song_day") suspend fun clearSongDay()
    @Query("DELETE FROM stats_song") suspend fun clearSong()

    @Query(
        """
        INSERT INTO stats_daily(day, played_full, skipped, seek_back, paused_long, favorited, immediate_replays, listened_ms)
        SELECT ((timestamp + :tzOffsetMs) / 86400000) AS d,
               SUM(CASE WHEN event_type = 'PLAYED_FULL' THEN 1 ELSE 0 END),
               SUM(CASE WHEN event_type = 'SKIPPED' THEN 1 ELSE 0 END),
               SUM(CASE WHEN event_type = 'SEEK_BACK' THEN 1 ELSE 0 END),
               SUM(CASE WHEN event_type = 'PAUSED_LONG' THEN 1 ELSE 0 END),
               SUM(CASE WHEN event_type = 'FAVORITED' THEN 1 ELSE 0 END),
               SUM(CASE WHEN event_type = 'SEEK_BACK' AND position_ms <= :maxArrivalMs AND extra_ms >= duration_ms * :minJumpRatio THEN 1 ELSE 0 END),
               COALESCE(SUM(CASE WHEN event_type IN ('PLAYED_FULL', 'SKIPPED') THEN listened_ms ELSE 0 END), 0)
        FROM dj_event GROUP BY d
        """,
    )
    suspend fun rebuildDaily(tzOffsetMs: Long, maxArrivalMs: Long, minJumpRatio: Float)

    @Query(
        """
        INSERT INTO stats_day_hour(day, hour, plays)
        SELECT ((timestamp + :tzOffsetMs) / 86400000) AS d, hour_of_day, COUNT(*)
        FROM dj_event WHERE event_type IN ('PLAYED_FULL', 'SKIPPED') GROUP BY d, hour_of_day
        """,
    )
    suspend fun rebuildDayHour(tzOffsetMs: Long)

    @Query(
        """
        INSERT INTO stats_song_day(day, song_id, plays, listened_ms)
        SELECT ((timestamp + :tzOffsetMs) / 86400000) AS d, song_id, COUNT(*), COALESCE(SUM(listened_ms), 0)
        FROM dj_event WHERE event_type IN ('PLAYED_FULL', 'SKIPPED') GROUP BY d, song_id
        """,
    )
    suspend fun rebuildSongDay(tzOffsetMs: Long)

    @Query(
        """
        INSERT INTO stats_song(song_id, first_played_at, plays, immediate_replays)
        SELECT song_id,
               COALESCE(MIN(CASE WHEN event_type IN ('PLAYED_FULL', 'SKIPPED') THEN timestamp END), 0),
               SUM(CASE WHEN event_type IN ('PLAYED_FULL', 'SKIPPED') THEN 1 ELSE 0 END),
               SUM(CASE WHEN event_type = 'SEEK_BACK' AND position_ms <= :maxArrivalMs AND extra_ms >= duration_ms * :minJumpRatio THEN 1 ELSE 0 END)
        FROM dj_event GROUP BY song_id
        """,
    )
    suspend fun rebuildSong(maxArrivalMs: Long, minJumpRatio: Float)

    // ── Lecture (plages de jours locaux, bornes incluses) ──────────────────────────────────────────────────

    @Query("SELECT COUNT(*) FROM stats_daily")
    suspend fun countActiveDays(): Int

    @Query(
        """
        SELECT COALESCE(SUM(played_full), 0) AS played_full, COALESCE(SUM(skipped), 0) AS skipped,
               COALESCE(SUM(seek_back), 0) AS seek_back, COALESCE(SUM(paused_long), 0) AS paused_long,
               COALESCE(SUM(favorited), 0) AS favorited, COALESCE(SUM(immediate_replays), 0) AS immediate_replays,
               COALESCE(SUM(listened_ms), 0) AS listened_ms
        FROM stats_daily WHERE day BETWEEN :fromDay AND :toDay
        """,
    )
    suspend fun sumDaily(fromDay: Long, toDay: Long): DailyTotals

    @Query("SELECT day, listened_ms FROM stats_daily WHERE day BETWEEN :fromDay AND :toDay AND listened_ms > 0 ORDER BY day ASC")
    suspend fun getDailyListened(fromDay: Long, toDay: Long): List<DayListenedRow>

    @Query("SELECT hour AS hour, SUM(plays) AS cnt FROM stats_day_hour WHERE day BETWEEN :fromDay AND :toDay GROUP BY hour")
    suspend fun getHourDistribution(fromDay: Long, toDay: Long): List<HourCount>

    @Query("SELECT COUNT(DISTINCT song_id) FROM stats_song_day WHERE day BETWEEN :fromDay AND :toDay")
    suspend fun countDistinctSongs(fromDay: Long, toDay: Long): Int

    @Query(
        """
        SELECT song_id, SUM(plays) AS plays, SUM(listened_ms) AS listened_ms
        FROM stats_song_day WHERE day BETWEEN :fromDay AND :toDay GROUP BY song_id
        """,
    )
    suspend fun getSongAggregates(fromDay: Long, toDay: Long): List<SongPlayAggregate>

    @Query(
        """
        SELECT song_id, SUM(plays) AS plays, SUM(listened_ms) AS listened_ms
        FROM stats_song_day WHERE day BETWEEN :fromDay AND :toDay
        GROUP BY song_id ORDER BY plays DESC, listened_ms DESC LIMIT :limit
        """,
    )
    suspend fun getTopSongsByPlays(fromDay: Long, toDay: Long, limit: Int): List<SongPlayAggregate>

    @Query(
        """
        SELECT song_id, SUM(plays) AS plays, SUM(listened_ms) AS listened_ms
        FROM stats_song_day WHERE day BETWEEN :fromDay AND :toDay
        GROUP BY song_id ORDER BY listened_ms DESC, plays DESC LIMIT :limit
        """,
    )
    suspend fun getTopSongsByMinutes(fromDay: Long, toDay: Long, limit: Int): List<SongPlayAggregate>

    @Query("SELECT song_id FROM stats_song WHERE plays > 0")
    suspend fun getPlayedSongIds(): List<Long>

    @Query("SELECT song_id, first_played_at FROM stats_song WHERE plays > 0")
    suspend fun getFirstPlayedAtBySong(): List<SongFirstPlayed>

    @Query("SELECT song_id, immediate_replays AS replay_count FROM stats_song WHERE immediate_replays > 0 ORDER BY immediate_replays DESC LIMIT :limit")
    suspend fun getMostReplayedSongs(limit: Int): List<SongReplayCount>
}

/** Somme des compteurs journaliers sur une plage. */
data class DailyTotals(
    @ColumnInfo(name = "played_full") val playedFull: Int,
    @ColumnInfo(name = "skipped") val skipped: Int,
    @ColumnInfo(name = "seek_back") val seekBack: Int,
    @ColumnInfo(name = "paused_long") val pausedLong: Int,
    @ColumnInfo(name = "favorited") val favorited: Int,
    @ColumnInfo(name = "immediate_replays") val immediateReplays: Int,
    @ColumnInfo(name = "listened_ms") val listenedMs: Long,
)