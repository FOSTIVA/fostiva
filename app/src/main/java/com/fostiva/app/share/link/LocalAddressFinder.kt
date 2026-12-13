package com.fostiva.app.share.link

import kotlinx.coroutines.delay
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Trouve l'adresse IPv4 de l'émetteur sur le lien qu'il vient de créer : on photographie les adresses
 * avant, puis on cherche celle qui est apparue (robuste, quel que soit le nom d'interface du constructeur).
 */
object LocalAddressFinder {

    fun snapshot(): Set<String> = current().map { "${it.first}/${it.second}" }.toSet()

    suspend fun awaitNewAddress(before: Set<String>, timeoutMs: Long): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            current().firstOrNull { "${it.first}/${it.second}" !in before }?.let { return it.second }
            delay(250)
        }
        return null
    }

    /** Adresses IPv4 privées actuelles (hors loopback) : typiquement celle du Wi-Fi de la maison. */
    fun siteLocalAddresses(): List<String> = current().map { it.second }

    /** Vrai si les deux adresses IPv4 partagent les 3 premiers octets (même réseau /24). */
    fun sameSubnet24(a: String, b: String): Boolean {
        val x = a.split('.')
        val y = b.split('.')
        return x.size == 4 && y.size == 4 && x[0] == y[0] && x[1] == y[1] && x[2] == y[2]
    }

    /** Liste « interface, adresse » des IPv4 privées des interfaces actives (hors loopback). */
    fun describeAll(): String = current().joinToString { "${it.first}=${it.second}" }.ifEmpty { "aucune" }

    private fun current(): List<Pair<String, String>> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { ni ->
            ni.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
                .map { ni.name to it.hostAddress.orEmpty() }
        }
    }.getOrDefault(emptyList())
}