package com.fostiva.app.share.link

import android.content.Context
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.model.ShareTransport
import com.fostiva.app.share.token.ShareToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Choisit le fournisseur de lien. Mode automatique côté émetteur : hotspot local, puis Wi-Fi Direct, puis
 * « même Wi-Fi » en dernier recours. Si l'utilisateur impose un mode, on n'essaie QUE celui-là.
 * Chaque tentative est loguée.
 */
@Singleton
class LinkProviderRegistry @Inject constructor(
    @ApplicationContext private val context: Context,
    private val hotspotEmitter: HotspotEmitterProvider,
    private val directEmitter: WifiDirectEmitterProvider,
    private val lanEmitter: LanEmitterProvider,
    private val hotspotReceiver: HotspotReceiverProvider,
    private val directReceiver: WifiDirectReceiverProvider,
    private val log: ShareLog,
) {
    suspend fun openEmitter(preferred: ShareTransport?): EmitterLink {
        val order: List<EmitterLinkProvider> = when (preferred) {
            ShareTransport.HOTSPOT -> listOf(hotspotEmitter)
            ShareTransport.WIFI_DIRECT -> listOf(directEmitter)
            ShareTransport.LAN -> listOf(lanEmitter)
            null -> {
                // Le hotspot local hérite du canal du Wi-Fi déjà connecté. Sur un canal 5 GHz DFS, certains téléphones ne le
                // voient pas : on commence alors par le Wi-Fi Direct (2,4 GHz imposé), sinon par le hotspot (éprouvé).
                val mhz = HomeWifi.frequencyMhz(context)
                if (HomeWifi.isDfs(mhz)) {
                    log.i("LINK", "Wi-Fi connecté sur $mhz MHz (5 GHz DFS) : le hotspot en hériterait → Wi-Fi Direct (2,4 GHz) essayé en premier")
                    listOf(directEmitter, hotspotEmitter, lanEmitter)
                } else {
                    log.i("LINK", "Wi-Fi connecté sur ${if (mhz > 0) "$mhz MHz" else "aucun canal"} : hotspot local essayé en premier")
                    listOf(hotspotEmitter, directEmitter, lanEmitter)
                }
            }
        }
        var lastError: ShareException? = null
        for (provider in order) {
            log.i("LINK", "essai du lien ${provider.transport.name} (préféré=${preferred?.name ?: "auto"})")
            try {
                return withTimeout(ShareConfig.EMITTER_LINK_TIMEOUT_MS) { provider.open() }
            } catch (e: TimeoutCancellationException) {
                log.w("LINK", "${provider.transport.name}: délai de ${ShareConfig.EMITTER_LINK_TIMEOUT_MS}ms dépassé")
                lastError = ShareException(UiText.res(R.string.share_error_link_timeout, UiText.res(provider.transport.labelRes)), "timeout ${provider.transport.name}")
            } catch (e: ShareException) {
                log.w("LINK", "${provider.transport.name} échoué: ${e.technical}")
                lastError = e
            }
        }
        throw lastError ?: ShareException(UiText.res(R.string.share_error_no_link), "aucun fournisseur")
    }

    suspend fun join(token: ShareToken): ReceiverLink {
        val provider: ReceiverLinkProvider = when (token.transport) {
            ShareTransport.HOTSPOT -> hotspotReceiver
            ShareTransport.WIFI_DIRECT -> directReceiver
            ShareTransport.LAN -> throw ShareException(
                UiText.res(R.string.share_error_same_wifi_required), "mode même Wi-Fi: aucun lien à rejoindre",
            )
        }
        log.i("LINK", "rejoindre via ${provider.transport.name}")
        return provider.join(token)
    }
}