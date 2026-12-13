package com.fostiva.app.share.transfer

import com.fostiva.app.share.log.ShareLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.Socket

/**
 * Surveille un transfert : si plus aucune donnée ne circule pendant [stallMs] (Wi-Fi coupé, téléphone éteint ou éloigné),
 * ferme le socket, ce qui fait échouer la lecture / l'écriture bloquée et affiche « connexion interrompue » au lieu de
 * rester figé (constaté en test : émetteur bloqué 68 s). Le Job renvoyé DOIT être annulé à la fin du transfert.
 */
fun CoroutineScope.stallWatchdog(ticker: ProgressTicker, socket: Socket, stallMs: Long, log: ShareLog, who: String): Job = launch {
    while (isActive) {
        delay(2_000)
        val idle = ticker.idleMs()
        if (idle > stallMs) {
            log.w("WATCHDOG", "[$who] aucune donnée depuis ${idle}ms (limite ${stallMs}ms) : l'autre téléphone ne répond plus → fermeture de la connexion")
            runCatching { socket.close() }
            break
        }
    }
}