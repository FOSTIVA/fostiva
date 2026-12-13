package com.fostiva.app.share.link

import android.content.Context
import android.net.wifi.WifiManager

/**
 * Fréquence du Wi-Fi auquel CE téléphone est connecté (en MHz, -1 si aucun). Un hotspot local hérite du canal du Wi-Fi
 * déjà connecté : sur un canal 5 GHz « DFS » (5250–5730 MHz), certains téléphones (ex. Samsung A12) ne voient pas du tout
 * le hotspot — constaté dans les logs (hotspot du Redmi sur 5620 MHz invisible, mais visible sur 2462 MHz sans Wi-Fi).
 */
object HomeWifi {

    @Suppress("DEPRECATION")
    fun frequencyMhz(context: Context): Int {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return -1
        return runCatching { wifi.connectionInfo?.frequency ?: -1 }.getOrDefault(-1)
    }

    fun is5Ghz(mhz: Int): Boolean = mhz >= 4900

    fun isDfs(mhz: Int): Boolean = mhz in 5250..5730
}