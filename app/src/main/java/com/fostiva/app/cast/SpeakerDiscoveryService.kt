package com.fostiva.app.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Xml
import com.fostiva.app.data.model.Speaker
import com.fostiva.app.data.model.SpeakerGroup
import com.fostiva.app.data.model.SpeakerProtocol
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.io.StringReader
import java.net.URL
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — SpeakerDiscoveryService v21
 *
 * ════════════════════════════════════════════════════════════════════
 * v21 — PORTS, VOLUME DE GROUPE, RAFRAÎCHISSEMENT SANS SSDP
 * ════════════════════════════════════════════════════════════════════
 *  - MODÈLE : chaque enceinte est interrogée sur /xml/device_description.xml
 *    (<modelName>/<modelNumber>) → Speaker.model. Un Sonos Port / Connect est ainsi
 *    reconnu (Speaker.isPort) et présenté comme « Port » et non comme enceinte.
 *    Résultat mis en cache par IP (une seule requête par enceinte et par session).
 *  - VOLUME DE GROUPE : SpeakerGroup.masterVolume = moyenne des volumes des membres
 *    (avant : volume du seul coordinateur → le curseur « groupe » mentait).
 *  - [refreshTopology] : relit la topologie (GetZoneGroupState) + volumes + modèles sur les IP
 *    DÉJÀ connues, sans SSDP ni vidage de la liste → appelée après création / modification /
 *    dissolution d'un groupe. Les étapes 2–5 de la découverte sont factorisées dans
 *    [resolveTopology], partagée par startDiscovery() et refreshTopology().
 *  - [refreshVolumes] / [updateGroupVolume] : mises à jour ciblées des curseurs de l'UI.
 *
 * ────────────────────────────────────────────────────────────────────
 * Historique v20 ci-dessous
 * ────────────────────────────────────────────────────────────────────
 *
 * Fostiva — SpeakerDiscoveryService v20
 *
 * ════════════════════════════════════════════════════════════════════
 * v20 — CORRECTION DU PARSEUR DE TOPOLOGIE (cause du « 0 enceinte »)
 * ════════════════════════════════════════════════════════════════════
 * Log du 24/10/2026 : SSDP trouvait bien les 4 Sonos, GetZoneGroupState répondait
 * HTTP 200 avec un XML complet et valide, MAIS « parseZoneGroupState : 0 player(s) ».
 * Cause : l'ancien code faisait xml.split("<ZoneGroup") puis cherchait
 * "<ZoneGroupMember" DANS chaque fragment. Or ce split coupe AUSSI sur
 * <ZoneGroupState>, <ZoneGroups> et <ZoneGroupMember> (ils commencent tous par
 * "<ZoneGroup") : les balises <ZoneGroupMember> disparaissaient donc des fragments,
 * aucun membre n'était jamais trouvé, la découverte échouait → aucune enceinte
 * affichée → aucune diffusion possible.
 * Correctif : vrai parseur XML (XmlPullParser) qui gère aussi correctement le
 * double encodage (&lt; &quot; …) et les noms contenant des entités.
 * Sémantique isGrouped corrigée : « groupe de ≥ 2 enceintes VISIBLES » (avant :
 * toujours true, même pour une enceinte seule, car chaque enceinte a un ID de groupe).
 *
 * ────────────────────────────────────────────────────────────────────
 * Historique v19 ci-dessous
 * ────────────────────────────────────────────────────────────────────
 *
 * Fostiva — SpeakerDiscoveryService v19
 *
 * ════════════════════════════════════════════════════════════════════
 * DIAGNOSTIC COMPLET DES ÉCHECS PRÉCÉDENTS
 * ════════════════════════════════════════════════════════════════════
 *
 * PROBLÈME 1 — /status/topology vide depuis firmware 9.1+
 *   Ref: github.com/bencevans/node-sonos/issues/332
 *   "After upgrading to Sonos Version 9.1 status/topology seems to be empty"
 *   → On ne peut plus se fier à cet endpoint sur les Sonos S2 récents.
 *
 * PROBLÈME 2 — Faux positifs SSDP (autres devices UPnP)
 *   Le M-SEARCH ZonePlayer:1 ne devrait répondre que les Sonos, MAIS
 *   certains routeurs/TVs répondent aussi (implémentation UPnP partielle).
 *   → Filtrer via les headers Sonos dans la réponse SSDP elle-même :
 *     "X-RINCON-HOUSEHOLD" OU "Sonos" dans SERVER OU "RINCON" dans USN
 *
 * PROBLÈME 3 — Résultat inconsistant (race conditions)
 *   Les coroutines parallèles sur validateSonos() créaient des races.
 *   Le OkHttp ConnectionPool gardait des connexions "half-closed" entre
 *   les refreshes → timeouts aléatoires.
 *   → Traitement SÉQUENTIEL des IPs (pas parallèle) pour la topologie.
 *   → Pool de 0 connexion → fresh socket à chaque fois.
 *
 * PROBLÈME 4 — Cache stale
 *   SpeakerStateCache rechargé au démarrage même hors réseau.
 *   → clearAll() au début de CHAQUE découverte + _speakers.value = emptyList()
 *
 * ════════════════════════════════════════════════════════════════════
 * SOLUTION FINALE — SSDP avec filtre header + ZGS SOAP direct
 * ════════════════════════════════════════════════════════════════════
 *
 * SOURCE: Andy Pennell (ex-Microsoft, auteur des principales apps Sonos
 * tierces pour Android/iOS/Xbox) — community.sonos.com 2024 :
 * "There are 200 UPnP APIs but you can write a fully functional Sonos
 * app using less than half. SSDP + GetZoneGroupState is all you need."
 *
 * PIPELINE v18 :
 * 1. SSDP avec filtre Sonos sur les HEADERS de réponse
 *    (X-RINCON-HOUSEHOLD / SERVER:Sonos / USN:RINCON)
 *    → Élimine les faux positifs sans requête HTTP supplémentaire
 * 2. GetZoneGroupState SOAP sur chaque IP Sonos confirmée
 *    → Topologie complète en 1 appel (noms, IPs, groupes, coordinators)
 * 3. GetVolume en parallèle
 * 4. Fallback TCP scan si SSDP vide
 *
 * ════════════════════════════════════════════════════════════════════
 * v19 — REMPLACEMENT DES TOAST PAR DjLogger (catégorie CAST)
 * ════════════════════════════════════════════════════════════════════
 * Les Toast() étaient invisibles une fois l'app en arrière-plan / écran
 * éteint, et ne laissaient aucune trace exploitable après coup. Toute
 * la télémétrie de découverte part maintenant vers [DjLogger] (même
 * fichier de session que le DJ IA/analyses — `logs/log-<horodatage>.txt`
 * — catégorie CAST), via le petit adaptateur [CastLog]. Ça permet de
 * corréler facilement une tentative de diffusion avec ce qui se passe
 * côté lecture/DJ IA au même horodatage, dans un seul fichier.
 * Le niveau de détail est volontairement plus élevé qu'avant : chaque
 * paquet SSDP reçu (pas seulement les 300 premiers caractères), chaque
 * IP filtrée avec la raison, le XML complet de GetZoneGroupState, le
 * détail intégral des Speaker/SpeakerGroup construits, et le temps
 * écoulé (ms) de chaque étape — pour permettre un diagnostic complet
 * même sans avoir l'appareil sous les yeux au moment du test.
 */
@Singleton
class SpeakerDiscoveryService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val speakerStateCache: SpeakerStateCache,
    private val djLogger: com.fostiva.app.dj.util.DjLogger,
) {
    private val TAG    = "SpeakerDiscovery"
    private val netLog = CastLog(djLogger, TAG)
    private val scope  = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _speakers = MutableStateFlow<List<Speaker>>(emptyList())
    val speakers: StateFlow<List<Speaker>> = _speakers.asStateFlow()

    private val _groups = MutableStateFlow<List<SpeakerGroup>>(emptyList())
    val groups: StateFlow<List<SpeakerGroup>> = _groups.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private var discoveryJob: Job? = null

    // OkHttp sans pool, sans retry, timeout court
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
        .retryOnConnectionFailure(false)
        .build()

    // ── API ───────────────────────────────────────────────────────────

    fun startDiscovery() {
        discoveryJob?.cancel()
        _isDiscovering.value = true
        val t0 = System.currentTimeMillis()
        netLog.banner("DÉCOUVERTE SONOS — DÉBUT")

        discoveryJob = scope.launch {
            // Toujours repartir de zéro
            speakerStateCache.clearAll()
            _speakers.value = emptyList()
            _groups.value   = emptyList()

            netLog.section("IP LOCALE")
            val localIp = getLocalWifiIp()
            netLog.i(TAG, "IP locale résolue : ${localIp ?: "❌ INTROUVABLE"}")
            if (localIp == null) {
                netLog.e(TAG, "Pas de Wi-Fi détecté — connectez-vous au réseau Sonos. Abandon de la découverte.")
                _isDiscovering.value = false
                return@launch
            }

            // ÉTAPE 1 : SSDP avec filtre Sonos sur les headers
            netLog.section("SSDP (fenêtre d'écoute ${LISTEN_MS}ms)")
            val ssdpStart = System.currentTimeMillis()
            val sonosIps = ssdpFindSonosIps(localIp)
            netLog.i(TAG, "SSDP terminé en ${System.currentTimeMillis() - ssdpStart}ms — " +
                    "${sonosIps.size} Sonos confirmé(s) : ${sonosIps.joinToString().ifBlank { "(aucun)" }}")

            val allIps: Set<String> = if (sonosIps.isNotEmpty()) {
                sonosIps
            } else {
                netLog.w(TAG, "SSDP vide → fallback scan TCP port $SONOS_PORT sur tout le subnet")
                netLog.section("TCP SCAN (fallback)")
                val scanStart = System.currentTimeMillis()
                val scan = tcpScan(localIp)
                netLog.i(TAG, "TCP scan terminé en ${System.currentTimeMillis() - scanStart}ms — " +
                        "${scan.size} candidat(s) : ${scan.joinToString().ifBlank { "(aucun)" }}")
                if (scan.isEmpty()) {
                    netLog.e(TAG, "Aucune enceinte trouvée ni en SSDP ni en scan TCP. " +
                            "Vérifiez : (1) CHANGE_WIFI_MULTICAST_STATE accordée, " +
                            "(2) le téléphone et les Sonos sont bien sur le même sous-réseau Wi-Fi, " +
                            "(3) pas d'AP-isolation sur le routeur/point d'accès.")
                    _isDiscovering.value = false
                    return@launch
                }
                scan
            }

            // ÉTAPES 2–5 : topologie, volumes, modèles, speakers, groupes (partagées avec refreshTopology)
            if (!resolveTopology(allIps)) {
                _isDiscovering.value = false
                return@launch
            }

            netLog.banner("DÉCOUVERTE SONOS — FIN (durée totale ${System.currentTimeMillis() - t0}ms)")
        }
    }

    /**
     * Étapes 2–5 de la découverte, à partir d'un ensemble d'IP de Sonos DÉJÀ connues :
     * topologie (GetZoneGroupState) → volumes + modèles → Speakers → groupes → publication.
     * @return false si la topologie est introuvable sur toutes les IP (listes inchangées).
     */
    private suspend fun resolveTopology(allIps: Set<String>): Boolean {
        // ÉTAPE 2 : GetZoneGroupState SOAP sur chaque IP
        // Séquentiel (pas parallèle) pour éviter les races
        netLog.section("GET ZONE GROUP STATE (SOAP, séquentiel)")
        var players: List<SonosPlayer> = emptyList()

        for (ip in allIps) {
            val zgsStart = System.currentTimeMillis()
            netLog.d(TAG, "→ Tentative GetZoneGroupState sur $ip ...")
            val result = getZoneGroupState(ip)
            val elapsed = System.currentTimeMillis() - zgsStart
            if (result != null && result.isNotEmpty()) {
                players = result
                netLog.i(TAG, "✓ ZGS réussi depuis $ip en ${elapsed}ms — ${players.size} player(s)")
                break
            }
            netLog.w(TAG, "✗ ZGS $ip → null/vide (${elapsed}ms), essai de l'IP suivante")
        }

        if (players.isEmpty()) {
            netLog.e(TAG, "Impossible d'obtenir la topologie sur AUCUNE des ${allIps.size} IP testées. " +
                    "Vérifiez network_security_config.xml (cleartextTrafficPermitted doit être true) " +
                    "et regardez juste au-dessus les erreurs ZGS détaillées par IP.")
            _isDiscovering.value = false
            return false
        }

        netLog.i(TAG, "── Players bruts obtenus depuis la topologie ──")
        players.forEach { p ->
            netLog.i(TAG, "  '${p.roomName}' ip=${p.ip} uuid=${p.uuid} " +
                    "coordinator=${p.isCoordinator} group='${p.group}'")
        }

        // ÉTAPE 3 : Volumes en parallèle
        netLog.section("VOLUMES (parallèle)")
        val volStart = System.currentTimeMillis()
        val volumes = getVolumes(players.map { it.ip })
        netLog.i(TAG, "Volumes récupérés en ${System.currentTimeMillis() - volStart}ms : " +
                volumes.entries.joinToString { "${it.key}=${it.value}%" })

        // ÉTAPE 3b : Modèles (détection des Ports) — cache par IP
        netLog.section("MODÈLES (device_description.xml)")
        val models = getModels(players.map { it.ip })

        // ÉTAPE 4 : Speakers
        val seenIps = mutableSetOf<String>()
        val speakers = players
            .filter { it.ip.isNotBlank() && seenIps.add(it.ip) }
            .map { p ->
                Speaker(
                    id            = p.uuid,
                    name          = p.roomName.ifBlank { "Sonos ${p.ip}" },
                    ipAddress     = p.ip,
                    port          = SONOS_PORT,
                    protocol      = SpeakerProtocol.SONOS,
                    volume        = volumes[p.ip] ?: -1,
                    isActive      = false,
                    groupId       = p.group.takeIf { it.isNotBlank() },
                    isGrouped     = p.groupSize >= 2,
                    isGroupMaster = p.isCoordinator,
                    model         = models[p.ip].orEmpty(),
                    lastSeenAt    = System.currentTimeMillis(),
                )
            }

        // ÉTAPE 5 : Groupes
        val groups = speakers
            .filter { it.isGrouped && !it.groupId.isNullOrBlank() }
            .groupBy { it.groupId!! }
            .mapNotNull { (groupId, members) ->
                if (members.size < 2) return@mapNotNull null
                val coord  = members.firstOrNull { it.isGroupMaster } ?: members.first()
                val others = members.filter { it.id != coord.id }
                if (others.isEmpty()) return@mapNotNull null
                // v21 : volume de groupe = moyenne des volumes des membres (et non celui du seul coordinateur)
                val known = members.map { volumes[it.ipAddress] ?: -1 }.filter { it in 0..100 }
                val vol = (if (known.isEmpty()) 50f else known.average().toFloat()) / 100f
                SpeakerGroup(groupId, coord, others, vol)
            }

        _speakers.value = speakers
        _groups.value   = groups
        speakerStateCache.saveSpeakers(speakers)
        speakerStateCache.saveGroups(groups)
        _isDiscovering.value = false

        netLog.section("RÉSULTAT FINAL")
        netLog.i(TAG, "${speakers.size} enceinte(s) au total :")
        speakers.forEach { s ->
            netLog.i(TAG, "  • '${s.name}' id=${s.id} ip=${s.ipAddress}:${s.port} " +
                    "protocol=${s.protocol} volume=${s.volume}% " +
                    "isGrouped=${s.isGrouped} isGroupMaster=${s.isGroupMaster} groupId=${s.groupId} " +
                    "model='${s.model.ifBlank { "?" }}' isPort=${s.isPort}")
        }
        if (groups.isNotEmpty()) {
            netLog.i(TAG, "${groups.size} groupe(s) détecté(s) :")
            groups.forEach { g ->
                netLog.i(TAG, "  • '${g.displayName}' id=${g.groupId} " +
                        "coordinator='${g.coordinator.name}'@${g.coordinator.ipAddress} " +
                        "membres=${g.members.map { it.name }} volumeGroupe=${(g.masterVolume * 100).toInt()}%")
            }
        } else {
            netLog.i(TAG, "Aucun groupe multiroom détecté (toutes les enceintes sont indépendantes).")
        }
        return true
    }

    /**
     * v21 — Relit topologie + volumes + modèles sur les IP déjà connues, SANS SSDP et SANS vider
     * les listes (pas de scintillement). À appeler après toute modification de groupe.
     */
    suspend fun refreshTopology(): Boolean {
        val ips = _speakers.value.map { it.ipAddress }.filter { it.isNotBlank() }.toSet()
        if (ips.isEmpty()) {
            netLog.w(TAG, "refreshTopology() : aucune IP connue — lancer une découverte complète")
            return false
        }
        netLog.banner("RAFRAÎCHISSEMENT DE LA TOPOLOGIE (${ips.size} IP connues : ${ips.joinToString()})")
        val ok = resolveTopology(ips)
        netLog.i(TAG, "refreshTopology() → ${if (ok) "OK" else "ÉCHEC (listes inchangées)"}")
        return ok
    }

    /** v21 — Relit les volumes de ces IP et met à jour enceintes + volume moyen des groupes. */
    suspend fun refreshVolumes(ips: Collection<String>) {
        val vols = getVolumes(ips.toList())
        vols.forEach { (ip, v) -> if (v >= 0) updateSpeakerVolume(ip, v) }
        _groups.value = _groups.value.map { g ->
            val known = g.allSpeakers.map { sp ->
                _speakers.value.firstOrNull { it.id == sp.id }?.volume ?: -1
            }.filter { it in 0..100 }
            if (known.isEmpty()) g else g.copy(masterVolume = known.average().toFloat() / 100f)
        }
        netLog.d(TAG, "refreshVolumes(${ips.size} IP) → ${vols.entries.joinToString { "${it.key}=${it.value}%" }}")
    }

    /** v21 — Met à jour localement le volume (0..1) d'un groupe (curseur de l'UI). */
    fun updateGroupVolume(groupId: String?, volume: Float) {
        _groups.value = _groups.value.map {
            if (it.groupId == groupId) it.copy(masterVolume = volume.coerceIn(0f, 1f)) else it
        }
        netLog.d(TAG, "updateGroupVolume($groupId, ${(volume * 100).toInt()}%) — mise à jour locale")
    }

    fun stopDiscovery() {
        discoveryJob?.cancel()
        _isDiscovering.value = false
        netLog.d(TAG, "stopDiscovery() — job de découverte annulé")
    }

    fun updateSpeakerVolume(ip: String, volume: Int) {
        _speakers.value = _speakers.value.map {
            if (it.ipAddress == ip) it.copy(volume = volume) else it
        }
        netLog.d(TAG, "updateSpeakerVolume($ip, $volume%) — mise à jour locale du cache en mémoire")
    }

    // ── SSDP avec filtre Sonos sur les headers ────────────────────────

    /**
     * SSDP M-SEARCH avec filtre Sonos basé sur les headers de réponse.
     *
     * Une vraie réponse SSDP Sonos contient :
     *   SERVER: Linux UPnP/1.0 Sonos/XX.X-XXXX (ZPSXX)
     *   USN: uuid:RINCON_XXXX::urn:schemas-upnp-org:device:ZonePlayer:1
     *   X-RINCON-HOUSEHOLD: Sonos_XXXX
     *   X-RINCON-BOOTSEQ: 95
     *
     * On filtre en cherchant AU MOINS UN de ces marqueurs.
     * Les autres devices UPnP (TV, routeur, NAS) n'ont pas ces headers.
     *
     * Source : felix-kling.de/blog/2019/sonos-dedicated-vlan.html
     */
    private suspend fun ssdpFindSonosIps(localIp: String): Set<String> =
        withContext(Dispatchers.IO) {
            val found = mutableSetOf<String>()
            val wm    = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock  = wm?.createMulticastLock("fostiva_ssdp")
            lock?.setReferenceCounted(true)
            lock?.acquire()
            val lockOk = lock?.isHeld == true
            netLog.i(TAG, "MulticastLock acquis : $lockOk")
            if (!lockOk) netLog.e(TAG, "MulticastLock NON acquis — vérifiez la permission " +
                    "CHANGE_WIFI_MULTICAST_STATE dans AndroidManifest.xml. Sans elle, aucun paquet " +
                    "SSDP multicast ne pourra être reçu sur la plupart des appareils.")

            val msg = ("M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: $SSDP_MCAST:$SSDP_PORT\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 1\r\n" +
                    "ST: $ST_ZONE_PLAYER\r\n\r\n").toByteArray(Charsets.UTF_8)

            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(null)
                socket.reuseAddress = true
                // Bind sur l'IP Wi-Fi locale — évite d'utiliser la mauvaise interface
                socket.bind(InetSocketAddress(InetAddress.getByName(localIp), 0))
                socket.soTimeout = 500
                netLog.i(TAG, "Socket SSDP lié sur $localIp:${socket.localPort}")

                val mcast = InetAddress.getByName(SSDP_MCAST)
                val bcast = runCatching { InetAddress.getByName("255.255.255.255") }.getOrNull()

                // 3 envois pour maximiser les réponses (UDP peu fiable)
                repeat(3) { i ->
                    runCatching { socket.send(DatagramPacket(msg, msg.size, mcast, SSDP_PORT)) }
                        .onFailure { netLog.w(TAG, "M-SEARCH #${i + 1} multicast a échoué : ${it.message}") }
                    bcast?.let {
                        runCatching { socket.send(DatagramPacket(msg, msg.size, it, SSDP_PORT)) }
                            .onFailure { ex -> netLog.w(TAG, "M-SEARCH #${i + 1} broadcast a échoué : ${ex.message}") }
                    }
                    netLog.d(TAG, "M-SEARCH #${i + 1} envoyé (multicast $SSDP_MCAST + broadcast 255.255.255.255)")
                }

                // Lire pendant LISTEN_MS
                val buf = ByteArray(4096)
                val end = System.currentTimeMillis() + LISTEN_MS
                var pktCount = 0
                val rejected = mutableListOf<String>()

                while (System.currentTimeMillis() < end) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        socket.receive(pkt)
                        pktCount++
                        val resp = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        val ip   = pkt.address?.hostAddress ?: continue

                        // Filtre Sonos : chercher les headers spécifiques
                        val isSonos = resp.contains("X-RINCON-HOUSEHOLD", ignoreCase = false) ||
                                resp.contains("X-RINCON-BOOTSEQ",   ignoreCase = false) ||
                                resp.contains("RINCON_",            ignoreCase = false) ||
                                (resp.contains("SERVER", ignoreCase = true) &&
                                        resp.contains("Sonos", ignoreCase = true))

                        if (isSonos) {
                            if (found.add(ip)) {
                                netLog.i(TAG, "✓ Sonos confirmé @ $ip — paquet #$pktCount complet :\n$resp")
                            } else {
                                netLog.d(TAG, "  (doublon) paquet #$pktCount déjà connu depuis $ip")
                            }
                        } else {
                            rejected += ip
                            netLog.d(TAG, "  ✗ Non-Sonos @ $ip (paquet #$pktCount rejeté) — " +
                                    "en-têtes reçus :\n${resp.lines().take(8).joinToString("\n")}")
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                        // timeout court 500ms — normal, continuer
                    } catch (e: Exception) {
                        netLog.w(TAG, "Erreur de réception SSDP : ${e.javaClass.simpleName} — ${e.message}")
                    }
                }
                netLog.i(TAG, "Fin de l'écoute SSDP : $pktCount paquet(s) reçu(s) au total, " +
                        "${found.size} Sonos retenu(s), ${rejected.distinct().size} IP(s) rejetée(s) " +
                        "(non-Sonos) : ${rejected.distinct().joinToString().ifBlank { "aucune" }}")
            } catch (e: Exception) {
                netLog.e(TAG, "Exception fatale pendant la découverte SSDP", e)
            } finally {
                socket?.close()
                lock?.release()
            }
            found
        }

    // ── TCP scan fallback ─────────────────────────────────────────────

    private suspend fun tcpScan(localIp: String): Set<String> = withContext(Dispatchers.IO) {
        val found  = mutableSetOf<String>()
        val prefix = localIp.substringBeforeLast(".") + "."
        val myLast = localIp.substringAfterLast(".").toIntOrNull() ?: return@withContext found
        netLog.i(TAG, "Scan TCP du sous-réseau ${prefix}1-254 sur le port $SONOS_PORT (IP locale $localIp exclue)")
        coroutineScope {
            (1..254).filter { it != myLast }.map { last ->
                async {
                    try {
                        Socket().use { s ->
                            s.connect(InetSocketAddress("$prefix$last", SONOS_PORT), 300)
                            synchronized(found) {
                                found.add("$prefix$last")
                            }
                            netLog.d(TAG, "Port $SONOS_PORT ouvert @ $prefix$last")
                        }
                    } catch (_: Exception) {
                        // port fermé/hôte injoignable — normal pour la grande majorité des IP scannées
                    }
                }
            }.awaitAll()
        }
        found
    }

    // ── GetZoneGroupState SOAP ────────────────────────────────────────

    data class SonosPlayer(
        val uuid         : String,
        val roomName     : String,
        val ip           : String,
        val isCoordinator: Boolean,
        val group        : String,
        /** Nombre de membres VISIBLES dans le groupe (1 = enceinte seule). */
        val groupSize    : Int = 1,
    )

    /**
     * GetZoneGroupState SOAP — la source canonique de la topologie Sonos.
     *
     * Source: Andy Pennell (auteur apps Sonos tierces) :
     * "call ZoneGroup.GetZoneGroupState and parse the xml"
     *
     * Retourne tous les players visibles (non-invisible, non-bridge).
     */
    private suspend fun getZoneGroupState(ip: String): List<SonosPlayer>? =
        withContext(Dispatchers.IO) {
            val soapBody = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                    "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
                    "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
                    "<s:Body><u:GetZoneGroupState " +
                    "xmlns:u=\"urn:schemas-upnp-org:service:ZoneGroupTopology:1\">" +
                    "</u:GetZoneGroupState></s:Body></s:Envelope>"
            val url = "http://$ip:$SONOS_PORT/ZoneGroupTopology/Control"
            val action = "urn:schemas-upnp-org:service:ZoneGroupTopology:1#GetZoneGroupState"
            try {
                netLog.d(TAG, "POST $url\n  SOAPACTION: \"$action\"\n  Body: $soapBody")
                val req = Request.Builder()
                    .url(url)
                    .header("Content-Type", "text/xml; charset=\"utf-8\"")
                    .header("SOAPACTION", "\"$action\"")
                    .post(soapBody.toRequestBody("text/xml".toMediaType()))
                    .build()

                val resp = http.newCall(req).execute()
                val code = resp.code
                netLog.d(TAG, "ZGS $ip → HTTP $code (headers : ${resp.headers})")

                if (!resp.isSuccessful) {
                    val err = resp.body?.string(); resp.close()
                    val upnpCode = err?.let { Regex("<errorCode>(\\d+)</errorCode>").find(it)?.groupValues?.get(1) }
                    netLog.e(TAG, "ZGS $ip → HTTP $code (UPnP errorCode=${upnpCode ?: "?"}) — corps complet :\n$err")
                    return@withContext null
                }

                val xml = resp.body?.string()
                resp.close()

                if (xml.isNullOrBlank()) {
                    netLog.e(TAG, "ZGS $ip → réponse HTTP 200 mais corps vide")
                    return@withContext null
                }

                netLog.d(TAG, "ZGS $ip → XML brut complet (${xml.length} caractères) :\n$xml")
                parseZoneGroupState(xml)

            } catch (e: Throwable) {
                netLog.e(TAG, "ZGS $ip → exception réseau", e)
                null
            }
        }

    /** Membre brut lu dans le XML de topologie (avant filtrage). */
    private data class RawMember(
        val uuid: String, val name: String, val location: String,
        val invisible: Boolean, val bridge: Boolean,
        val groupId: String, val coordinatorUuid: String,
    )

    /**
     * Extrait le XML de topologie de la réponse SOAP.
     * Cas normal : <ZoneGroupState> contient du TEXTE échappé (&lt;ZoneGroups&gt;…) que le
     * parseur XML décode d'un seul niveau. Sinon (balises directes ou SOAP illisible) on
     * renvoie la réponse brute : [parseGroups] ignore les balises qu'il ne connaît pas.
     */
    private fun extractTopologyXml(soap: String): String {
        try {
            val p = Xml.newPullParser()
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            p.setInput(StringReader(soap))
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && (p.name == "ZoneGroupState" || p.name.endsWith(":ZoneGroupState"))) {
                    return p.nextText()   // lève si des balises enfants directes → repli ci-dessous
                }
                ev = p.next()
            }
        } catch (e: Exception) {
            netLog.d(TAG, "extractTopologyXml : ZoneGroupState non textuel (${e.javaClass.simpleName}) → analyse directe de la réponse")
        }
        return soap
    }

    private fun parseGroups(xml: String): List<RawMember> {
        val out = mutableListOf<RawMember>()
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(StringReader(xml))
        var coord = ""; var gid = ""
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "ZoneGroup" -> {
                        coord = p.getAttributeValue(null, "Coordinator").orEmpty()
                        gid   = p.getAttributeValue(null, "ID").orEmpty()
                    }
                    "ZoneGroupMember" -> {
                        fun a(n: String) = p.getAttributeValue(null, n).orEmpty().trim()
                        out += RawMember(
                            uuid = a("UUID"), name = a("ZoneName"), location = a("Location"),
                            invisible = a("Invisible") == "1", bridge = a("IsZoneBridge") == "1",
                            groupId = gid, coordinatorUuid = coord,
                        )
                    }
                }
            }
            ev = p.next()
        }
        return out
    }

    private fun parseZoneGroupState(soapResponse: String): List<SonosPlayer>? {
        val xml = extractTopologyXml(soapResponse)
        netLog.d(TAG, "XML de topologie décodé (${xml.length} caractères) :\n$xml")

        val raw = try {
            parseGroups(xml)
        } catch (e: Exception) {
            netLog.e(TAG, "parseZoneGroupState : XML illisible", e)
            return null
        }
        netLog.i(TAG, "parseZoneGroupState : ${raw.size} ZoneGroupMember trouvé(s) au total (visibles ou non)")

        val players  = mutableListOf<SonosPlayer>()
        val seenUuid = mutableSetOf<String>()

        raw.forEach { m ->
            if (m.uuid.isBlank()) { netLog.w(TAG, "  Membre sans UUID ignoré : '${m.name}'"); return@forEach }

            // Filtrer : invisibles (Sub, 2e enceinte d'une paire stéréo, satellite) et bridges (Boost)
            if (m.invisible || m.bridge) {
                netLog.d(TAG, "  Filtré (invisible=${m.invisible}, bridge=${m.bridge}) : '${m.name}' uuid=${m.uuid}")
                return@forEach
            }
            val mIp = runCatching { URL(m.location).host }.getOrElse {
                netLog.w(TAG, "  IP non parsable depuis Location='${m.location}' pour '${m.name}' — membre ignoré")
                return@forEach
            }
            if (mIp.isBlank()) return@forEach

            if (seenUuid.add(m.uuid)) {
                players.add(SonosPlayer(m.uuid, m.name, mIp, m.uuid == m.coordinatorUuid, m.groupId))
                netLog.d(TAG, "  Player retenu : '${m.name}' @ $mIp coordinator=${m.uuid == m.coordinatorUuid} group=${m.groupId} uuid=${m.uuid}")
            } else {
                netLog.d(TAG, "  Doublon UUID ignoré : '${m.name}' uuid=${m.uuid}")
            }
        }

        // Nombre de membres VISIBLES par groupe → sert à définir « est groupée »
        val sizeByGroup = players.groupingBy { it.group }.eachCount()
        val result = players.map { it.copy(groupSize = sizeByGroup[it.group] ?: 1) }

        netLog.i(TAG, "parseZoneGroupState : ${result.size} player(s) visible(s) extrait(s) dans ${sizeByGroup.size} groupe(s) " +
                sizeByGroup.entries.joinToString(prefix = "[", postfix = "]") { "${it.key}=${it.value}" })
        return if (result.isEmpty()) {
            netLog.w(TAG, "XML parsé avec succès mais 0 player visible — toutes les enceintes sont-elles invisibles/bridges ? (voir XML complet loggué au-dessus)")
            null
        } else result
    }

    // ── Volumes ───────────────────────────────────────────────────────

    // ── Modèles (device_description.xml) ──────────────────────────────

    /** IP → « Sonos Port (S23) » ; évite de re-demander le modèle à chaque rafraîchissement. */
    private val modelCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    private suspend fun getModels(ips: List<String>): Map<String, String> = coroutineScope {
        ips.distinct().map { ip -> async(Dispatchers.IO) { ip to getModel(ip) } }.awaitAll().toMap()
    }

    private suspend fun getModel(ip: String): String = withContext(Dispatchers.IO) {
        modelCache[ip]?.let { return@withContext it }
        try {
            val req = Request.Builder().url("http://$ip:$SONOS_PORT/xml/device_description.xml").get().build()
            http.newCall(req).execute().use { resp ->
                val xml = resp.body?.string().orEmpty()
                if (!resp.isSuccessful || xml.isBlank()) {
                    netLog.w(TAG, "device_description $ip → HTTP ${resp.code} (modèle inconnu)")
                    return@withContext ""
                }
                val name = Regex("<modelName>(.*?)</modelName>").find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                val num  = Regex("<modelNumber>(.*?)</modelNumber>").find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                val model = listOf(name, if (num.isNotBlank()) "($num)" else "").filter { it.isNotBlank() }.joinToString(" ")
                netLog.i(TAG, "Modèle $ip : '${model.ifBlank { "?" }}'")
                if (model.isNotBlank()) modelCache[ip] = model
                model
            }
        } catch (e: Throwable) {
            netLog.w(TAG, "device_description $ip → exception : ${e.javaClass.simpleName}: ${e.message}")
            ""
        }
    }

    private suspend fun getVolumes(ips: List<String>): Map<String, Int> = coroutineScope {
        ips.distinct().map { ip ->
            async(Dispatchers.IO) { ip to getVolume(ip) }
        }.awaitAll().toMap()
    }

    private suspend fun getVolume(ip: String): Int = withContext(Dispatchers.IO) {
        val soapBody = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
                "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
                "<s:Body><u:GetVolume " +
                "xmlns:u=\"urn:schemas-upnp-org:service:RenderingControl:1\">" +
                "<InstanceID>0</InstanceID><Channel>Master</Channel>" +
                "</u:GetVolume></s:Body></s:Envelope>"
        try {
            val req = Request.Builder()
                .url("http://$ip:$SONOS_PORT/MediaRenderer/RenderingControl/Control")
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .header("SOAPACTION",
                    "\"urn:schemas-upnp-org:service:RenderingControl:1#GetVolume\"")
                .post(soapBody.toRequestBody("text/xml".toMediaType()))
                .build()
            val resp = http.newCall(req).execute()
            if (!resp.isSuccessful) {
                val body = resp.body?.string(); resp.close()
                netLog.w(TAG, "GetVolume $ip → HTTP ${resp.code} : $body")
                return@withContext -1
            }
            val xml = resp.body?.string(); resp.close()
            if (xml.isNullOrBlank()) {
                netLog.w(TAG, "GetVolume $ip → corps vide")
                return@withContext -1
            }
            val vol = Regex("<CurrentVolume>(\\d+)</CurrentVolume>", RegexOption.IGNORE_CASE)
                .find(xml)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
            netLog.d(TAG, "GetVolume $ip = $vol%")
            vol
        } catch (e: Throwable) {
            netLog.w(TAG, "GetVolume $ip → exception : ${e.javaClass.simpleName}: ${e.message}")
            -1
        }
    }

    // ── IP locale ─────────────────────────────────────────────────────

    private fun getLocalWifiIp(): String? {
        val wm    = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val ipInt = wm?.connectionInfo?.ipAddress ?: 0
        if (ipInt != 0) {
            val ip = "%d.%d.%d.%d".format(
                ipInt and 0xFF, ipInt shr 8 and 0xFF,
                ipInt shr 16 and 0xFF, ipInt shr 24 and 0xFF)
            netLog.d(TAG, "IP locale via WifiManager.connectionInfo : $ip")
            return ip
        }
        netLog.w(TAG, "WifiManager.connectionInfo.ipAddress = 0 — tentative via NetworkInterface")
        return try {
            val ip = NetworkInterface.getNetworkInterfaces()?.toList()
                ?.filter { !it.isLoopback && it.isUp }
                ?.flatMap { it.inetAddresses.toList() }
                ?.firstOrNull {
                    !it.isLoopbackAddress && !it.isLinkLocalAddress &&
                            it is java.net.Inet4Address
                }?.hostAddress
            netLog.d(TAG, "IP locale via NetworkInterface (fallback) : ${ip ?: "aucune trouvée"}")
            ip
        } catch (e: Exception) {
            netLog.e(TAG, "Échec de résolution de l'IP locale via NetworkInterface", e)
            null
        }
    }

    companion object {
        private const val SSDP_MCAST     = "239.255.255.250"
        private const val SSDP_PORT      = 1900
        private const val LISTEN_MS      = 5_000L
        const val SONOS_PORT             = 1400
        const val SONOS_UPnP_PORT        = SONOS_PORT
        private const val ST_ZONE_PLAYER = "urn:schemas-upnp-org:device:ZonePlayer:1"
    }
}