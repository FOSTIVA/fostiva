package com.fostiva.app.share.link

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.model.ShareTransport
import com.fostiva.app.share.token.ShareTokenFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Émetteur « Wi-Fi Direct » : crée un groupe dont NOUS choisissons le nom et le mot de passe
 * (WifiP2pConfig.Builder, Android 10+), donc connus d'avance et mis dans le jeton.
 */
@Singleton
class WifiDirectEmitterProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: ShareLog,
) : EmitterLinkProvider {

    override val transport = ShareTransport.WIFI_DIRECT

    @SuppressLint("MissingPermission")
    override suspend fun open(): EmitterLink {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw ShareException(UiText.res(R.string.share_android_version_required), "API 29 requise (SDK ${Build.VERSION.SDK_INT})")
        }
        val manager = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
            ?: throw ShareException(UiText.res(R.string.share_error_wifi_direct_not_on_phone), "WIFI_P2P_SERVICE absent")
        val channel = manager.initialize(context, Looper.getMainLooper(), null)
            ?: throw ShareException(UiText.res(R.string.share_error_wifi_direct_cannot_start), "WifiP2pManager.initialize a renvoyé null")

        // Un groupe laissé par une session précédente empêcherait d'en créer un nouveau.
        manager.removeGroup(channel, null)
        val before = LocalAddressFinder.snapshot()
        val ssid = ShareTokenFactory.newGroupName()
        val pass = ShareTokenFactory.newPassphrase()
        val config = WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass).enablePersistentMode(false)
            // Bande 2,4 GHz imposée : visible par TOUS les téléphones (pas de canal 5 GHz DFS invisible pour certains modèles).
            .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ).build()
        log.i("LINK", "[WIFI_DIRECT] createGroup ssid=$ssid")
        val started = System.currentTimeMillis()

        suspendCancellableCoroutine<Unit> { cont ->
            try {
                manager.createGroup(channel, config, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() { if (cont.isActive) cont.resume(Unit) }
                    override fun onFailure(reason: Int) {
                        val name = when (reason) {
                            WifiP2pManager.P2P_UNSUPPORTED -> "P2P_UNSUPPORTED"; WifiP2pManager.ERROR -> "ERROR"
                            WifiP2pManager.BUSY -> "BUSY"; else -> "?"
                        }
                        if (cont.isActive) cont.resumeWithException(
                            ShareException(UiText.res(R.string.share_error_wifi_direct_group_named, name), "createGroup onFailure reason=$reason $name")
                        )
                    }
                })
            } catch (e: Exception) {
                cont.resumeWithException(ShareException(UiText.res(R.string.share_error_wifi_direct_group_failed), "createGroup: ${e.javaClass.simpleName} ${e.message}", e))
            }
        }
        val ip = LocalAddressFinder.awaitNewAddress(before, 4_000) ?: DEFAULT_GROUP_OWNER_IP
        log.i("LINK", "[WIFI_DIRECT] groupe prêt en ${System.currentTimeMillis() - started}ms ip=$ip (adresses: ${LocalAddressFinder.describeAll()})")
        return EmitterLink(transport, ssid, pass, 2, ip) {
            log.i("LINK", "[WIFI_DIRECT] fermeture du groupe")
            manager.removeGroup(channel, null)
            runCatching { channel.close() }
        }
    }

    private companion object {
        const val DEFAULT_GROUP_OWNER_IP = "192.168.49.1"
    }
}