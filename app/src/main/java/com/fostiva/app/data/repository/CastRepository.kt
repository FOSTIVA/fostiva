package com.fostiva.app.data.repository

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import timber.log.Timber
import com.fostiva.app.R
import com.fostiva.app.cast.SpeakerDiscoveryService
import com.fostiva.app.cast.SpeakerStateCache
import com.fostiva.app.data.model.Speaker
import com.fostiva.app.data.model.SpeakerGroup
import com.fostiva.app.i18n.UiText
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — CastRepository v8
 *
 * v8 — 100 % LOCAL
 *  - Suppression de la synchronisation Sonos Cloud (7 s après la découverte, sans compte Sonos
 *    elle échouait à chaque fois) et de la dépendance à SonosGroupManager : la topologie et les
 *    volumes viennent uniquement de SpeakerDiscoveryService (UPnP local).
 *  - [refreshTopology] / [refreshVolumes] / [updateGroupVolume] : relecture ciblée de l'état réel
 *    après une opération de groupe ou de volume (sans SSDP, sans vider les listes).
 *  - [updateGroups] REMPLACE désormais la liste (avant : fostiva qui conservait indéfiniment les
 *    groupes dissous).
 *
 * v7 (rappel)
 *  1. Vérification Wi-Fi avant découverte (liste vide + message clair hors Wi-Fi).
 *  2. Cache vidé à chaque startDiscovery() (plus d'enceintes périmées).
 *  3. isDiscovering exposé depuis SpeakerDiscoveryService.
 */
@Singleton
class CastRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val discoveryService  : SpeakerDiscoveryService,
    private val stateCache        : SpeakerStateCache,
) {
    private val TAG   = "CastRepository"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _speakers = MutableStateFlow<List<Speaker>>(emptyList())
    val speakers: StateFlow<List<Speaker>> = _speakers.asStateFlow()

    private val _groups = MutableStateFlow<List<SpeakerGroup>>(emptyList())
    val groups: StateFlow<List<SpeakerGroup>> = _groups.asStateFlow()

    private val _activeSpeaker = MutableStateFlow<Speaker?>(null)
    val activeSpeaker: StateFlow<Speaker?> = _activeSpeaker.asStateFlow()

    private val _activeGroup = MutableStateFlow<SpeakerGroup?>(null)
    val activeGroup: StateFlow<SpeakerGroup?> = _activeGroup.asStateFlow()

    private val _wifiError = MutableStateFlow<UiText?>(null)
    val wifiError: StateFlow<UiText?> = _wifiError.asStateFlow()

    /** Propage l'état de découverte depuis SpeakerDiscoveryService. */
    val isDiscovering: StateFlow<Boolean> = discoveryService.isDiscovering

    init {
        // Écouter les mises à jour temps réel de la découverte
        discoveryService.speakers.onEach { discovered ->
            _speakers.value = discovered
        }.launchIn(scope)

        discoveryService.groups.onEach { discovered ->
            _groups.value = discovered
        }.launchIn(scope)
    }

    // ── Découverte ────────────────────────────────────────────────────

    fun startDiscovery() {
        scope.launch {
            if (!isOnWifi()) {
                Timber.tag(TAG).w("Pas de Wi-Fi — découverte annulée")
                _wifiError.value = UiText.res(R.string.cast_wifi_connect_hint)
                _speakers.value  = emptyList()
                _groups.value    = emptyList()
                return@launch
            }
            _wifiError.value = null

            stateCache.clearAll()
            _speakers.value = emptyList()
            _groups.value   = emptyList()

            discoveryService.startDiscovery()
        }
    }

    fun stopDiscovery() = discoveryService.stopDiscovery()

    /** Relit topologie + volumes + modèles sur les IP connues (après une opération de groupe). */
    suspend fun refreshTopology(): Boolean = discoveryService.refreshTopology()

    /** Relit les volumes de ces IP (après un changement de volume de groupe). */
    suspend fun refreshVolumes(ips: Collection<String>) = discoveryService.refreshVolumes(ips)

    // ── Sélection ─────────────────────────────────────────────────────

    fun selectSpeaker(speaker: Speaker) {
        _activeSpeaker.value = speaker; _activeGroup.value = null
    }
    fun selectGroup(group: SpeakerGroup) {
        _activeGroup.value = group; _activeSpeaker.value = null
    }
    fun clearActiveOutput() {
        _activeSpeaker.value = null; _activeGroup.value = null
    }

    // ── Mutations ─────────────────────────────────────────────────────

    fun updateGroups(newGroups: List<SpeakerGroup>) {
        _groups.value = newGroups
        scope.launch { stateCache.saveGroups(newGroups) }
    }

    fun updateSpeakerVolume(speakerId: String, volume: Int) {
        _speakers.value = _speakers.value.map {
            if (it.id == speakerId) it.copy(volume = volume) else it
        }
        val ip = _speakers.value.firstOrNull { it.id == speakerId }?.ipAddress ?: return
        discoveryService.updateSpeakerVolume(ip, volume)
    }

    fun updateGroupVolume(groupId: String?, volume: Float) =
        discoveryService.updateGroupVolume(groupId, volume)

    // ── Helpers ───────────────────────────────────────────────────────

    private fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps    = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }
}