package com.fostiva.app.share.transfer

/** Débit moyen lissé sur des fenêtres d'environ une seconde (octets/s). */
class ThroughputMeter {
    private var windowStart = System.currentTimeMillis()
    private var windowBytes = 0L
    var bytesPerSecond: Long = 0L
        private set

    fun add(bytes: Long): Long {
        windowBytes += bytes
        val now = System.currentTimeMillis()
        val elapsed = now - windowStart
        if (elapsed >= 1000) {
            bytesPerSecond = windowBytes * 1000 / elapsed
            windowStart = now
            windowBytes = 0
        }
        return bytesPerSecond
    }
}