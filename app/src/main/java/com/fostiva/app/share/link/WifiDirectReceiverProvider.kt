package com.fostiva.app.share.link

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.model.ShareTransport
import com.fostiva.app.share.token.ShareToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Récepteur « Wi-Fi Direct » : rejoint le groupe de l'émetteur avec WifiP2pManager.connect.
 *
 * Robustesse (constaté dans les logs) : la PREMIÈRE tentative après le lancement peut ne jamais former le groupe alors
 * que les suivantes marchent en 3 à 9 s. On fait donc jusqu'à [P2P_ATTEMPTS] tentatives de [P2P_ATTEMPT_MS] chacune
 * (annulation de la demande puis nouvel essai) avant le repli : le propriétaire d'un groupe Wi-Fi Direct est aussi un
 * point d'accès Wi-Fi classique, donc on tente alors WifiNetworkSpecifier avec le même SSID / mot de passe.
 */
@Singleton
class WifiDirectReceiverProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val joiner: NetworkSpecifierJoiner,
    private val log: ShareLog,
) : ReceiverLinkProvider {

    override val transport = ShareTransport.WIFI_DIRECT

    private class Formed(val ownerIp: String?)

    override suspend fun join(token: ShareToken): ReceiverLink {
        try {
            return withTimeout(P2P_TOTAL_TIMEOUT_MS) { joinViaP2p(token) }
        } catch (e: TimeoutCancellationException) {
            log.w("LINK", "[WIFI_DIRECT] connexion P2P native: délai total de ${P2P_TOTAL_TIMEOUT_MS}ms dépassé → repli WifiNetworkSpecifier")
        } catch (e: ShareException) {
            log.w("LINK", "[WIFI_DIRECT] connexion P2P native échouée (${e.technical}) → repli WifiNetworkSpecifier")
        }
        return joiner.join(
            ssid = token.ssid, passphrase = token.passphrase, security = token.security,
            timeoutMs = ShareConfig.RECEIVER_JOIN_TIMEOUT_MS, hint = token.ipHint, label = "WIFI_DIRECT/repli",
        )
    }

    @SuppressLint("MissingPermission")
    private suspend fun joinViaP2p(token: ShareToken): ReceiverLink {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw ShareException(UiText.res(R.string.share_android_version_required), "API 29 requise (SDK ${Build.VERSION.SDK_INT})")
        }
        val manager = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
            ?: throw ShareException(UiText.res(R.string.share_error_wifi_direct_unavailable), "WIFI_P2P_SERVICE absent")
        val channel = manager.initialize(context, Looper.getMainLooper(), null)
            ?: throw ShareException(UiText.res(R.string.share_error_wifi_direct_unavailable), "initialize a renvoyé null")
        val config = WifiP2pConfig.Builder().setNetworkName(token.ssid).setPassphrase(token.passphrase).enablePersistentMode(false).build()
        val begin = System.currentTimeMillis()

        for (attempt in 1..P2P_ATTEMPTS) {
            log.i("LINK", "[WIFI_DIRECT] connect(P2P) tentative $attempt/$P2P_ATTEMPTS ssid=${token.ssid}")
            val formed = withTimeoutOrNull(P2P_ATTEMPT_MS) { connectOnce(manager, channel, config) }
            if (formed != null) {
                log.i("LINK", "[WIFI_DIRECT] groupe rejoint en ${System.currentTimeMillis() - begin}ms (tentative $attempt) propriétaire=${formed.ownerIp}")
                return ReceiverLink(
                    network = null,
                    hostCandidates = { listOfNotNull(token.ipHint, formed.ownerIp, DEFAULT_GROUP_OWNER_IP).distinct() },
                    onClose = {
                        log.i("LINK", "[WIFI_DIRECT] déconnexion du groupe")
                        manager.removeGroup(channel, null)
                        runCatching { channel.close() }
                    },
                )
            }
            log.w("LINK", "[WIFI_DIRECT] groupe non formé après ${P2P_ATTEMPT_MS}ms (tentative $attempt/$P2P_ATTEMPTS)")
            delay(800)
        }
        runCatching { channel.close() }
        throw ShareException(UiText.res(R.string.share_error_wifi_direct_connect_failed), "groupe non formé après $P2P_ATTEMPTS tentative(s) de ${P2P_ATTEMPT_MS}ms")
    }

    /** Une tentative : demande de connexion puis attente de la formation du groupe. Annulable (délai, utilisateur). */
    @SuppressLint("MissingPermission")
    private suspend fun connectOnce(manager: WifiP2pManager, channel: WifiP2pManager.Channel, config: WifiP2pConfig): Formed {
        var receiver: BroadcastReceiver? = null
        try {
            return suspendCancellableCoroutine<Formed> { cont ->
                fun check() {
                    manager.requestConnectionInfo(channel) { info ->
                        log.i("LINK", "[WIFI_DIRECT] état du groupe: formé=${info?.groupFormed} propriétaire=${info?.isGroupOwner} adresse du propriétaire=${info?.groupOwnerAddress?.hostAddress}")
                        if (info != null && info.groupFormed && !info.isGroupOwner && cont.isActive) {
                            cont.resume(Formed(info.groupOwnerAddress?.hostAddress))
                        }
                    }
                }
                val connectionReceiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context?, intent: Intent?) { check() }
                }
                receiver = connectionReceiver
                ContextCompat.registerReceiver(
                    context, connectionReceiver, IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                try {
                    manager.connect(channel, config, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() { log.i("LINK", "[WIFI_DIRECT] connect accepté, attente de la formation du groupe"); check() }
                        override fun onFailure(reason: Int) {
                            if (cont.isActive) cont.resumeWithException(
                                ShareException(UiText.res(R.string.share_error_wifi_direct_connect_refused), "connect onFailure reason=$reason (${p2pReason(reason)})")
                            )
                        }
                    })
                } catch (e: Exception) {
                    cont.resumeWithException(ShareException(UiText.res(R.string.share_error_wifi_direct_connect_failed), "connect: ${e.javaClass.simpleName} ${e.message}", e))
                }
                cont.invokeOnCancellation { runCatching { manager.cancelConnect(channel, null) } }
            }
        } finally {
            receiver?.let { runCatching { context.unregisterReceiver(it) } }
        }
    }

    private fun p2pReason(reason: Int): String = when (reason) {
        WifiP2pManager.ERROR -> "ERROR"
        WifiP2pManager.P2P_UNSUPPORTED -> "P2P_UNSUPPORTED"
        WifiP2pManager.BUSY -> "BUSY (Wi-Fi Direct occupé)"
        WifiP2pManager.NO_SERVICE_REQUESTS -> "NO_SERVICE_REQUESTS"
        else -> "?"
    }

    private companion object {
        const val P2P_ATTEMPT_MS = 8_000L
        const val P2P_ATTEMPTS = 2
        const val P2P_TOTAL_TIMEOUT_MS = 20_000L
        const val DEFAULT_GROUP_OWNER_IP = "192.168.49.1"
    }
}