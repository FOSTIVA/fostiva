package com.fostiva.app.data.model

/**
 * Fostiva — Modèle domaine : État du lecteur
 */
sealed class PlaybackState {

    data object Idle : PlaybackState()

    data class Playing(
        val song: Song,
        override val positionMs: Long,
        override val durationMs: Long,
        val shuffleMode: ShuffleMode,
        val repeatMode: RepeatMode,
    ) : PlaybackState()

    data class Paused(
        val song: Song,
        override val positionMs: Long,
        override val durationMs: Long,
        val shuffleMode: ShuffleMode,
        val repeatMode: RepeatMode,
    ) : PlaybackState()

    data class Error(
        val song: Song?,
        val message: String,
    ) : PlaybackState()

    val currentSong: Song?
        get() = when (this) {
            is Playing -> song
            is Paused  -> song
            is Error   -> song
            is Idle    -> null
        }

    val isPlaying: Boolean get() = this is Playing

    open val positionMs: Long
        get() = when (this) {
            is Playing -> positionMs
            is Paused  -> positionMs
            else       -> 0L
        }

    open val durationMs: Long
        get() = when (this) {
            is Playing -> durationMs
            is Paused  -> durationMs
            else       -> 0L
        }

    val progress: Float
        get() {
            val dur = durationMs
            return if (dur > 0) positionMs.toFloat() / dur else 0f
        }
}

enum class ShuffleMode { OFF, ON, SMART }

enum class RepeatMode { OFF, ONE, ALL }