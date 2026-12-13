package com.fostiva.app.util

/**
 * Fostiva — Utilitaire : Formatage de durées
 *
 * Convertit des millisecondes en chaîne lisible pour l'interface utilisateur.
 *
 * Formats produits :
 *   - `"0:42"`   — moins d'une minute (m:ss)
 *   - `"3:45"`   — moins d'une heure  (m:ss)
 *   - `"1:02:34"` — une heure et plus  (h:mm:ss)
 *
 * Utilisé par :
 *   - `ProgressBar`     — temps écoulé et durée totale de la piste
 *   - `SongListItem`    — durée affichée dans les listes
 *   - `SongContextMenu` — informations complètes de la piste
 *
 * Design : objet singleton sans état — toutes les fonctions sont pures et
 * peuvent être appelées depuis n'importe quel thread ou Composable.
 */
object DurationFormatter {

    /**
     * Formate [millis] en chaîne lisible.
     *
     * Les valeurs négatives sont traitées comme zéro (`"0:00"`).
     *
     * @param millis Durée en millisecondes.
     * @return Chaîne formatée : `"m:ss"` ou `"h:mm:ss"`.
     */
    fun format(millis: Long): String {
        val totalSeconds = (millis.coerceAtLeast(0L) / 1000L).toInt()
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
     * Surcharge Int pour la compatibilité avec les APIs retournant des
     * durées en Int (ex : MediaStore, certaines versions de libVLC).
     *
     * @param millis Durée en millisecondes (Int).
     * @return Chaîne formatée identique à [format(Long)].
     */
    fun format(millis: Int): String = format(millis.toLong())

    /**
     * Formate la durée sous forme de deux composantes séparées, utile pour
     * l'accessibilité (content description TalkBack).
     *
     * Exemple : `"1 heure 2 minutes 34 secondes"` ou `"3 minutes 45 secondes"`.
     *
     * @param millis Durée en millisecondes.
     * @return Description verbale de la durée.
     */
    fun formatVerbose(millis: Long): String {
        val totalSeconds = (millis.coerceAtLeast(0L) / 1000L).toInt()
        val hours   = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60

        return buildString {
            if (hours > 0) append("$hours heure${if (hours > 1) "s" else ""} ")
            if (minutes > 0 || hours > 0) append("$minutes minute${if (minutes > 1) "s" else ""} ")
            append("$seconds seconde${if (seconds > 1) "s" else ""}")
        }.trim()
    }

    /**
     * Retourne `"0:00"` pour les durées nulles ou inconnues sans lever d'exception.
     * Pratique dans les Composables où la durée peut être `null` avant le chargement.
     */
    fun formatOrZero(millis: Long?): String = format(millis ?: 0L)
}
