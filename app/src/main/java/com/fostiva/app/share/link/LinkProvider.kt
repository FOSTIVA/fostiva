package com.fostiva.app.share.link

import android.net.Network
import com.fostiva.app.share.model.ShareTransport
import com.fostiva.app.share.token.ShareToken
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/** Lien Wi-Fi ouvert côté émetteur : identifiants à mettre dans le jeton + fermeture propre. */
class EmitterLink(
    val transport: ShareTransport,
    val ssid: String,
    val passphrase: String,
    val security: Int,
    val ipHint: String?,
    val hidden: Boolean = false,
    private val onClose: () -> Unit,
) {
    private val closed = AtomicBoolean(false)
    fun close() { if (closed.compareAndSet(false, true)) runCatching { onClose() } }
}

/** Fournisseur de lien côté émetteur (hotspot local ou Wi-Fi Direct). */
interface EmitterLinkProvider {
    val transport: ShareTransport
    suspend fun open(): EmitterLink
}

/**
 * Lien rejoint côté récepteur. [hostCandidates] est une fonction : on la ré-évalue à chaque tentative de
 * connexion car les propriétés réseau (passerelle) peuvent arriver après la connexion Wi-Fi.
 */
class ReceiverLink(
    private val network: Network?,
    val hostCandidates: () -> List<String>,
    private val onClose: () -> Unit,
    /** Repli : lie tout le processus au réseau (ce que faisait JamSync) quand lier un socket échoue en EPERM. */
    private val bindProcess: (() -> Unit)? = null,
) {
    private val closed = AtomicBoolean(false)
    /** Socket lié au réseau éphémère quand il est connu (sinon socket par défaut). Peut lever une IOException juste après la jonction : l'appelant réessaie. */
    fun newSocket(forceProcessBinding: Boolean = false): Socket {
        if (forceProcessBinding && bindProcess != null) {
            bindProcess.invoke()
            return Socket()
        }
        return network?.socketFactory?.createSocket() ?: Socket()
    }
    fun close() { if (closed.compareAndSet(false, true)) runCatching { onClose() } }
}

/** Fournisseur de lien côté récepteur. */
interface ReceiverLinkProvider {
    val transport: ShareTransport
    suspend fun join(token: ShareToken): ReceiverLink
}