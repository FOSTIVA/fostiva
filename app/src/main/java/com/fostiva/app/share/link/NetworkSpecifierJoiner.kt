package com.fostiva.app.share.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Rejoint un Wi-Fi précis (SSID + mot de passe) via WifiNetworkSpecifier (Android 10+). Android affiche une
 * boîte de dialogue système d'approbation : c'est le comportement normal et attendu côté récepteur.
 * Le réseau obtenu est « local seulement » : on lie les sockets à CE réseau, pas au réseau par défaut.
 *
 * DIAGNOSTIC : pendant l'attente, des scans Wi-Fi sont loggés (réseau cible visible ? fréquence, signal,
 * sécurité) pour savoir si un échec vient d'un réseau INVISIBLE (bande / canal / SSID caché) ou d'une
 * connexion refusée / non acceptée.
 */
@Singleton
class NetworkSpecifierJoiner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: ShareLog,
) {
    suspend fun join(
        ssid: String,
        passphrase: String,
        security: Int,
        timeoutMs: Long,
        hint: String?,
        label: String,
        hidden: Boolean = false,
    ): ReceiverLink = coroutineScope {
        // WifiNetworkSpecifier n'existe qu'à partir d'Android 10 (API 29) alors que minSdk = 26 : le partage est
        // déjà masqué en dessous (ShareConfig.isSupported), cette garde le garantit aussi pour l'analyse de code.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw ShareException(UiText.res(R.string.share_android_version_required), "API 29 requise (SDK ${Build.VERSION.SDK_INT})")
        }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val builder = WifiNetworkSpecifier.Builder().setSsid(ssid)
        if (security == 3) builder.setWpa3Passphrase(passphrase) else builder.setWpa2Passphrase(passphrase)
        if (hidden) builder.setIsHiddenSsid(true)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(builder.build())
            .build()
        log.i("LINK", "[$label] requestNetwork ssid=$ssid WPA$security caché=$hidden timeout=${timeoutMs}ms (une boîte de dialogue système peut s'afficher)")
        val started = System.currentTimeMillis()
        val diagnostics = launch { runDiagnostics(ssid, label) }

        try {
            suspendCancellableCoroutine<ReceiverLink> { cont ->
                lateinit var callback: ConnectivityManager.NetworkCallback
                callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        log.i("LINK", "[$label] réseau disponible après ${System.currentTimeMillis() - started}ms: $network")
                        if (!cont.isActive) { runCatching { cm.unregisterNetworkCallback(callback) }; return }
                        val bound = java.util.concurrent.atomic.AtomicBoolean(false)
                        val link = ReceiverLink(
                            network = network,
                            hostCandidates = { ReceiverAddressResolver.candidates(cm, network, hint) },
                            onClose = {
                                if (bound.get()) runCatching { cm.bindProcessToNetwork(null) }
                                runCatching { cm.unregisterNetworkCallback(callback) }
                            },
                            bindProcess = {
                                if (cm.bindProcessToNetwork(network)) {
                                    bound.set(true)
                                    log.i("LINK", "[$label] processus lié au réseau $network (repli après échec de liaison du socket)")
                                }
                            },
                        )
                        cont.resume(link)
                    }

                    override fun onUnavailable() {
                        val elapsed = System.currentTimeMillis() - started
                        val timedOut = elapsed >= timeoutMs - 1_000
                        log.w("LINK", "[$label] réseau indisponible après ${elapsed}ms → ${if (timedOut) "DÉLAI (réseau introuvable ou boîte de dialogue ignorée)" else "REFUSÉ par l'utilisateur"}")
                        if (cont.isActive) cont.resumeWithException(
                            ShareException(
                                if (timedOut)
                                    UiText.res(R.string.share_error_wifi_not_found)
                                else UiText.res(R.string.share_error_wifi_refused),
                                "NetworkCallback.onUnavailable ($label) après ${elapsed}ms, ${if (timedOut) "délai" else "refus"}",
                            )
                        )
                    }

                    override fun onLinkPropertiesChanged(network: Network, props: LinkProperties) {
                        log.i("LINK", "[$label] propriétés réseau: adresses=${props.linkAddresses} routes=${props.routes.map { it.gateway }}")
                    }

                    override fun onLost(network: Network) {
                        log.w("LINK", "[$label] réseau perdu: $network")
                    }
                }
                try {
                    cm.requestNetwork(request, callback, timeoutMs.toInt())
                } catch (e: Exception) {
                    cont.resumeWithException(ShareException(UiText.res(R.string.share_error_wifi_connect_failed), "requestNetwork a échoué: ${e.message}", e))
                }
                cont.invokeOnCancellation { runCatching { cm.unregisterNetworkCallback(callback) } }
            }
        } finally {
            diagnostics.cancel()
        }
    }

    /** Scans loggés à ~1,5 s, ~6,5 s et ~14,5 s : le réseau cible est-il visible depuis ce téléphone ? */
    private suspend fun runDiagnostics(ssid: String, label: String) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        for (wait in longArrayOf(1_500, 5_000, 8_000)) {
            @Suppress("DEPRECATION")
            runCatching { wifi.startScan() }
            delay(wait)
            logScan(wifi, ssid, label)
        }
    }

    @Suppress("DEPRECATION")
    private fun logScan(wifi: WifiManager, ssid: String, label: String) {
        try {
            val all = wifi.scanResults
            val target = all.filter { it.SSID == ssid }
            val detail = if (target.isEmpty()) "ABSENTE de la liste (hors de portée, bande non gérée, ou SSID caché)"
            else target.joinToString { "${it.frequency} MHz, ${it.level} dBm, ${it.capabilities}" }
            log.i("LINK", "[$label] scan Wi-Fi: ${all.size} réseau(x) visible(s) · cible $ssid: $detail")
        } catch (e: SecurityException) {
            log.w("LINK", "[$label] scan Wi-Fi illisible (permission): ${e.message}")
        }
    }
}