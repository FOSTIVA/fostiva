package com.fostiva.app.audio

/**
 * Événement de changement de morceau publié par [FostivaMediaService.trackEvents] (minuteur d'arrêt par nombre de morceaux).
 */
sealed interface TrackEvent {
    /** Un morceau démarre ([repeated] = simple répétition du morceau qui vient de finir, RepeatMode.ONE). */
    data class SongStarted(val songId: Long, val repeated: Boolean) : TrackEvent

    /** La lecture s'arrête faute de morceau suivant (fin de file, ou « suivant » sur le dernier morceau). */
    data object QueueEnded : TrackEvent
}