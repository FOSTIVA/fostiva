package com.fostiva.app.cast

import com.fostiva.app.R
import com.fostiva.app.data.model.Speaker
import com.fostiva.app.data.model.SpeakerGroup
import com.fostiva.app.i18n.UiText
import kotlinx.coroutines.delay
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — SonosGroupManager v6 (100 % LOCAL, UPnP)
 *
 * ════════════════════════════════════════════════════════════════════
 * v6 — LA CRÉATION DE GROUPES PASSE ENFIN PAR LE RÉSEAU LOCAL
 * ════════════════════════════════════════════════════════════════════
 * AVANT (v5) : créer / modifier / dissoudre un groupe et régler son volume passaient par
 * l'API Sonos CLOUD (OAuth, token, household). L'application étant 100 % hors ligne, aucun
 * compte n'est configuré → aucune commande ne partait jamais vers les enceintes
 * (« Impossible de créer le groupe. Vérifiez votre compte Sonos. »). Dans les logs, on ne
 * voyait d'ailleurs aucun « x-rincon: » envoyé.
 *
 * MAINTENANT : uniquement des commandes UPnP directes sur le port 1400 des enceintes,
 * exactement comme le fait l'app Sonos / SoCo :
 *  - REJOINDRE un groupe : SetAVTransportURI « x-rincon:<UUID du coordinateur> » envoyé au
 *    membre ([UPnPController.joinGroup]).
 *  - QUITTER un groupe   : BecomeCoordinatorOfStandaloneGroup envoyé au membre
 *    ([UPnPController.becomeStandaloneCoordinator]).
 *  - VOLUME DE GROUPE    : GroupRenderingControl.SetGroupVolume envoyé au COORDINATEUR
 *    (Sonos répartit proportionnellement sur les membres).
 *  - VOLUME D'UNE ENCEINTE DU GROUPE : RenderingControl.SetVolume sur l'enceinte
 *    (UPnPController.setVolume — utilisé directement par l'UI, pas par ce manager).
 *
 * Après chaque opération, l'appelant (CastViewModel) relit la topologie réelle via
 * CastRepository.refreshTopology() : l'UI reflète toujours l'état RÉEL des enceintes
 * (plus de liste « fusionnée » qui gardait des groupes dissous).
 *
 * v6.1 — PORTS : un Sonos Port est une sortie comme une autre (il peut être membre ou
 * coordinateur d'un groupe). [prepareLineInGroup] prépare la diffusion de son ENTRÉE AUX :
 * Sonos ne sait pas jouer l'entrée ligne d'un appareil NON coordinateur comme source d'un
 * groupe (log du 25/10 : SetAVTransportURI « x-rincon-stream: » accepté par « Salle TV 2 » mais
 * CurrentURI vide, STOPPED, puis Play → UPnP 701). La seule méthode fiable : le PORT est le
 * coordinateur du groupe et joue SA PROPRE entrée ; les enceintes choisies le rejoignent.
 *
 * Toutes les opérations sont loggées (catégorie CAST) : le fichier de logs suffit à
 * reconstituer chaque étape (qui a rejoint qui, qui a quitté, quel volume).
 */
@Singleton
class SonosGroupManager @Inject constructor(
    private val upnpController: UPnPController,
    private val djLogger      : com.fostiva.app.dj.util.DjLogger,
) {
    private val TAG    = "SonosGroupManager"
    private val netLog = CastLog(djLogger, TAG)

    /** Résultat d'une opération de groupe : ok = tout s'est bien passé ; failures = noms des enceintes en échec. */
    data class GroupResult(val ok: Boolean, val failures: List<String> = emptyList(), val message: UiText? = null)

    // ── Création ──────────────────────────────────────────────────────

    /**
     * Crée un groupe : la 1re enceinte de [speakers] est le coordinateur, les autres le rejoignent.
     * @param allSpeakers toutes les enceintes connues (sert à détacher les membres NON sélectionnés
     *                    d'un groupe existant dont un coordinateur sélectionné est le chef).
     * @param masterVolume volume de groupe à appliquer (0–100), ou null pour ne rien changer.
     */
    suspend fun createGroup(
        speakers    : List<Speaker>,
        allSpeakers : List<Speaker>,
        masterVolume: Int? = null,
    ): GroupResult {
        netLog.banner("CRÉATION DE GROUPE — ${speakers.map { it.name }}")
        val chosen = speakers.filter { it.ipAddress.isNotBlank() }
        if (chosen.size != speakers.size) {
            netLog.w(TAG, "Enceintes ignorées (sans IP) : ${speakers.filter { it !in chosen }.map { it.name }}")
        }
        if (chosen.size < 2) {
            netLog.e(TAG, "Création annulée : il faut au moins 2 enceintes valides (reçu ${chosen.size}).")
            return GroupResult(false, message = UiText.res(R.string.cast_group_select_two))
        }

        val coord    = chosen.first()
        val failures = mutableListOf<String>()
        netLog.i(TAG, "Coordinateur retenu : '${coord.name}' (${coord.id}) @ ${coord.ipAddress}")

        // 1. Le coordinateur doit être autonome : s'il est esclave d'un autre groupe, il le quitte.
        if (coord.isGrouped && !coord.isGroupMaster) {
            netLog.i(TAG, "'${coord.name}' est esclave d'un groupe → sortie avant de devenir coordinateur")
            if (!upnpController.becomeStandaloneCoordinator(coord.ipAddress, coord.port)) failures += coord.name
        }

        // 2. Détacher les membres NON sélectionnés d'un groupe dont un sélectionné est le chef
        detachUnselected(chosen, allSpeakers, failures)

        // 3. Les autres rejoignent le coordinateur
        joinAll(coord, chosen.drop(1), allSpeakers, failures)

        // 4. Volume de groupe (seulement si l'utilisateur en a demandé un)
        delay(SETTLE_MS)
        if (masterVolume != null) applyGroupVolume(coord, masterVolume, failures)

        val ok = failures.isEmpty()
        netLog.i(TAG, "Création de groupe terminée : ${if (ok) "OK" else "ÉCHECS = $failures"}")
        return GroupResult(ok, failures)
    }

    // ── Modification ──────────────────────────────────────────────────

    /**
     * Met à jour la composition d'un groupe existant.
     * - Le coordinateur est conservé s'il reste dans [newSpeakers] : on ajoute / retire seulement la différence.
     * - Sinon (coordinateur retiré) : le groupe est dissous puis recréé avec [newSpeakers].
     */
    suspend fun updateGroup(
        group       : SpeakerGroup,
        newSpeakers : List<Speaker>,
        allSpeakers : List<Speaker>,
        masterVolume: Int? = null,
    ): GroupResult {
        netLog.banner("MODIFICATION DE GROUPE — '${group.displayName}' → ${newSpeakers.map { it.name }}")
        val chosen = newSpeakers.filter { it.ipAddress.isNotBlank() }
        if (chosen.size < 2) {
            netLog.i(TAG, "Moins de 2 enceintes restantes → dissolution du groupe")
            return dissolveGroup(group)
        }

        val coord = group.coordinator
        if (chosen.none { it.id == coord.id }) {
            netLog.i(TAG, "Le coordinateur '${coord.name}' est retiré → dissolution puis recréation")
            val d = dissolveGroup(group)
            val c = createGroup(chosen, allSpeakers, masterVolume)
            return GroupResult(d.ok && c.ok, d.failures + c.failures)
        }

        val failures  = mutableListOf<String>()
        val currentIds = group.allSpeakers.map { it.id }.toSet()
        val newIds     = chosen.map { it.id }.toSet()

        // Retraits
        group.allSpeakers.filter { it.id !in newIds }.forEach { leaving ->
            netLog.i(TAG, "'${leaving.name}' quitte le groupe")
            if (!upnpController.becomeStandaloneCoordinator(leaving.ipAddress, leaving.port)) failures += leaving.name
        }
        // Ajouts
        val added = chosen.filter { it.id !in currentIds }
        joinAll(coord, added, allSpeakers, failures)

        delay(SETTLE_MS)
        if (masterVolume != null) applyGroupVolume(coord, masterVolume, failures)

        val ok = failures.isEmpty()
        netLog.i(TAG, "Modification de groupe terminée : ${if (ok) "OK" else "ÉCHECS = $failures"}")
        return GroupResult(ok, failures)
    }

    // ── Dissolution ───────────────────────────────────────────────────

    /** Chaque membre quitte le groupe ; le coordinateur reste seul. */
    suspend fun dissolveGroup(group: SpeakerGroup): GroupResult {
        netLog.banner("DISSOLUTION DE GROUPE — '${group.displayName}'")
        val failures = mutableListOf<String>()
        group.members.forEach { m ->
            netLog.i(TAG, "'${m.name}' quitte le groupe de '${group.coordinator.name}'")
            if (!upnpController.becomeStandaloneCoordinator(m.ipAddress, m.port)) failures += m.name
        }
        delay(SETTLE_MS)
        val ok = failures.isEmpty()
        netLog.i(TAG, "Dissolution terminée : ${if (ok) "OK" else "ÉCHECS = $failures"}")
        return GroupResult(ok, failures)
    }

    // ── Volume de groupe ──────────────────────────────────────────────

    /** Règle le volume du groupe (0–100) via le coordinateur. */
    suspend fun setGroupVolume(group: SpeakerGroup, volume: Int): Boolean {
        val c = group.coordinator
        netLog.i(TAG, "Volume de groupe '${group.displayName}' → $volume% (coordinateur '${c.name}')")
        return upnpController.setGroupVolume(c.ipAddress, c.port, volume)
    }

    // ── Entrée Aux : le PORT coordonne, les enceintes choisies le rejoignent ──

    /**
     * Prépare la diffusion de l'entrée Aux du [port] : le Port devient coordinateur de son propre
     * groupe (il quitte son groupe s'il en suivait un), les membres NON sélectionnés d'un groupe
     * qu'il dirige sont détachés, puis chaque enceinte de [targets] rejoint le Port
     * (SetAVTransportURI « x-rincon:<uuid du Port> »). [targets] vide = le Port joue seul.
     * La lecture de l'entrée elle-même est lancée ensuite par CastBridge.startLineIn.
     */
    suspend fun prepareLineInGroup(port: Speaker, targets: List<Speaker>, allSpeakers: List<Speaker>): GroupResult {
        netLog.banner("ENTRÉE AUX — préparation : Port '${port.name}' coordinateur, enceintes ${targets.map { it.name }}")
        val members  = targets.filter { it.id != port.id && it.ipAddress.isNotBlank() }
        val failures = mutableListOf<String>()

        // 1. Le Port doit être coordinateur : s'il suit un autre groupe, il le quitte
        if (port.isGrouped && !port.isGroupMaster) {
            netLog.i(TAG, "Le Port '${port.name}' est esclave d'un groupe → sortie avant de devenir coordinateur")
            if (!upnpController.becomeStandaloneCoordinator(port.ipAddress, port.port)) {
                failures += port.name
                return GroupResult(false, failures, UiText.res(R.string.cast_group_port_no_reply, port.name))
            }
            delay(SETTLE_MS)
        }

        // 2. Détacher ceux qui suivent le Port sans être sélectionnés
        detachUnselected(listOf(port) + members, allSpeakers, failures)

        // 3. Les enceintes choisies rejoignent le Port
        joinAll(port.copy(isGroupMaster = false), members, allSpeakers, failures)

        delay(SETTLE_MS)
        val ok = failures.isEmpty()
        netLog.i(TAG, "Préparation de l'entrée Aux terminée : ${if (ok) "OK" else "ÉCHECS = $failures"}")
        return GroupResult(ok, failures)
    }

    // ── Helpers ───────────────────────────────────────────────────────

    /**
     * Si un coordinateur sélectionné dirige un groupe contenant des enceintes NON sélectionnées,
     * ces dernières sont détachées (sinon elles resteraient dans le groupe malgré la sélection).
     */
    private suspend fun detachUnselected(chosen: List<Speaker>, all: List<Speaker>, failures: MutableList<String>) {
        val chosenIds = chosen.map { it.id }.toSet()
        chosen.filter { it.isGroupMaster && it.isGrouped }.forEach { chief ->
            all.filter { it.groupId == chief.groupId && it.id != chief.id && it.id !in chosenIds }.forEach { extra ->
                netLog.i(TAG, "'${extra.name}' n'est pas sélectionnée mais suivait '${chief.name}' → détachée")
                if (!upnpController.becomeStandaloneCoordinator(extra.ipAddress, extra.port)) failures += extra.name
            }
        }
    }

    /** Fait rejoindre [coord] à chaque enceinte de [members] (sauf celles qui y sont déjà). */
    private suspend fun joinAll(coord: Speaker, members: List<Speaker>, all: List<Speaker>, failures: MutableList<String>) {
        members.forEach { m ->
            val already = coord.isGroupMaster && m.groupId != null && m.groupId == coord.groupId
            if (already) {
                netLog.d(TAG, "'${m.name}' est déjà dans le groupe de '${coord.name}' — rien à faire")
                return@forEach
            }
            netLog.i(TAG, "'${m.name}' rejoint '${coord.name}'")
            if (!upnpController.joinGroup(m.ipAddress, m.port, coord.id)) failures += m.name
            delay(200)
        }
    }

    private suspend fun applyGroupVolume(coord: Speaker, volume: Int, failures: MutableList<String>) {
        if (!upnpController.setGroupVolume(coord.ipAddress, coord.port, volume)) failures += "volume de groupe"
    }

    private companion object {
        /** Laisse Sonos recomposer la topologie avant de relire / d'enchaîner. */
        const val SETTLE_MS = 800L
    }
}