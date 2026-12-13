package com.fostiva.app.data.model

/**
 * Fostiva — Modèle domaine : Enceinte réseau
 *
 * Constructor uses `id` and `ipAddress` as primary parameter names.
 * Legacy callers using named params `uuid` and `ip` must use `id` and `ipAddress`.
 * Computed aliases `uuid` and `ip` are provided for read-only access compatibility.
 *
 * NOTE on volume: stored as Int [0, 100]. Callers passing Float (e.g. 0.5f)
 * must convert: (floatVolume * 100).toInt()
 *
 * v2 — PORTS SONOS
 * [model] est renseigné par SpeakerDiscoveryService depuis /xml/device_description.xml
 * (ex. « Sonos Port (S23) »). [isPort] est vrai pour un Sonos Port / Connect : un composant
 * « source » (entrée ligne + sortie ligne vers un ampli), PAS une enceinte. L'UI le présente
 * à part et il n'est jamais proposé comme cible de diffusion du téléphone ni dans un groupe
 * d'enceintes ; il sert en revanche de SOURCE (entrée Aux) pour les enceintes.
 */
data class Speaker(
    val id: String,
    val name: String,
    val protocol: SpeakerProtocol,
    val ipAddress: String,
    val port: Int,
    val volume: Int = -1,
    val isActive: Boolean = false,
    val isGrouped: Boolean = false,
    val groupId: String? = null,
    val isGroupMaster: Boolean = false,
    val model: String = "",
    val lastSeenAt: Long = System.currentTimeMillis(),
) {
    /** Alias for [id] — compatibility with code that reads speaker.uuid */
    val uuid: String get() = id
    /** Alias for [ipAddress] — compatibility with code that reads speaker.ip */
    val ip: String get() = ipAddress

    /** Sonos Port / Connect (composant source avec entrée Aux) — voir en-tête. */
    val isPort: Boolean
        get() = PORT_REGEX.containsMatchIn(model) ||
                (model.contains("connect", ignoreCase = true) && !model.contains("amp", ignoreCase = true))

    private companion object {
        val PORT_REGEX = Regex("""\bport\b""", RegexOption.IGNORE_CASE)
    }
}

enum class SpeakerProtocol { SONOS, DLNA }