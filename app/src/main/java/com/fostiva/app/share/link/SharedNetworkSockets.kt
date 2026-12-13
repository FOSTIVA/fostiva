package com.fostiva.app.share.link

import android.content.Context
import android.net.ConnectivityManager
import com.fostiva.app.share.log.ShareLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.Inet4Address
import java.net.Socket
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Crée un socket LIÉ au réseau (Wi-Fi) qui contient l'adresse visée. Indispensable quand le Wi-Fi n'a pas
 * Internet : Android garde alors les données mobiles comme réseau par défaut et un socket « normal » vers
 * 10.x.x.x partirait par la 4G/5G (JamSync contournait cela avec bindProcessToNetwork).
 */
@Singleton
class SharedNetworkSockets @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: ShareLog,
) {
    @Suppress("DEPRECATION")
    fun socketFor(host: String): Socket {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = runCatching {
            cm.allNetworks.firstOrNull { n ->
                cm.getLinkProperties(n)?.linkAddresses?.any { link ->
                    val address = link.address
                    address is Inet4Address && LocalAddressFinder.sameSubnet24(address.hostAddress.orEmpty(), host)
                } == true
            }
        }.getOrNull()
        if (network != null) log.i("NET", "socket lié au réseau $network pour $host")
        return network?.socketFactory?.createSocket() ?: Socket()
    }
}