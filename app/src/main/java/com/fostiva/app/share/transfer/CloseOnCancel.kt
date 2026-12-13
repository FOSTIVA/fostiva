package com.fostiva.app.share.transfer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import java.io.Closeable

/**
 * Les lectures de socket sont bloquantes et NON interruptibles : pour qu'une annulation (bouton Annuler,
 * fin de session) soit immédiate, on ferme les sockets dès que le scope est annulé, ce qui fait échouer
 * la lecture bloquée. Le Job renvoyé DOIT être annulé à la fin normale de la session.
 */
fun CoroutineScope.closeOnCancel(vararg closeables: Closeable): Job = launch {
    try {
        awaitCancellation()
    } finally {
        closeables.forEach { runCatching { it.close() } }
    }
}