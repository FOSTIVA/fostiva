package com.fostiva.app.share.transfer

import android.content.Context
import android.os.Environment
import android.os.StatFs
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.portability.PlaylistWriter
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.data.DuplicateFinder
import com.fostiva.app.share.data.ReceivedItem
import com.fostiva.app.share.data.ReceivedLibraryIntegrator
import com.fostiva.app.share.link.LinkProviderRegistry
import com.fostiva.app.share.link.LocalAddressFinder
import com.fostiva.app.share.link.ReceiverLink
import com.fostiva.app.share.link.SharedNetworkSockets
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareCancelledException
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.model.ShareOffer
import com.fostiva.app.share.model.ShareRole
import com.fostiva.app.share.model.ShareStage
import com.fostiva.app.share.model.ShareSummary
import com.fostiva.app.share.model.ShareTransport
import com.fostiva.app.share.protocol.DecisionCodec
import com.fostiva.app.share.protocol.FrameType
import com.fostiva.app.share.protocol.Handshake
import com.fostiva.app.share.protocol.ManifestCodec
import com.fostiva.app.share.protocol.ManifestEntry
import com.fostiva.app.share.protocol.PeerInfo
import com.fostiva.app.share.protocol.TrackCodec
import com.fostiva.app.share.token.ShareToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.inject.Inject
import kotlin.coroutines.coroutineContext

/**
 * Session côté RÉCEPTEUR : rejoint le Wi-Fi de l'émetteur → se connecte → poignée de main chiffrée → reçoit le
 * manifeste → déduplique → demande l'accord → reçoit les titres → intègre à la bibliothèque (scan + analyses).
 */
class ReceiverSession @Inject constructor(
    @ApplicationContext private val context: Context,
    private val registry: LinkProviderRegistry,
    private val sockets: SharedNetworkSockets,
    private val handshake: Handshake,
    private val duplicates: DuplicateFinder,
    private val trackReceiver: TrackReceiver,
    private val integrator: ReceivedLibraryIntegrator,
    private val playlistWriter: PlaylistWriter,
    private val contextLogger: SessionContextLogger,
    private val log: ShareLog,
) {
    suspend fun run(sink: ShareStateSink, token: ShareToken): ShareSummary = coroutineScope {
        val started = System.currentTimeMillis()
        log.setSession(token.sessionId)
        log.banner("RÉCEPTEUR — début de session")
        contextLogger.log("RÉCEPTEUR")
        val local = PeerInfo.local(context)
        log.i("SESSION", "identité locale: ${local.describe()} · jeton: ${token.describe()}")

        var link: ReceiverLink? = null
        var socket: Socket? = null
        try {
            // 1) Si les deux téléphones sont DÉJÀ sur le même réseau (box, ou hotspot rejoint à la main) : connexion directe.
            var method = "réseau commun"
            socket = connectViaSharedWifi(sink, token)
            // 2) Sinon : rejoindre automatiquement le Wi-Fi de l'émetteur (hotspot local / Wi-Fi Direct).
            if (socket == null && token.transport != ShareTransport.LAN) {
                try {
                    sink.update {
                        it.copy(
                            stage = ShareStage.JOINING_LINK, transport = token.transport, linkSsid = token.ssid,
                            linkPassphrase = token.passphrase, message = UiText.res(R.string.share_stage_receiver_wifi),
                        )
                    }
                    val joined = registry.join(token)
                    log.i("TIMING", "jonction Wi-Fi réussie ${System.currentTimeMillis() - started}ms après le début de session")
                    link = joined
                    method = "jonction automatique (${token.transport.name})"
                    sink.update { it.copy(stage = ShareStage.CONNECTING, message = UiText.res(R.string.share_stage_connecting)) }
                    socket = connect(joined, token)
                } catch (e: ShareCancelledException) {
                    throw e
                } catch (e: ShareException) {
                    log.w("MANUEL", "connexion automatique impossible (${e.technical}) → mode manuel")
                    link?.close()
                    link = null
                }
            }
            // 3) Dernier recours (leçon JamSync « tentative TCP quand même ») : l'utilisateur rejoint le Wi-Fi lui-même.
            if (socket == null) { method = "manuelle"; socket = manualConnect(sink, token) }
            log.i("TIMING", "connexion TCP établie ${System.currentTimeMillis() - started}ms après le début de session · méthode: $method")

            val connected: Socket = socket ?: throw ShareException(UiText.res(R.string.share_error_connection_impossible), "aucun socket")
            val closer = closeOnCancel(connected)
            try {
                receive(sink, connected, token, local, started)
            } finally {
                closer.cancel()
            }
        } finally {
            runCatching { socket?.close() }
            link?.close()
            log.i("SESSION", "ressources réseau libérées")
        }
    }

    /** Connexion TCP directe à l'adresse de l'émetteur, seulement si elle est dans NOTRE sous-réseau. Null sinon. */
    private suspend fun connectViaSharedWifi(sink: ShareStateSink, token: ShareToken): Socket? {
        val advertised = (token.lanHosts + listOfNotNull(token.ipHint)).distinct()
        if (advertised.isEmpty()) return null
        val mine = LocalAddressFinder.siteLocalAddresses()
        val candidates = advertised.filter { host -> mine.any { LocalAddressFinder.sameSubnet24(it, host) } }
        log.i("LAN", "mes adresses=$mine · adresses annoncées par l'émetteur=$advertised · sur le même sous-réseau=$candidates")
        if (candidates.isEmpty()) return null
        sink.update { it.copy(stage = ShareStage.CONNECTING, message = UiText.res(R.string.share_stage_same_network)) }
        return withContext(Dispatchers.IO) {
            for (host in candidates) {
                val attempt = sockets.socketFor(host)
                try {
                    attempt.connect(InetSocketAddress(host, token.port), ShareConfig.LAN_CONNECT_TIMEOUT_MS)
                    attempt.tcpNoDelay = true
                    attempt.soTimeout = 10_000
                    log.i("LAN", "connecté directement à $host:${token.port} (réseau commun, sans lien à créer)")
                    return@withContext attempt
                } catch (e: Exception) {
                    runCatching { attempt.close() }
                    log.w("LAN", "échec $host:${token.port}: ${e.javaClass.simpleName} ${e.message}")
                }
            }
            null
        }
    }

    /**
     * Mode manuel : l'utilisateur rejoint LUI-MÊME le Wi-Fi de l'émetteur dans les réglages Android (le SSID et le
     * mot de passe sont affichés à l'écran) ; on retente la connexion TCP toutes les 1,5 s jusqu'à réussite.
     * C'est la voie qui contourne la boîte de dialogue / le scan automatique d'Android quand ils échouent.
     */
    private suspend fun manualConnect(sink: ShareStateSink, token: ShareToken): Socket {
        val hosts = (listOfNotNull(token.ipHint) + token.lanHosts).filter { it.isNotBlank() }.distinct()
        if (hosts.isEmpty()) throw ShareException(UiText.res(R.string.share_error_unreachable), "mode manuel: aucune adresse annoncée dans le code")
        val sameWifi = token.transport == ShareTransport.LAN
        log.i("MANUEL", "attente d'une connexion manuelle (même Wi-Fi=$sameWifi) ssid=${token.ssid} adresses=$hosts, jusqu'à ${ShareConfig.MANUAL_WAIT_MS}ms")
        sink.update {
            it.copy(
                stage = ShareStage.CONNECTING, manualJoin = true, linkSsid = token.ssid, linkPassphrase = token.passphrase,
                message = if (sameWifi) UiText.res(R.string.share_error_join_same_wifi)
                else UiText.res(R.string.share_error_auto_join_failed),
            )
        }
        val deadline = System.currentTimeMillis() + ShareConfig.MANUAL_WAIT_MS
        return withContext(Dispatchers.IO) {
            var attempt = 0
            while (System.currentTimeMillis() < deadline) {
                ensureActive()
                attempt++
                for (host in hosts) {
                    val candidate = sockets.socketFor(host)
                    try {
                        candidate.connect(InetSocketAddress(host, token.port), 1_500)
                        candidate.tcpNoDelay = true
                        candidate.soTimeout = 10_000
                        log.i("MANUEL", "connecté à $host:${token.port} (tentative $attempt)")
                        sink.update { it.copy(manualJoin = false) }
                        return@withContext candidate
                    } catch (e: Exception) {
                        runCatching { candidate.close() }
                        if (attempt == 1 || attempt % 10 == 0) log.w("MANUEL", "tentative $attempt sur $host: ${e.javaClass.simpleName} ${e.message}")
                    }
                }
                delay(1_500)
            }
            throw ShareException(
                UiText.res(R.string.share_error_unreachable_same_wifi),
                "mode manuel: délai de ${ShareConfig.MANUAL_WAIT_MS}ms dépassé (adresses=$hosts)",
            )
        }
    }

    private suspend fun connect(link: ReceiverLink, token: ShareToken): Socket = withContext(Dispatchers.IO) {
        val begin = System.currentTimeMillis()
        val deadline = begin + ShareConfig.CONNECT_WINDOW_MS
        var attempt = 0
        var bindFailures = 0
        var lastError: Exception? = null
        while (System.currentTimeMillis() < deadline) {
            ensureActive()
            val hosts = link.hostCandidates()
            attempt++
            log.i("CLIENT", "tentative $attempt: adresses candidates=$hosts port=${token.port}")
            for (host in hosts) {
                var socket: Socket? = null
                try {
                    // Juste après la jonction, Android peut refuser de lier le socket au réseau (EPERM, vu sur Xiaomi / Android 16) :
                    // on réessaie, puis après 3 échecs on lie le processus entier au réseau.
                    socket = link.newSocket(forceProcessBinding = bindFailures >= 3)
                    socket.connect(InetSocketAddress(host, token.port), ShareConfig.CONNECT_ATTEMPT_TIMEOUT_MS)
                    socket.tcpNoDelay = true
                    socket.soTimeout = 10_000
                    log.i("CLIENT", "connecté à $host:${token.port} après ${System.currentTimeMillis() - begin}ms (tentative $attempt)")
                    return@withContext socket
                } catch (e: Exception) {
                    lastError = e
                    runCatching { socket?.close() }
                    if (e.message?.contains("Binding socket") == true) bindFailures++
                    log.w("CLIENT", "échec $host:${token.port}: ${e.javaClass.simpleName} ${e.message}" + if (bindFailures > 0) " (échecs de liaison au réseau: $bindFailures)" else "")
                }
            }
            delay(700)
        }
        throw ShareException(
            UiText.res(R.string.share_error_unreachable_closer),
            "connexion TCP impossible après $attempt tentative(s): ${lastError?.javaClass?.simpleName} ${lastError?.message}",
        )
    }

    private suspend fun receive(sink: ShareStateSink, socket: Socket, token: ShareToken, local: PeerInfo, started: Long): ShareSummary {
        sink.update { it.copy(stage = ShareStage.HANDSHAKE, message = UiText.res(R.string.share_stage_handshake)) }
        val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
        val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 64 * 1024))
        val tHandshake = System.currentTimeMillis()
        val session = withContext(Dispatchers.IO) { handshake.asReceiver(input, output, token, local) }
        log.i("TIMING", "poignée de main chiffrée en ${System.currentTimeMillis() - tHandshake}ms")
        val ch = session.channel
        val peer = session.peer
        socket.soTimeout = ShareConfig.SOCKET_IDLE_TIMEOUT_MS
        sink.update { it.copy(peerName = peer.deviceName, message = UiText.res(R.string.share_stage_receiving_list)) }
        log.i("COMPAT", "pair=${peer.describe()} · analyses compatibles: features=${peer.featuresVersion == local.featuresVersion} dj=${peer.djVersion == local.djVersion}")

        // ── Manifeste ───────────────────────────────────────────────
        var playlistName: String? = null // renseigné si l'émetteur partage une playlist entière
        val entries = withContext(Dispatchers.IO) {
            val begin = ManifestCodec.parseBeginFull(ch.expect(FrameType.MANIFEST_BEGIN).text())
            val count = begin.count
            playlistName = begin.playlist
            log.i("MANIFEST", "annoncé: $count entrée(s), ${begin.totalBytes} octets, playlist=${begin.playlist ?: "aucune (sélection libre)"}")
            val list = ArrayList<ManifestEntry>(count)
            while (true) {
                val frame = ch.receive()
                when (frame.type) {
                    FrameType.MANIFEST_PART -> list.addAll(ManifestCodec.parsePart(frame.text()))
                    FrameType.MANIFEST_END -> break
                    FrameType.CANCEL -> throw ShareCancelledException(UiText.res(R.string.share_error_peer_cancelled))
                    else -> throw ShareException(UiText.res(R.string.share_error_unexpected_exchange), "trame ${FrameType.name(frame.type)} dans le manifeste")
                }
            }
            list
        }
        log.i("MANIFEST", "reçu: ${entries.size} entrée(s)")

        // ── Déduplication (toute la bibliothèque) + proposition ─────────
        val tDedupe = System.currentTimeMillis()
        val found = duplicates.find(entries) { d, t -> sink.update { it.copy(message = UiText.res(R.string.share_stage_dedup, d, t)) } }
        log.i("TIMING", "dédoublonnage en ${System.currentTimeMillis() - tDedupe}ms")
        val exact = found.exact
        val similar = found.similar
        val fresh = entries.filter { it.index !in exact && it.index !in similar }
        val freshBytes = fresh.sumOf { it.sizeBytes }
        if (fresh.isEmpty() && similar.isEmpty()) {
            withContext(Dispatchers.IO) { ch.sendText(FrameType.DECISION, DecisionCodec.encode(true, exact)) }
            withContext(Dispatchers.IO) { runCatching { ch.expect(FrameType.DONE); ch.send(FrameType.DONE_ACK) } }
            log.i("SESSION", "tout est déjà présent (fichiers identiques): rien à recevoir")
            val createdPlaylist = playlistName?.let { playlistWriter.createFromShare(it, entries, found.localIds, emptyList()) }
            return ShareSummary(0, exact.size, 0, 0, System.currentTimeMillis() - started, playlist = createdPlaylist)
        }
        val offer = ShareOffer(
            peer.deviceName, entries.size, entries.sumOf { it.sizeBytes }, exact.size, similar.size,
            fresh.size, freshBytes, entries.filter { it.index in similar }.sumOf { it.sizeBytes }, freeBytes(),
        )
        log.i(
            "OFFRE",
            "titres=${offer.totalTracks} identiques=${offer.duplicates} même-titre-autre-fichier=${offer.similar} nouveaux=${offer.newTracks} " +
                    "octets nouveaux=${offer.newBytes} octets même-titre=${offer.similarBytes} libre=${offer.freeBytes}",
        )
        val tAsk = System.currentTimeMillis()
        val choice = sink.askAcceptance(offer)
        log.i("TIMING", "décision de l'utilisateur après ${System.currentTimeMillis() - tAsk}ms · ignorer les autres versions=${choice.skipSimilar}")
        val skip: Set<Int> = if (choice.skipSimilar) exact + similar else exact
        if (!choice.accepted) {
            withContext(Dispatchers.IO) { ch.sendText(FrameType.DECISION, DecisionCodec.encode(false, skip)) }
            throw ShareCancelledException(UiText.res(R.string.share_error_you_declined))
        }
        if (!offer.enoughSpace(choice.skipSimilar)) {
            throw ShareException(UiText.res(R.string.share_error_not_enough_space), "libre=${offer.freeBytes} requis=${offer.bytesToReceive(choice.skipSimilar)}")
        }
        val toReceive = entries.filter { it.index !in skip }
        withContext(Dispatchers.IO) { ch.sendText(FrameType.DECISION, DecisionCodec.encode(true, skip)) }
        if (toReceive.isEmpty()) {
            withContext(Dispatchers.IO) { runCatching { ch.expect(FrameType.DONE); ch.send(FrameType.DONE_ACK) } }
            log.i("SESSION", "rien de nouveau à recevoir (déjà présent: ${skip.size})")
            val createdPlaylist = playlistName?.let { playlistWriter.createFromShare(it, entries, found.localIds, emptyList()) }
            return ShareSummary(0, skip.size, 0, 0, System.currentTimeMillis() - started, playlist = createdPlaylist)
        }

        // ── Réception ────────────────────────────────────────────────
        val receiveBytes = toReceive.sumOf { it.sizeBytes }
        sink.update {
            it.copy(
                stage = ShareStage.TRANSFERRING, totalTracks = toReceive.size, doneTracks = 0, failedTracks = 0,
                skippedTracks = skip.size, bytesTotal = receiveBytes, bytesDone = 0, message = null,
            )
        }
        val byIndex = toReceive.associateBy { it.index }
        val transferStart = System.currentTimeMillis()
        val ticker = ProgressTicker(sink) { log.i("PROGRESS", it) }
        val job = coroutineContext[Job]!!
        val check: () -> Unit = { job.ensureActive() }
        val received = ArrayList<ReceivedItem>()
        var failed = 0
        var bytes = 0L
        var emitterFailed = 0
        val watchdog = kotlinx.coroutines.CoroutineScope(coroutineContext).stallWatchdog(ticker, socket, ShareConfig.STALL_TIMEOUT_MS, log, "récepteur")
        try {
            withContext(Dispatchers.IO) {
                while (true) {
                    val frame = ch.receive()
                    when (frame.type) {
                        FrameType.TRACK_HEADER -> {
                            val header = TrackCodec.parseHeader(frame.text())
                            val entry = byIndex[header.index]
                                ?: throw ShareException(UiText.res(R.string.share_error_unexpected_exchange), "titre inattendu idx=${header.index}")
                            sink.update { it.copy(currentTitle = entry.title) }
                            val result = trackReceiver.receive(ch, header, entry, ticker, check)
                            if (result != null) {
                                received.add(ReceivedItem(result.path, result.sha256, header))
                                bytes += entry.sizeBytes
                            } else failed++
                            sink.update { it.copy(doneTracks = received.size, failedTracks = failed) }
                        }
                        FrameType.DONE -> {
                            emitterFailed = runCatching { JSONObject(frame.text()).optInt("failed") }.getOrDefault(0)
                            ch.send(FrameType.DONE_ACK)
                            break
                        }
                        FrameType.CANCEL -> throw ShareCancelledException(UiText.res(R.string.share_error_peer_cancelled))
                        else -> throw ShareException(UiText.res(R.string.share_error_unexpected_exchange), "trame ${FrameType.name(frame.type)} pendant le transfert")
                    }
                }
            }
        } finally {
            watchdog.cancel()
        }
        ticker.flush()
        val transferMs = System.currentTimeMillis() - transferStart
        log.i("TIMING", "transfert: ${transferMs}ms pour $bytes octets → ${if (transferMs > 0) bytes * 1000 / transferMs / 1024 else 0} Ko/s en moyenne")
        log.i("SESSION", "transfert terminé: reçus=${received.size} échecs locaux=$failed échecs émetteur=$emitterFailed")

        // ── Intégration à la bibliothèque ────────────────────────────
        sink.update { it.copy(stage = ShareStage.FINALIZING, message = UiText.res(R.string.share_stage_finalizing)) }
        val tIntegrate = System.currentTimeMillis()
        val integration = integrator.integrate(received) { step -> sink.update { it.copy(message = step) } }
        log.i("TIMING", "intégration bibliothèque (indexation + scan + analyses) en ${System.currentTimeMillis() - tIntegrate}ms")
        // Playlist partagée : recréée dans l'ordre de l'émetteur (fichiers reçus + versions locales déjà présentes).
        val createdPlaylist = playlistName?.let { playlistWriter.createFromShare(it, entries, found.localIds, received) }
        val summary = ShareSummary(
            sent = integration.added, skipped = skip.size, failed = failed + emitterFailed + integration.notFound,
            bytes = bytes, durationMs = System.currentTimeMillis() - transferStart,
            featuresImported = integration.featuresImported, djImported = integration.djImported,
            playlist = createdPlaylist,
        )
        log.banner("RÉCEPTEUR — terminé: ${summary.toText(ShareRole.RECEIVER)}")
        return summary
    }

    private fun freeBytes(): Long =
        runCatching {
            (StatFs(Environment.getExternalStorageDirectory().path).availableBytes - ShareConfig.FREE_SPACE_MARGIN_BYTES).coerceAtLeast(0L)
        }.getOrDefault(-1L)
}