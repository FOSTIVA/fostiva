package com.fostiva.app.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.fostiva.app.data.model.PlayHistory

/**
 * Fostiva — Entité Room : Entrée d'historique de lecture
 *
 * Table : `play_history`
 *
 * Stocke chaque piste jouée avec son horodatage et la source de déclenchement.
 * Utilisée par :
 *   - [PlayHistoryDao.getRecentHistory]  : 30 dernières pistes → [HistoryPanel].
 *   - [PlayHistoryDao.getSmartShuffleWindow] : IDs joués dans les 50% dernières
 *     pistes → contrainte de non-répétition du [SmartShuffleEngine].
 *
 * FK vers songs(id) configurée en SET_DEFAULT sur DELETE pour conserver
 * l'historique même si la piste est supprimée (songId peut devenir -1).
 *
 * Modèle domaine correspondant : [PlayHistory].
 */
@Entity(
    tableName = "play_history",
    foreignKeys = [
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["id"],
            childColumns = ["song_id"],
            onDelete = ForeignKey.SET_DEFAULT,
        )
    ],
    indices = [
        Index(value = ["song_id"]),
        Index(value = ["played_at"]),
    ],
)
data class PlayHistoryEntity(

    /** ID auto-généré par Room. */
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    /**
     * FK vers songs(id).
     * Valeur par défaut -1 si la piste a été supprimée (SET_DEFAULT).
     */
    @ColumnInfo(name = "song_id", defaultValue = "-1")
    val songId: Long,

    /** Timestamp Unix (ms) du début de lecture. */
    @ColumnInfo(name = "played_at")
    val playedAt: Long = System.currentTimeMillis(),

    /**
     * Source de la lecture.
     * Stockée sous forme de String (nom de l'enum) pour lisibilité SQLite.
     * Valeurs valides : "MANUAL", "SHUFFLE", "SMART_SHUFFLE".
     *
     * @see PlayHistory.Source
     */
    @ColumnInfo(name = "source")
    val source: String,
) {
    companion object {
        /**
         * Construit une entité depuis une source typée [PlayHistory.Source].
         * Évite d'exposer le nom de l'enum en string dans les call-sites.
         */
        fun from(
            songId: Long,
            playedAt: Long = System.currentTimeMillis(),
            source: PlayHistory.Source,
        ) = PlayHistoryEntity(
            songId   = songId,
            playedAt = playedAt,
            source   = source.name,
        )
    }
}
