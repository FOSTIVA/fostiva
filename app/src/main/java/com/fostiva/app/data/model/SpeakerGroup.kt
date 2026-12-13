package com.fostiva.app.data.model

/**
 * Fostiva — Modèle domaine : Groupe multiroom Sonos
 */
data class SpeakerGroup(
    val groupId: String?,
    val coordinator: Speaker,
    val members: List<Speaker>,
    // Changed from Int to Float to match SonosGroupManager usage (0.0–1.0 range)
    val masterVolume: Float = 0.5f,
    val isActive: Boolean = false,
) {
    val allSpeakers: List<Speaker> get() = listOf(coordinator) + members
    val size: Int get() = allSpeakers.size
    val displayName: String get() = allSpeakers.joinToString(" · ") { it.name }
}