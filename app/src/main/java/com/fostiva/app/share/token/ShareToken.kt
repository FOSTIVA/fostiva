package com.fostiva.app.share.token

import com.fostiva.app.share.model.ShareTransport

/**
 * Jeton de session transporté par le QR code ET par le tag NFC (même URL dans les deux cas).
 *
 * Il contient tout ce qu'il faut au récepteur pour rejoindre le lien Wi-Fi éphémère de l'émetteur et
 * s'authentifier : identifiant de session, secret de 128 bits (jamais envoyé sur le réseau), type de
 * lien, SSID / mot de passe du Wi-Fi, port TCP et, si connue, l'adresse IP de l'émetteur.
 */
class ShareToken(
    val sessionId: String,
    val secret: ByteArray,
    val transport: ShareTransport,
    val ssid: String,
    val passphrase: String,
    /** 2 = WPA2-PSK, 3 = WPA3-SAE. */
    val security: Int,
    val port: Int,
    val ipHint: String?,
    /** applicationId de l'app émettrice (debug = ….debug) : sert à la page web pour rouvrir la bonne app. */
    val appPackage: String = "",
    /** Adresses IPv4 de l'émetteur sur son Wi-Fi habituel : si le récepteur est sur le même réseau, connexion directe sans hotspot. */
    val lanHosts: List<String> = emptyList(),
    /** SSID du hotspot masqué (le récepteur doit alors le déclarer comme tel). */
    val hiddenSsid: Boolean = false,
) {
    /** Version sans secret, sûre à écrire dans les logs. */
    fun describe(): String =
        "sid=$sessionId transport=${transport.name} ssid=$ssid sec=WPA$security port=$port ip=${ipHint ?: "?"} pkg=${appPackage.ifBlank { "?" }} lan=${lanHosts.ifEmpty { listOf("-") }} hidden=$hiddenSsid"
}