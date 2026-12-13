package com.fostiva.app.share.transfer

/**
 * Publie la progression en octets au plus toutes les 200 ms (évite d'inonder l'UI et la notification) et
 * écrit une ligne de log [PROGRESS] toutes les 5 s via [trace] (suivi des transferts longs / des ralentissements).
 */
class ProgressTicker(private val sink: ShareStateSink, private val trace: (String) -> Unit = {}) {
    private val meter = ThroughputMeter()
    private var lastPublish = 0L
    private var lastTrace = System.currentTimeMillis()
    var bytesDone: Long = 0L
        private set

    @Volatile private var lastActivity = System.currentTimeMillis()

    /** Millisecondes écoulées depuis la dernière donnée échangée (lu par le garde-fou de blocage). */
    fun idleMs(): Long = System.currentTimeMillis() - lastActivity

    fun advance(bytes: Long) {
        lastActivity = System.currentTimeMillis()
        bytesDone += bytes
        val speed = meter.add(bytes)
        val now = System.currentTimeMillis()
        if (now - lastPublish >= 200) {
            lastPublish = now
            sink.update { it.copy(bytesDone = bytesDone, speedBytesPerSec = speed) }
        }
        if (now - lastTrace >= 5_000) {
            lastTrace = now
            trace("${bytesDone / 1024} Ko cumulés, débit ${speed / 1024} Ko/s")
        }
    }

    fun flush() {
        sink.update { it.copy(bytesDone = bytesDone, speedBytesPerSec = meter.bytesPerSecond) }
    }
}