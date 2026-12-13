package com.fostiva.app.dj.transition

/**
 * Extrait de PCM STÉRÉO (float, [-1, 1]) lu dans un fichier PCM du cache F-Mix.
 * [startMs] est l'instant (repère du WAV, donc EXACT : numéro d'échantillon / fréquence) du premier échantillon.
 *
 * Historique : cette classe vivait dans StereoWindowDecoder.kt (supprimé : plus aucun décodage « par fenêtre » avec
 * seek MP3 imprécis — voir [MixPcmDecoder] qui décode séquentiellement depuis 0).
 */
class StereoAudioWindow(
    val left: FloatArray,
    val right: FloatArray,
    val sampleRate: Int,
    val startMs: Double,
) {
    val frames: Int get() = left.size
    val endMs: Double get() = startMs + frames * 1000.0 / sampleRate
    fun msToFrame(fileMs: Double): Double = (fileMs - startMs) * sampleRate / 1000.0
    fun frameToMs(frame: Double): Double = startMs + frame * 1000.0 / sampleRate
}