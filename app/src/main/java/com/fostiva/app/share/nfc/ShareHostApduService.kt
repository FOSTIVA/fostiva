package com.fostiva.app.share.nfc

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import com.fostiva.app.share.log.ShareLog
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Service d'émulation de carte (HCE) : se présente comme un tag NDEF contenant le jeton de la session
 * émetteur en cours. Le lecteur (l'autre téléphone) ouvre alors Fostiva, ou le Play Store s'il est absent.
 *
 * Logs : création / destruction du service (Android le lie quand un lecteur sélectionne notre AID) et chacune des
 * 20 premières commandes reçues par activation. S'il n'y en a AUCUNE malgré un contact, c'est que le contrôleur NFC
 * n'a jamais routé le lecteur vers Fostiva (conflit d'AID, mode lecteur actif, routage vers l'eSE…).
 */
@AndroidEntryPoint
class ShareHostApduService : HostApduService() {

    @Inject lateinit var log: ShareLog

    private var commandCount = 0

    private val emulator by lazy {
        Type4TagEmulator(ndefMessage = { NfcTokenHolder.ndefBytes(packageName) }, trace = { log.i("NFC", it) })
    }

    override fun onCreate() {
        super.onCreate()
        log.i("NFC", "service d'émulation créé par Android (un lecteur a sélectionné notre AID) · jeton disponible=${NfcTokenHolder.url != null}")
    }

    override fun processCommandApdu(commandApdu: ByteArray, extras: Bundle?): ByteArray {
        val response = emulator.process(commandApdu)
        if (commandCount < 20) {
            commandCount++
            log.i("NFC", "commande #$commandCount ← ${hex(commandApdu, 24)} → réponse ${response.size} octet(s), SW=${hex(response.takeLast(2).toByteArray(), 2)}")
        }
        return response
    }

    override fun onDeactivated(reason: Int) {
        val why = if (reason == DEACTIVATION_LINK_LOSS) "lien perdu (téléphones éloignés)" else "autre application sélectionnée"
        log.i("NFC", "désactivé: $why (${commandCount} commande(s) reçue(s))")
        commandCount = 0
        emulator.reset()
    }

    override fun onDestroy() {
        log.i("NFC", "service d'émulation détruit")
        super.onDestroy()
    }

    private fun hex(bytes: ByteArray, max: Int): String =
        bytes.take(max).joinToString("") { "%02X".format(it) } + if (bytes.size > max) "…(+${bytes.size - max})" else ""
}