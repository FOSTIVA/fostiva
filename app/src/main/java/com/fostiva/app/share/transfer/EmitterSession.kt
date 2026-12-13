package com.fostiva.app.share.transfer

import android.content.Context
import com.fostiva.app.R
import com.fostiva.app.data.entity.SongEntity
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.data.SelectionResolver
import com.fostiva.app.share.data.SongHashStore
import com.fostiva.app.share.link.HomeWifi
import com.fostiva.app.share.link.LinkProviderRegistry
import com.fostiva.app.share.link.LocalAddressFinder
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareCancelledException
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.model.ShareStage
import com.fostiva.app.share.model.ShareSummary
import com.fostiva.app.share.model.ShareTransport
import com.fostiva.app.share.nfc.NfcPreferredService
import com.fostiva.app.share.nfc.NfcTokenHolder
import com.fostiva.app.share.protocol.DecisionCodec
import com.fostiva.app.share.protocol.FrameType
import com.fostiva.app.share.protocol.Handshake
import com.fostiva.app.share.protocol.ManifestCodec
import com.fostiva.app.share.protocol.ManifestEntry
import com.fostiva.app.share.protocol.PeerInfo
import com.fostiva.app.share.protocol.SecureSession
import com.fostiva.app.share.protocol.TrackCodec
import com.fostiva.app.share.token.ShareToken
import com.fostiva.app.share.token.ShareTokenCodec
import com.fostiva.app.share.token.ShareTokenFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.inject.Inject
import kotlin.coroutines.coroutineContext

/**
 * Session côté ÉMETTEUR : prépare les hashs (en parallèle) → ouvre le lien Wi-Fi → affiche le jeton (QR + NFC)
 * → attend le récepteur → poignée de main chiffrée → manifeste → décision → envoi des titres → fin.
 */
class EmitterSession @Inject constructor(
    @ApplicationContext private val context: Context,
    private val registry: LinkProviderRegistry,
    private val resolver: SelectionResolver,
    private val hashStore: SongHashStore,
    private val handshake: Handshake,
    private val sender: TrackSender,
    private val contextLogger: SessionContextLogger,
    private val log: ShareLog,
) {
    suspend fun run(sink: ShareStateSink, sessionId: String, songIds: List<Long>, preferred: ShareTransport?, playlistName: String? = null): ShareSummary =
        coroutineScope {
            val started = System.currentTimeMillis()
            log.setSession(sessionId)
            log.banner("ÉMETTEUR — début de session")
            contextLogger.log("ÉMETTEUR")
            val local = PeerInfo.local(context)
            log.i("SESSION", "identité locale: ${local.describe()} · mode préféré=${preferred?.name ?: "auto"}")
            sink.update { it.copy(stage = ShareStage.PREPARING, message = UiText.res(R.string.share_stage_preparing)) }

            val songs = resolver.byIds(songIds)
            if (songs.isEmpty()) throw ShareException(UiText.res(R.string.share_error_no_track_to_share), "sélection vide après résolution")
            log.i("SELECTION", "${songs.size} titre(s) demandé(s)=${songIds.size}, ${songs.sumOf { it.fileSizeBytes }} octets au total · playlist partagée=${playlistName ?: "non (sélection libre)"}")
            sink.update { it.copy(totalTracks = songs.size) }

            val hashing = async {
                hashStore.ensureAll(songs) { done, total ->
                    sink.update { it.copy(message = UiText.res(R.string.share_stage_preparing_files, done, total)) }
                }.also { sink.update { s -> s.copy(message = null) } }
            }

            // Adresses du Wi-Fi habituel, relevées AVANT de créer le hotspot : un récepteur sur le même Wi-Fi se connectera directement.
            val lanHosts = LocalAddressFinder.siteLocalAddresses()
            log.i("LAN", "adresses Wi-Fi de l'émetteur (pour la connexion directe) = $lanHosts")
            val link = registry.openEmitter(preferred)
            val tLink = System.currentTimeMillis()
            log.i("TIMING", "lien ${link.transport.name} prêt ${tLink - started}ms après le début de session")
            val server = ServerSocket(0)
            var socket: Socket? = null
            val serverCloser = closeOnCancel(server)
            try {
                val token = ShareToken(
                    sessionId, ShareTokenFactory.newSecret(), link.transport, link.ssid, link.passphrase,
                    link.security, server.localPort, link.ipHint, context.packageName, lanHosts, link.hidden,
                )
                val url = ShareTokenCodec.encode(token)
                log.i("TOKEN", "jeton prêt: ${token.describe()} · URL de ${url.length} caractères · serveur sur le port ${server.localPort}")
                NfcTokenHolder.set(url)
                log.i("NFC", "jeton diffusé par émulation NFC · état=${NfcPreferredService.status(context)} · message NDEF=${NfcTokenHolder.ndefBytes(context.packageName)?.size} octets (identique au QR : même URL)")
                sink.update {
                    it.copy(
                        stage = ShareStage.WAITING_PEER, transport = link.transport, tokenUrl = url,
                        linkSsid = link.ssid, linkPassphrase = link.passphrase, homeWifiMhz = HomeWifi.frequencyMhz(context),
                    )
                }

                val accepted = acceptPeer(server, token, local)
                socket = accepted.first
                NfcTokenHolder.clear()
                log.i("TIMING", "pair connecté et canal chiffré ${System.currentTimeMillis() - tLink}ms après que le lien soit prêt (attente du récepteur incluse)")
                val socketCloser = closeOnCancel(accepted.first)
                try {
                    transfer(sink, accepted.first, accepted.second, songs, hashing, started, playlistName)
                } finally {
                    socketCloser.cancel()
                }
            } finally {
                serverCloser.cancel()
                NfcTokenHolder.clear()
                runCatching { server.close() }
                runCatching { socket?.close() }
                link.close()
                log.i("SESSION", "ressources réseau libérées")
            }
        }

    /** Attend un récepteur valide ; une connexion étrangère ou mauvaise (mauvaise session) est rejetée sans arrêter l'attente. */
    private suspend fun acceptPeer(server: ServerSocket, token: ShareToken, local: PeerInfo): Pair<Socket, SecureSession> =
        withContext(Dispatchers.IO) {
            server.soTimeout = 1000
            val deadline = System.currentTimeMillis() + ShareConfig.SESSION_TTL_MS
            while (true) {
                ensureActive()
                if (System.currentTimeMillis() > deadline)
                    throw ShareException(UiText.res(R.string.share_error_code_expired), "TTL ${ShareConfig.SESSION_TTL_MS}ms dépassé")
                val socket = try {
                    server.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (e: SocketException) {
                    // Serveur fermé par une annulation / un changement de mode : c'est une annulation, pas une panne.
                    ensureActive()
                    throw e
                }
                log.i("SERVER", "connexion entrante de ${socket.inetAddress?.hostAddress}")
                try {
                    socket.soTimeout = 10_000
                    socket.tcpNoDelay = true
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 64 * 1024))
                    val session = handshake.asEmitter(input, output, token, local)
                    socket.soTimeout = ShareConfig.SOCKET_IDLE_TIMEOUT_MS
                    return@withContext socket to session
                } catch (e: Exception) {
                    log.w("SERVER", "connexion rejetée: ${e.javaClass.simpleName} ${e.message}")
                    runCatching { socket.close() }
                }
            }
            throw IllegalStateException("inatteignable")
        }

    private suspend fun transfer(
        sink: ShareStateSink,
        socket: Socket,
        session: SecureSession,
        songs: List<SongEntity>,
        hashes: Deferred<Map<Long, String>>,
        started: Long,
        playlistName: String?,
    ): ShareSummary {
        val ch = session.channel
        val peer = session.peer
        sink.update { it.copy(stage = ShareStage.HANDSHAKE, peerName = peer.deviceName, message = UiText.res(R.string.share_stage_preparing_list)) }
        val local = PeerInfo.local(context)
        log.i("COMPAT", "pair=${peer.describe()} · analyses compatibles: features=${peer.featuresVersion == local.featuresVersion} dj=${peer.djVersion == local.djVersion}")

        val hashMap = hashes.await()
        log.i("HASH", "empreintes prêtes pour ${songs.size} titre(s), ${System.currentTimeMillis() - started}ms après le début de session")
        val entries = songs.mapIndexed { i, s ->
            ManifestEntry(
                index = i,
                title = s.title.ifBlank { File(s.filePath).nameWithoutExtension },
                artist = s.artist, album = s.album, sizeBytes = s.fileSizeBytes, durationMs = s.durationMs,
                sha256 = hashMap.getValue(s.id),
                ext = File(s.filePath).extension.ifBlank { s.format }.lowercase(),
            )
        }
        val totalBytes = entries.sumOf { it.sizeBytes }
        val tManifest = System.currentTimeMillis()
        withContext(Dispatchers.IO) {
            ch.sendText(FrameType.MANIFEST_BEGIN, ManifestCodec.begin(entries.size, totalBytes, playlistName))
            entries.chunked(ShareConfig.MANIFEST_PART_SIZE).forEach { ch.sendText(FrameType.MANIFEST_PART, ManifestCodec.part(it)) }
            ch.send(FrameType.MANIFEST_END)
        }
        log.i("MANIFEST", "envoyé: ${entries.size} entrée(s), $totalBytes octets, playlist=${playlistName ?: "aucune"}")
        sink.update { it.copy(stage = ShareStage.AWAITING_ACCEPT, message = UiText.res(R.string.share_stage_waiting_reply, peer.deviceName)) }

        socket.soTimeout = ShareConfig.ACCEPT_WAIT_TIMEOUT_MS.toInt()
        val decision = withContext(Dispatchers.IO) { DecisionCodec.decode(ch.expect(FrameType.DECISION).text()) }
        socket.soTimeout = ShareConfig.SOCKET_IDLE_TIMEOUT_MS
        log.i("TIMING", "décision du récepteur reçue ${System.currentTimeMillis() - tManifest}ms après l'envoi de la liste (dédoublonnage + choix de l'utilisateur)")
        if (!decision.accept) throw ShareCancelledException(UiText.res(R.string.share_error_peer_declined, peer.deviceName))

        val toSend = entries.filter { it.index !in decision.skip }
        val sendBytes = toSend.sumOf { it.sizeBytes }
        log.i("DECISION", "accepté: ${toSend.size} titre(s) à envoyer ($sendBytes octets), ${decision.skip.size} déjà présent(s) chez le récepteur")
        sink.update {
            it.copy(
                stage = ShareStage.TRANSFERRING, totalTracks = toSend.size, doneTracks = 0, failedTracks = 0,
                skippedTracks = decision.skip.size, bytesTotal = sendBytes, bytesDone = 0, message = null,
            )
        }

        val transferStart = System.currentTimeMillis()
        val ticker = ProgressTicker(sink) { log.i("PROGRESS", it) }
        val job = coroutineContext[Job]!!
        val check: () -> Unit = { job.ensureActive() }
        var sent = 0
        var failed = 0
        var bytes = 0L
        val watchdog = kotlinx.coroutines.CoroutineScope(coroutineContext).stallWatchdog(ticker, socket, ShareConfig.STALL_TIMEOUT_MS, log, "émetteur")
        try {
            for (entry in toSend) {
                sink.update { it.copy(currentTitle = entry.title) }
                val outcome = withContext(Dispatchers.IO) { sender.send(ch, entry.index, songs[entry.index], ticker, check) }
                if (outcome.ok) { sent++; bytes += outcome.bytes } else failed++
                sink.update { it.copy(doneTracks = sent, failedTracks = failed) }
            }
            ticker.flush()
            withContext(Dispatchers.IO) {
                ch.sendText(FrameType.DONE, TrackCodec.done(sent, failed))
                runCatching { ch.expect(FrameType.DONE_ACK) }.onFailure { log.w("SESSION", "pas d'accusé de fin du récepteur: ${it.message}") }
            }
        } finally {
            watchdog.cancel()
        }
        val transferMs = System.currentTimeMillis() - transferStart
        log.i("TIMING", "transfert: ${transferMs}ms pour $bytes octets → ${if (transferMs > 0) bytes * 1000 / transferMs / 1024 else 0} Ko/s en moyenne · envoyés=$sent échecs=$failed ignorés=${decision.skip.size}")
        val summary = ShareSummary(sent, decision.skip.size, failed, bytes, transferMs)
        log.banner("ÉMETTEUR — terminé: ${summary.toText(com.fostiva.app.share.model.ShareRole.EMITTER)}")
        return summary
    }
}