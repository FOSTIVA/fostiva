package com.fostiva.app.share.link

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.model.ShareTransport
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Émetteur « hotspot local » : WifiManager.startLocalOnlyHotspot (pas d'accès Internet, SSID et mot de
 * passe imposés par le système). Les identifiants sont ensuite mis dans le jeton QR/NFC.
 */
@Singleton
class HotspotEmitterProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: ShareLog,
) : EmitterLinkProvider {

    override val transport = ShareTransport.HOTSPOT

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    override suspend fun open(): EmitterLink {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val before = LocalAddressFinder.snapshot()
        log.i("LINK", "[HOTSPOT] startLocalOnlyHotspot… (adresses avant: ${LocalAddressFinder.describeAll()})")
        val started = System.currentTimeMillis()

        val reservation = suspendCancellableCoroutine<WifiManager.LocalOnlyHotspotReservation> { cont ->
            try {
                wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                        if (cont.isActive) cont.resume(r) else r.close()
                    }
                    override fun onStopped() { log.w("LINK", "[HOTSPOT] arrêté par le système") }
                    override fun onFailed(reason: Int) {
                        val name = when (reason) {
                            ERROR_NO_CHANNEL -> "NO_CHANNEL"; ERROR_GENERIC -> "GENERIC"
                            ERROR_INCOMPATIBLE_MODE -> "INCOMPATIBLE_MODE (partage de connexion actif ?)"
                            ERROR_TETHERING_DISALLOWED -> "TETHERING_DISALLOWED"; else -> "?"
                        }
                        if (cont.isActive) cont.resumeWithException(
                            ShareException(UiText.res(R.string.share_error_hotspot_named, name), "LOHS onFailed reason=$reason $name")
                        )
                    }
                }, Handler(Looper.getMainLooper()))
            } catch (e: Exception) {
                cont.resumeWithException(ShareException(UiText.res(R.string.share_error_hotspot_failed), "startLocalOnlyHotspot: ${e.javaClass.simpleName} ${e.message}", e))
            }
        }

        var ssid: String? = null
        var pass: String? = null
        var security = 2
        var hidden = false
        var details = "(API < 30 : détails indisponibles)"
        if (Build.VERSION.SDK_INT >= 30) {
            val cfg = reservation.softApConfiguration
            ssid = cfg.ssid ?: if (Build.VERSION.SDK_INT >= 33) cfg.wifiSsid?.toString()?.trim('"') else null
            pass = cfg.passphrase
            if (cfg.securityType == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE) security = 3
            hidden = cfg.isHiddenSsid
            // La bande/le canal du hotspot ne sont pas lisibles via l'API publique : on loggue la fréquence du Wi-Fi
            // de la maison, car le hotspot partage en général le même canal (concurrence sur un seul canal).
            @Suppress("DEPRECATION")
            val homeMhz = runCatching { wifi.connectionInfo?.frequency }.getOrNull()
            details = "securityType=${cfg.securityType} caché=${cfg.isHiddenSsid} · Wi-Fi de la maison sur ${homeMhz ?: "?"} MHz"
        } else {
            val cfg = reservation.wifiConfiguration
            ssid = cfg?.SSID?.trim('"')
            pass = cfg?.preSharedKey?.trim('"')
        }
        if (ssid.isNullOrBlank() || pass.isNullOrBlank()) {
            reservation.close()
            throw ShareException(UiText.res(R.string.share_error_hotspot_no_credentials), "LOHS: ssid=$ssid pass=${if (pass.isNullOrBlank()) "vide" else "ok"}")
        }
        val ip = LocalAddressFinder.awaitNewAddress(before, 4_000)
        log.i("LINK", "[HOTSPOT] prêt en ${System.currentTimeMillis() - started}ms ssid=$ssid WPA$security ip=${ip ?: "non détectée"} · config réelle: $details (adresses: ${LocalAddressFinder.describeAll()})")
        return EmitterLink(transport, ssid, pass, security, ip, hidden) {
            log.i("LINK", "[HOTSPOT] fermeture")
            reservation.close()
        }
    }
}