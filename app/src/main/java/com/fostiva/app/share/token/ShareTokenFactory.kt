package com.fostiva.app.share.token

import java.security.SecureRandom

/** Génère les valeurs aléatoires d'une session (identifiant, secret, mot de passe Wi-Fi, nom de groupe). */
object ShareTokenFactory {

    private val random = SecureRandom()

    // Sans caractères ambigus (0/O, 1/l/I) : le mot de passe est lu par la machine, mais reste lisible dans les logs.
    private const val ALPHABET = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    fun newSessionId(): String = bytes(4).joinToString("") { "%02x".format(it) }

    fun newSecret(): ByteArray = bytes(16)

    fun newNonce(): ByteArray = bytes(16)

    fun newPassphrase(length: Int = 12): String = randomString(length)

    /** Nom de groupe Wi-Fi Direct : doit commencer par « DIRECT-xy » (x et y alphanumériques). */
    fun newGroupName(): String = "DIRECT-FU-" + randomString(5)

    private fun bytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    private fun randomString(length: Int): String =
        buildString { repeat(length) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }
}