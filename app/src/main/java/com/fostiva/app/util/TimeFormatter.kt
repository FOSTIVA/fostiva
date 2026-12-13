package com.fostiva.app.util

import java.util.concurrent.TimeUnit

/**
 * Fostiva — Utilitaire : Formatage du temps
 *
 * Fonctions pures, sans dépendance Android — testables en JVM.
 *
 * Utilisé dans :
 *   - [PlayerScreen] : barre de progression (0:00 / 3:45)
 *   - [SongListItem] : durée de la piste
 *   - [PlaylistSummaryCard] : durée totale
 *   - [HistoryScreen] : "Il y a 3 min"
 */
object TimeFormatter {

    // ── Durée ─────────────────────────────────────────────────────────

    /**
     * Formate une durée en millisecondes en chaîne "M:SS" ou "H:MM:SS".
     *
     * Exemples :
     *   - 0        → "0:00"
     *   - 65_000   → "1:05"
     *   - 3_723_000 → "1:02:03"
     *
     * @param ms Durée en millisecondes. Les valeurs négatives retournent "0:00".
     */
    fun formatDuration(ms: Long): String {
        if (ms <= 0) return "0:00"

        val totalSeconds = ms / 1000
        val hours   = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60

        return if (hours > 0) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }

    /**
     * Formate une durée totale de playlist en texte lisible.
     *
     * Exemples :
     *   - 2_700_000   → "45 min"
     *   - 5_400_000   → "1 h 30 min"
     *   - 90_000_000  → "25 h"
     */
    fun formatPlaylistDuration(ms: Long): String {
        if (ms <= 0) return "0 min"

        val totalMinutes = ms / 60_000
        val hours   = totalMinutes / 60
        val minutes = totalMinutes % 60

        return when {
            hours == 0L           -> "$minutes min"
            minutes == 0L         -> "$hours h"
            else                  -> "$hours h $minutes min"
        }
    }

    /**
     * Formate une taille en octets en chaîne lisible.
     *
     * Exemples :
     *   - 512           → "512 o"
     *   - 1_048_576     → "1,0 Mo"
     *   - 52_428_800    → "50,0 Mo"
     */
    fun formatFileSize(bytes: Long): String {
        return when {
            bytes < 1_024L              -> "$bytes o"
            bytes < 1_048_576L          -> "%.1f Ko".format(bytes / 1_024f)
            bytes < 1_073_741_824L      -> "%.1f Mo".format(bytes / 1_048_576f)
            else                        -> "%.2f Go".format(bytes / 1_073_741_824f)
        }
    }

    /**
     * Formate une fréquence d'échantillonnage en kHz.
     *
     * Exemples :
     *   - 44100 → "44,1 kHz"
     *   - 48000 → "48,0 kHz"
     */
    fun formatSampleRate(hz: Int): String {
        return "%.1f kHz".format(hz / 1_000f)
    }

    /**
     * Formate un débit binaire.
     *
     * Exemples :
     *   - 320 → "320 kbps"
     *   - 0   → "—"
     */
    fun formatBitrate(kbps: Int): String {
        return if (kbps > 0) "$kbps kbps" else "—"
    }

    /**
     * Formate un timestamp Unix en temps relatif humain.
     *
     * Exemples :
     *   - < 60 s    → "À l'instant"
     *   - < 60 min  → "Il y a 5 min"
     *   - < 24 h    → "Il y a 3 h"
     *   - sinon     → "Il y a 2 j"
     *
     * @param timestamp Timestamp Unix en millisecondes.
     * @param now       Référence temporelle (défaut : now). Injecté pour les tests.
     */
    fun formatRelativeTime(timestamp: Long, now: Long = System.currentTimeMillis()): String {
        val diff = now - timestamp
        return when {
            diff < 60_000L                              -> "À l'instant"
            diff < TimeUnit.HOURS.toMillis(1)           -> "Il y a ${diff / 60_000} min"
            diff < TimeUnit.DAYS.toMillis(1)            -> "Il y a ${diff / TimeUnit.HOURS.toMillis(1)} h"
            else                                        -> "Il y a ${diff / TimeUnit.DAYS.toMillis(1)} j"
        }
    }

    /**
     * Formate un BPM avec une décimale.
     *
     * Exemples :
     *   - 128.0 → "128,0 BPM"
     *   - 0f    → "—"
     */
    fun formatBpm(bpm: Float): String {
        return if (bpm > 0f) "%.1f BPM".format(bpm) else "—"
    }
}
