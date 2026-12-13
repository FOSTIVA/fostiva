package com.fostiva.app.share.link

import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.model.ShareTransport
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Mode « même Wi-Fi » : aucun lien à créer. Sert quand les deux téléphones sont déjà sur le même réseau
 * (box, ou point d'accès / partage de connexion activé à la main sur l'un des deux) ou quand ni le hotspot
 * local ni le Wi-Fi Direct ne marchent sur ce modèle. Le récepteur se connecte à l'adresse de l'émetteur.
 */
@Singleton
class LanEmitterProvider @Inject constructor(private val log: ShareLog) : EmitterLinkProvider {

    override val transport = ShareTransport.LAN

    override suspend fun open(): EmitterLink {
        val addresses = LocalAddressFinder.siteLocalAddresses()
        if (addresses.isEmpty()) throw ShareException(
            UiText.res(R.string.share_error_no_wifi),
            "mode même Wi-Fi: aucune adresse privée disponible",
        )
        log.i("LINK", "[LAN] mode « même Wi-Fi » (aucun hotspot créé), adresses utilisables: $addresses")
        return EmitterLink(transport, "", "", 2, addresses.first()) { log.i("LINK", "[LAN] fin") }
    }
}