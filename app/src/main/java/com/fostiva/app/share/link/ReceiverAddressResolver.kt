package com.fostiva.app.share.link

import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import java.net.Inet4Address

/** Adresses candidates de l'émetteur vues du récepteur : indice du jeton, passerelle, serveur DHCP, « .1 » du sous-réseau. */
object ReceiverAddressResolver {

    fun candidates(cm: ConnectivityManager?, network: Network?, hint: String?, extra: List<String> = emptyList()): List<String> {
        val out = LinkedHashSet<String>()
        hint?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        val props = network?.let { cm?.getLinkProperties(it) }
        props?.routes?.forEach { route ->
            val gateway = route.gateway
            if (route.isDefaultRoute && gateway is Inet4Address) gateway.hostAddress?.let { out.add(it) }
        }
        if (Build.VERSION.SDK_INT >= 30) props?.dhcpServerAddress?.hostAddress?.let { out.add(it) }
        props?.linkAddresses?.forEach { link ->
            val address = link.address
            if (address is Inet4Address) {
                val b = address.address
                out.add("${b[0].toInt() and 255}.${b[1].toInt() and 255}.${b[2].toInt() and 255}.1")
            }
        }
        out.addAll(extra)
        return out.toList()
    }
}