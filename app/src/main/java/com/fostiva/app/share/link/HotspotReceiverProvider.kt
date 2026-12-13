package com.fostiva.app.share.link

import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareTransport
import com.fostiva.app.share.token.ShareToken
import javax.inject.Inject
import javax.inject.Singleton

/** Récepteur « hotspot local » : rejoint le Wi-Fi de l'émetteur via WifiNetworkSpecifier. */
@Singleton
class HotspotReceiverProvider @Inject constructor(
    private val joiner: NetworkSpecifierJoiner,
    private val log: ShareLog,
) : ReceiverLinkProvider {

    override val transport = ShareTransport.HOTSPOT

    override suspend fun join(token: ShareToken): ReceiverLink {
        log.i("LINK", "[HOTSPOT] rejoindre ${token.ssid}")
        return joiner.join(
            ssid = token.ssid, passphrase = token.passphrase, security = token.security,
            timeoutMs = com.fostiva.app.share.ShareConfig.RECEIVER_JOIN_TIMEOUT_MS,
            hint = token.ipHint, label = "HOTSPOT", hidden = token.hiddenSsid,
        )
    }
}