package com.fostiva.app.dj.stats.engine

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Page Statistiques : CORRECTIF D'ORIGINE (voir discussion — "beaucoup de
 * fichiers de logs comme si chaque entrée dans l'app était un redémarrage complet").
 *
 * Diagnostic confirmé par les logs du 6 septembre : le PROCESSUS ENTIER de
 * l'application est tué par le système plusieurs fois par jour (très probablement
 * gestion agressive batterie/mémoire de l'OS/du fabricant — l'analyse DJ IA tourne
 * en continu avec des calculs ML lourds, ce qui augmente la pression mémoire). À
 * chaque kill, TOUT l'état en mémoire de [com.fostiva.app.audio.FostivaMediaService]
 * (currentTrackSongId, position suivie, etc.) est perdu — et si un morceau était en
 * cours de lecture au moment du kill, sa transition de clôture ne sera JAMAIS
 * enregistrée : cette portion d'écoute disparaît silencieusement des statistiques.
 *
 * Cette classe persiste (SharedPreferences — survit à la mort du processus, contrairement
 * aux variables en mémoire) un instantané périodique du morceau en cours. Au redémarrage
 * du service, si un instantané "orphelin" est trouvé (jamais nettoyé par une transition
 * propre), on peut synthétiser un événement de récupération plutôt que de perdre cette
 * écoute — voir FostivaMediaService.onCreate().
 *
 * Persisté toutes les [PERSIST_INTERVAL_MS] seulement (pas à chaque tick de 500ms) pour
 * limiter l'usage disque — la donnée récupérée peut donc être en retard d'au plus cet
 * intervalle par rapport à la position réelle au moment du kill, largement acceptable
 * pour des morceaux de plusieurs minutes face à l'alternative (perte totale).
 */
@Singleton
class DanglingTrackStore @Inject constructor(@ApplicationContext context: Context) {

    data class DanglingTrack(
        val songId: Long,
        val positionMs: Long,
        val durationMs: Long,
        val playbackMode: String,
        val updatedAtMs: Long,
        /** Temps d'écoute réel cumulé au dernier instantané (voir DjEventEntity.listenedMs). */
        val listenedMs: Long = 0L,
    )

    companion object {
        const val PERSIST_INTERVAL_MS: Long = 8_000L

        private const val KEY_SONG_ID = "songId"
        private const val KEY_POSITION_MS = "positionMs"
        private const val KEY_DURATION_MS = "durationMs"
        private const val KEY_PLAYBACK_MODE = "playbackMode"
        private const val KEY_UPDATED_AT_MS = "updatedAtMs"
        private const val KEY_LISTENED_MS = "listenedMs"
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences("fostiva_dangling_track", Context.MODE_PRIVATE)

    fun save(songId: Long, positionMs: Long, durationMs: Long, playbackMode: String, listenedMs: Long = 0L) {
        prefs.edit()
            .putLong(KEY_SONG_ID, songId)
            .putLong(KEY_POSITION_MS, positionMs)
            .putLong(KEY_DURATION_MS, durationMs)
            .putString(KEY_PLAYBACK_MODE, playbackMode)
            .putLong(KEY_UPDATED_AT_MS, System.currentTimeMillis())
            .putLong(KEY_LISTENED_MS, listenedMs)
            .apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    /** null si rien n'est en attente (cas normal : dernière transition proprement clôturée). */
    fun read(): DanglingTrack? {
        val songId = prefs.getLong(KEY_SONG_ID, -1L)
        if (songId <= 0L) return null
        return DanglingTrack(
            songId = songId,
            positionMs = prefs.getLong(KEY_POSITION_MS, 0L),
            durationMs = prefs.getLong(KEY_DURATION_MS, 0L),
            playbackMode = prefs.getString(KEY_PLAYBACK_MODE, "OFF") ?: "OFF",
            updatedAtMs = prefs.getLong(KEY_UPDATED_AT_MS, 0L),
            listenedMs = prefs.getLong(KEY_LISTENED_MS, 0L),
        )
    }
}