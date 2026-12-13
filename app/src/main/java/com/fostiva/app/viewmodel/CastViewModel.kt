package com.fostiva.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.R
import com.fostiva.app.cast.CastBridge
import com.fostiva.app.cast.CastStatus
import com.fostiva.app.cast.CastVolumeController
import com.fostiva.app.cast.SonosGroupManager
import com.fostiva.app.cast.UPnPController
import com.fostiva.app.data.model.Speaker
import com.fostiva.app.data.model.SpeakerGroup
import com.fostiva.app.data.model.SpeakerProtocol
import com.fostiva.app.data.repository.CastRepository
import com.fostiva.app.i18n.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * Fostiva — CastViewModel v5
 *
 * v5 — Choisir UNE enceinte d'un groupe dissout ce groupe (voir CastBridge.dissolveGroup) : le ViewModel transmet
 *      la composition du groupe puis rafraîchit la topologie affichée.
 *
 * v4 — PORT = SORTIE COMME LES AUTRES + ENTRÉE AUX CORRIGÉE
 *  - Un Sonos Port peut de nouveau être choisi comme sortie du téléphone et mis dans un groupe
 *    (selectSpeaker ne le refuse plus).
 *  - [playLineIn] : le PORT est le coordinateur du groupe (Sonos ne joue pas l'entrée ligne d'un
 *    non-coordinateur — échec du 25/10) : SonosGroupManager.prepareLineInGroup fait rejoindre le
 *    Port par les enceintes choisies (aucune enceinte = le Port seul), puis CastBridge.startLineIn
 *    lance l'entrée du Port.
 *  - [updateGroup] sur le groupe de l'entrée Aux : si le Port y reste, la diffusion continue sans
 *    coupure (cible mise à jour) ; s'il en est retiré, retour au mode normal.
 *
 * Fostiva — CastViewModel v3
 *
 * Gestion des enceintes Wi-Fi, des groupes Sonos, des volumes et de l'entrée Aux des Ports.
 *
 * v3 — GROUPES, VOLUMES ET ENTRÉE AUX (100 % LOCAL)
 *  - createGroup / updateGroup / dissolveGroup passent par SonosGroupManager v6 (UPnP local :
 *    x-rincon: / BecomeCoordinatorOfStandaloneGroup / GroupRenderingControl). Plus de compte
 *    Sonos ni d'API Cloud. Après CHAQUE opération, la topologie réelle est relue
 *    (CastRepository.refreshTopology) : l'UI reflète l'état réel des enceintes.
 *  - Volume de groupe : [setGroupMasterVolume] (GroupRenderingControl sur le coordinateur).
 *    Volume d'une enceinte du groupe : [setSpeakerVolume] (RenderingControl sur l'enceinte) →
 *    permet de rééquilibrer les pièces ; le volume moyen du groupe est recalculé ensuite.
 *  - [playLineIn] : diffuse l'entrée Aux d'un Port Sonos sur une enceinte ou un ensemble
 *    d'enceintes (groupées automatiquement). Un Port n'est jamais sélectionnable comme sortie
 *    du téléphone ([selectSpeaker] le refuse).
 *  - [groupBusy] : libellé de l'opération de groupe en cours (null = aucune) ;
 *    [pendingGroupCreation] est conservé (dérivé) pour compatibilité.
 *
 * v2 (rappel) : selectSpeaker() déclenche la vraie diffusion via CastBridge (SetAVTransportURI +
 * Play), et castStatus reflète l'état réel (Idle / Ready / Connecting / Casting / Error).
 */
@HiltViewModel
class CastViewModel @Inject constructor(
    private val castRepository   : CastRepository,
    private val castBridge       : CastBridge,
    private val sonosGroupManager: SonosGroupManager,
    private val upnpController   : UPnPController,
) : ViewModel() {

    companion object {
        private const val TIMEOUT_MS = 5_000L
        /** Délai laissé à Sonos pour que la topologie reflète une opération de groupe. */
        private const val TOPOLOGY_SETTLE_MS = 1_200L
    }

    // ── Découverte ────────────────────────────────────────────────────

    val speakers: StateFlow<List<Speaker>> = castRepository.speakers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), emptyList())

    val groups: StateFlow<List<SpeakerGroup>> = castRepository.groups
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), emptyList())

    /** Observé depuis SpeakerDiscoveryService via CastRepository. */
    val isDiscovering: StateFlow<Boolean> = castRepository.isDiscovering
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), false)

    // ── Sortie active ─────────────────────────────────────────────────

    private val _activeSpeaker = MutableStateFlow<Speaker?>(null)
    val activeSpeaker: StateFlow<Speaker?> = _activeSpeaker.asStateFlow()

    private val _activeGroup = MutableStateFlow<SpeakerGroup?>(null)
    val activeGroup: StateFlow<SpeakerGroup?> = _activeGroup.asStateFlow()

    val activeSpeakerId: StateFlow<String?> = _activeSpeaker
        .map { it?.id }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), null)

    /**
     * Identifiant du groupe actif : on utilise l'UUID du COORDINATEUR (stable) et non l'ID de groupe
     * Sonos (« RINCON_…:1234 », qui change à chaque modification de composition).
     */
    val activeGroupId: StateFlow<String?> = _activeGroup
        .map { it?.coordinator?.id }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), null)

    /** Port dont l'entrée Aux est diffusée (null = aucun). */
    val lineInPortId: StateFlow<String?> = castBridge.lineInPort
        .map { it?.id }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), null)

    /** Statut de diffusion temps réel depuis CastBridge. */
    val castStatus: StateFlow<CastStatus> = castBridge.castStatus
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), CastStatus.Idle)

    val isCasting: StateFlow<Boolean> = castStatus
        .map { it is CastStatus.Casting }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), false)

    val isConnecting: StateFlow<Boolean> = castStatus
        .map { it is CastStatus.Connecting }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), false)

    // ── Volumes ───────────────────────────────────────────────────────

    private val _speakerVolumes = MutableStateFlow<Map<String, Int>>(emptyMap())
    val speakerVolumes: StateFlow<Map<String, Int>> = _speakerVolumes.asStateFlow()

    private val _masterGroupVolume = MutableStateFlow(50)
    val masterGroupVolume: StateFlow<Int> = _masterGroupVolume.asStateFlow()

    // ── Erreurs ───────────────────────────────────────────────────────

    private val _error = MutableStateFlow<UiText?>(null)
    val error: StateFlow<UiText?> = _error.asStateFlow()

    /** Erreur Wi-Fi exposée depuis CastRepository (pas sur le bon réseau, etc.). */
    val wifiError: StateFlow<UiText?> = castRepository.wifiError
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), null)

    // ── Opération de groupe en cours ──────────────────────────────────

    private val _groupBusy = MutableStateFlow<UiText?>(null)
    /** Libellé de l'opération de groupe / entrée Aux en cours (null = aucune). */
    val groupBusy: StateFlow<UiText?> = _groupBusy.asStateFlow()

    /** Compatibilité : vrai pendant toute opération de groupe. */
    val pendingGroupCreation: StateFlow<Boolean> = _groupBusy
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), false)

    /** true entre la demande d'entrée Aux et son démarrage effectif (sert à gérer un échec de démarrage). */
    @Volatile private var lineInRequested = false

    private fun clearActiveSelection() {
        _activeSpeaker.value = null
        _activeGroup.value   = null
        castRepository.clearActiveOutput()
    }

    // ── Init ──────────────────────────────────────────────────────────

    init {
        refreshSpeakers()

        // Observer CastBridge : erreurs remontées à l'UI, et sélection réinitialisée quand la sortie prend fin
        // (arrêt demandé par le service — ex. lancement d'un morceau pendant l'entrée Aux —, échec de l'entrée Aux…)
        viewModelScope.launch {
            castStatus.collect { status ->
                when (status) {
                    is CastStatus.Error -> {
                        _error.value = status.message
                        if (lineInRequested && castBridge.lineInPort.value == null) {
                            // L'entrée Aux n'a pas démarré : le mode normal est rétabli, on retire la sélection affichée
                            lineInRequested = false
                            clearActiveSelection()
                        }
                    }
                    is CastStatus.Casting -> lineInRequested = false
                    is CastStatus.Idle    -> clearActiveSelection()
                    else -> Unit
                }
            }
        }
    }

    // ── Découverte ────────────────────────────────────────────────────

    fun refreshSpeakers() {
        castRepository.stopDiscovery()
        castRepository.startDiscovery()
    }

    // ── Sélection sortie ──────────────────────────────────────────────

    /** Sélectionne une enceinte individuelle comme sortie Wi-Fi (elle joue SEULE). */
    fun selectSpeaker(speaker: Speaker) {
        Timber.d("selectSpeaker → ${speaker.name} @ ${speaker.ipAddress}:${speaker.port}")
        // v5 : si l'enceinte appartient à un groupe, ce groupe est DISSOUS (aucun demi-groupe laissé derrière) ;
        // la topologie affichée est rafraîchie une fois la dissolution terminée.
        val members = castRepository.groups.value
            .firstOrNull { g -> g.allSpeakers.any { it.id == speaker.id } }
            ?.allSpeakers.orEmpty()
        _activeSpeaker.value = speaker
        _activeGroup.value   = null
        castRepository.selectSpeaker(speaker)
        castBridge.setActiveSpeaker(speaker, members)
        if (members.size > 1) {
            viewModelScope.launch {
                castBridge.awaitGroupDissolved()
                delay(TOPOLOGY_SETTLE_MS)
                castRepository.refreshTopology()
            }
        }
    }

    /** Sélectionne un groupe Sonos comme sortie multiroom (envoi au coordinateur). */
    fun selectGroup(group: SpeakerGroup) {
        Timber.d("selectGroup → ${group.displayName}")
        _activeGroup.value   = group
        _activeSpeaker.value = null
        castRepository.selectGroup(group)
        castBridge.setActiveGroup(group)
    }

    /** Désélectionne la sortie Wi-Fi (retour au haut-parleur local) ; Stop envoyé aux enceintes. */
    fun deselectOutput() {
        Timber.d("deselectOutput")
        _activeSpeaker.value = null
        _activeGroup.value   = null
        castRepository.clearActiveOutput()
        castBridge.clearOutput()
    }

    // Alias pour compatibilité avec le code existant
    fun deselectSpeaker() = deselectOutput()

    // ── Volume ────────────────────────────────────────────────────────

    /**
     * Volume d'UNE enceinte (RenderingControl). Fonctionne aussi pour une enceinte membre d'un groupe :
     * c'est ce qui permet de rééquilibrer les pièces. Le volume moyen du groupe est recalculé ensuite.
     */
    fun setSpeakerVolume(speaker: Speaker, volume: Int) {
        val clamped = volume.coerceIn(0, 100)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                when (speaker.protocol) {
                    SpeakerProtocol.DLNA  ->
                        upnpController.setVolume(speaker.ipAddress, speaker.port, clamped)
                    SpeakerProtocol.SONOS ->
                        upnpController.setVolume(speaker.ipAddress, UPnPController.DEFAULT_UPNP_PORT, clamped)
                }
                _speakerVolumes.value = _speakerVolumes.value + (speaker.id to clamped)
                castRepository.updateSpeakerVolume(speaker.id, clamped)
                // Relit le volume réel et recalcule la moyenne des groupes concernés
                castRepository.refreshVolumes(listOf(speaker.ipAddress))
            }.onFailure {
                Timber.e(it, "setSpeakerVolume échoué pour ${speaker.name}")
                _error.value = UiText.res(R.string.cast_vm_volume_error, it.message ?: "")
            }
        }
    }

    /** Volume du GROUPE (0–100) : Sonos répartit proportionnellement sur les membres. */
    fun setGroupMasterVolume(group: SpeakerGroup, volume: Int) {
        val clamped = volume.coerceIn(0, 100)
        viewModelScope.launch(Dispatchers.IO) {
            val ok = sonosGroupManager.setGroupVolume(group, clamped)
            if (ok) {
                _masterGroupVolume.value = clamped
                castRepository.updateGroupVolume(group.groupId, clamped / 100f)
                // Les volumes individuels ont changé proportionnellement : on les relit
                castRepository.refreshVolumes(group.allSpeakers.map { it.ipAddress })
            } else {
                _error.value = UiText.res(R.string.cast_vm_group_volume_error, group.coordinator.name)
            }
        }
    }

    // ── Gestion des groupes Sonos (UPnP local) ────────────────────────

    /** Exécute une opération de groupe avec libellé d'occupation ; garantit la remise à null. */
    private fun runGroupOperation(label: UiText, block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            _groupBusy.value = label
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Opération de groupe échouée")
                _error.value = e.message?.let { UiText.raw(it) } ?: UiText.res(R.string.cast_vm_unknown_error)
            } finally {
                _groupBusy.value = null
            }
        }
    }

    /** Message d'erreur lisible à partir d'un résultat d'opération de groupe. */
    private fun reportFailure(result: SonosGroupManager.GroupResult, what: UiText) {
        if (result.ok) return
        _error.value = result.message ?: UiText.res(
            R.string.cast_vm_failure, what,
            result.failures.joinToString().ifBlank { null }?.let { UiText.raw(it) } ?: UiText.res(R.string.cast_vm_one_speaker),
        )
    }

    /**
     * Crée un groupe : la 1re enceinte sélectionnée en est le coordinateur.
     * @param masterVolume volume du groupe (0–100) ou null pour conserver les volumes actuels.
     */
    fun createGroup(selected: List<Speaker>, masterVolume: Int? = null) {
        runGroupOperation(UiText.res(R.string.cast_vm_busy_creating)) {
            val result = sonosGroupManager.createGroup(selected, castRepository.speakers.value, masterVolume)
            reportFailure(result, UiText.res(R.string.cast_vm_what_create))
            delay(TOPOLOGY_SETTLE_MS)
            castRepository.refreshTopology()

            val coordId  = selected.firstOrNull()?.id
            val newGroup = castRepository.groups.value.firstOrNull { it.coordinator.id == coordId }
            if (newGroup != null) {
                Timber.i("Groupe créé : '${newGroup.displayName}' (${newGroup.groupId})")
                selectGroup(newGroup)   // comme avant : la sortie bascule sur le nouveau groupe
            } else if (result.ok) {
                _error.value = UiText.res(R.string.cast_vm_group_pending)
            }
        }
    }

    /** Modifie la composition d'un groupe (ajouts / retraits) et/ou son volume. */
    fun updateGroup(group: SpeakerGroup, newMembers: List<Speaker>, masterVolume: Int? = null) {
        runGroupOperation(UiText.res(R.string.cast_vm_busy_updating)) {
            val wasActive = _activeGroup.value?.coordinator?.id == group.coordinator.id
            val result = sonosGroupManager.updateGroup(group, newMembers, castRepository.speakers.value, masterVolume)
            reportFailure(result, UiText.res(R.string.cast_vm_what_update))
            delay(TOPOLOGY_SETTLE_MS)
            castRepository.refreshTopology()

            if (wasActive) {
                val lineInPort = castBridge.lineInPort.value
                if (lineInPort != null) {
                    // Groupe de l'entrée Aux : on continue si le Port y reste, sinon retour au mode normal
                    if (newMembers.any { it.id == lineInPort.id }) {
                        val refreshed = castRepository.groups.value.firstOrNull { it.coordinator.id == lineInPort.id }
                        val live = castRepository.speakers.value.firstOrNull { it.id == lineInPort.id } ?: lineInPort
                        castBridge.updateLineInTarget(
                            CastVolumeController.VolumeTarget(
                                coordinator = live,
                                isGroup     = refreshed != null,
                                groupId     = refreshed?.groupId,
                                memberIps   = refreshed?.allSpeakers?.map { it.ipAddress } ?: listOf(live.ipAddress),
                            )
                        )
                        if (refreshed != null) {
                            _activeGroup.value = refreshed; _activeSpeaker.value = null
                            castRepository.selectGroup(refreshed)
                        }
                    } else {
                        Timber.i("Le Port '${lineInPort.name}' a été retiré du groupe de l'entrée Aux → retour au mode normal")
                        deselectOutput()
                    }
                } else {
                    val coordId = newMembers.firstOrNull()?.id ?: group.coordinator.id
                    val refreshed = castRepository.groups.value.firstOrNull { it.coordinator.id == coordId }
                    if (refreshed != null) selectGroup(refreshed) else deselectOutput()
                }
            }
        }
    }

    /** Dissout le groupe : chaque membre redevient autonome. Si c'était la sortie active, retour au téléphone. */
    fun dissolveGroup(group: SpeakerGroup) {
        runGroupOperation(UiText.res(R.string.cast_vm_busy_dissolving)) {
            val wasActive = _activeGroup.value?.coordinator?.id == group.coordinator.id
            if (wasActive) deselectOutput()     // Stop envoyé AVANT que la composition ne change
            val result = sonosGroupManager.dissolveGroup(group)
            reportFailure(result, UiText.res(R.string.cast_vm_what_dissolve))
            delay(TOPOLOGY_SETTLE_MS)
            castRepository.refreshTopology()
        }
    }

    // ── Entrée Aux d'un Port ──────────────────────────────────────────

    /**
     * Diffuse l'entrée Aux du [port] sur [targets] (peut être vide : le Port joue alors seul).
     * Le PORT est le coordinateur : les enceintes choisies le rejoignent, puis il joue sa propre
     * entrée (Sonos ne sait pas jouer l'entrée ligne d'un non-coordinateur comme source d'un groupe).
     * Remplace la diffusion du téléphone ; le retour au mode normal est automatique (arrêt, groupe
     * dissous, erreur).
     */
    fun playLineIn(port: Speaker, targets: List<Speaker>) {
        if (!port.isPort) {
            _error.value = UiText.res(R.string.cast_vm_not_a_port, port.name)
            return
        }
        runGroupOperation(UiText.res(R.string.cast_vm_busy_line_in)) {
            val others = targets.filter { it.id != port.id }
            val result = sonosGroupManager.prepareLineInGroup(port, others, castRepository.speakers.value)
            reportFailure(result, UiText.res(R.string.cast_vm_what_line_in))
            if (result.failures.contains(port.name)) return@runGroupOperation   // le Port lui-même est injoignable

            delay(TOPOLOGY_SETTLE_MS)
            castRepository.refreshTopology()

            val live  = castRepository.speakers.value.firstOrNull { it.id == port.id } ?: port
            val group = if (others.isNotEmpty())
                castRepository.groups.value.firstOrNull { it.coordinator.id == port.id } else null
            val target = CastVolumeController.VolumeTarget(
                coordinator = live,
                isGroup     = group != null,
                groupId     = group?.groupId,
                memberIps   = group?.allSpeakers?.map { it.ipAddress } ?: listOf(live.ipAddress),
            )

            // L'interface reflète la nouvelle sortie
            if (group != null) {
                _activeGroup.value = group; _activeSpeaker.value = null
                castRepository.selectGroup(group)
            } else {
                _activeSpeaker.value = live; _activeGroup.value = null
                castRepository.selectSpeaker(live)
            }
            lineInRequested = true
            castBridge.startLineIn(port, live, target)
        }
    }

    // ── Commandes UPnP directes (debug / contrôle manuel) ─────────────

    fun upnpPlay() {
        val speaker = _activeSpeaker.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { upnpController.play(speaker.ipAddress, speaker.port) }
                .onFailure { _error.value = it.message?.let { m -> UiText.raw(m) } }
        }
    }

    fun upnpPause() {
        val speaker = _activeSpeaker.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { upnpController.pause(speaker.ipAddress, speaker.port) }
                .onFailure { _error.value = it.message?.let { m -> UiText.raw(m) } }
        }
    }

    fun upnpStop() {
        val speaker = _activeSpeaker.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { upnpController.stop(speaker.ipAddress, speaker.port) }
                .onFailure { _error.value = it.message?.let { m -> UiText.raw(m) } }
        }
    }

    fun clearError() { _error.value = null }

    override fun onCleared() {
        super.onCleared()
        // NE PAS appeler clearOutput() ici : la diffusion doit continuer
        // même si l'UI est détruite (navigation vers une autre page).
    }
}