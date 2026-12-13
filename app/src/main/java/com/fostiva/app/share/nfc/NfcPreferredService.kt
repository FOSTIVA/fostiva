package com.fostiva.app.share.nfc

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import android.nfc.cardemulation.CardEmulation
import android.os.Build

/** État du NFC sur ce téléphone. */
enum class NfcStatus { NO_HARDWARE, NO_HCE, DISABLED, READY }

/**
 * Mode « émetteur NFC » de l'écran de partage. Deux réglages d'Android, appliqués à CHAQUE retour au premier plan
 * (Android les annule dès que l'activité passe en pause : notification, boîte de dialogue système…) :
 *  1. Service d'émulation PRIORITAIRE (setPreferredService) : l'emporte sur toute autre appli qui déclarerait le même AID.
 *  2. Android 15+ : on COUPE la recherche de tags (setDiscoveryTechnology, lecture désactivée / écoute conservée). Sinon les
 *     deux téléphones « cherchent » en même temps : le nôtre vibre en croyant avoir trouvé un tag (et l'iPhone ouvre Wallet).
 * Chaque appel est loggué avec son résultat réel, y compris les exceptions (avant : avalées en silence).
 */
object NfcPreferredService {

    private val AIDS = listOf("D2760000850101", "D2760000850100")

    fun status(context: Context): NfcStatus {
        val adapter = NfcAdapter.getDefaultAdapter(context) ?: return NfcStatus.NO_HARDWARE
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)) return NfcStatus.NO_HCE
        return if (adapter.isEnabled) NfcStatus.READY else NfcStatus.DISABLED
    }

    /** À appeler quand [activity] est au premier plan (RESUMED) : Android refuse sinon. */
    fun enableEmitterMode(activity: Activity, log: (String) -> Unit) {
        val adapter = NfcAdapter.getDefaultAdapter(activity)
        if (adapter == null) { log("mode émetteur: pas d'adaptateur NFC"); return }
        val component = ComponentName(activity, ShareHostApduService::class.java)

        val preferred = runCatching { CardEmulation.getInstance(adapter).setPreferredService(activity, component) }
        log(
            "setPreferredService(${component.shortClassName}) → " +
                    (preferred.getOrNull()?.toString() ?: "ERREUR ${preferred.exceptionOrNull()?.javaClass?.simpleName}: ${preferred.exceptionOrNull()?.message}"),
        )

        runCatching {
            val emulation = CardEmulation.getInstance(adapter)
            AIDS.forEach { aid -> log("AID $aid : notre service est le service par défaut = ${emulation.isDefaultServiceForAid(component, aid)}") }
            log("AID enregistrés par notre service (catégorie other) = ${emulation.getAidsForService(component, CardEmulation.CATEGORY_OTHER)}")
        }.onFailure { log("diagnostic CardEmulation impossible: ${it.javaClass.simpleName}: ${it.message}") }

        // isSecureNfcEnabled n'existe qu'à partir d'Android 10 (API 29) ; le partage est de toute façon réservé à Android 10+.
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { log("NFC sécurisé (Secure NFC) activé = ${adapter.isSecureNfcEnabled}") }
        }

        if (Build.VERSION.SDK_INT >= 35) {
            val discovery = runCatching { adapter.setDiscoveryTechnology(activity, NfcAdapter.FLAG_READER_DISABLE, NfcAdapter.FLAG_LISTEN_KEEP) }
            log(
                "setDiscoveryTechnology(recherche de tags désactivée, écoute conservée) → " +
                        (if (discovery.isSuccess) "OK" else "ERREUR ${discovery.exceptionOrNull()?.javaClass?.simpleName}: ${discovery.exceptionOrNull()?.message}"),
            )
            runCatching { log("mode observation (Observe Mode): supporté=${adapter.isObserveModeSupported} activé=${adapter.isObserveModeEnabled}") }
        } else {
            log("Android ${Build.VERSION.SDK_INT} < 15 : impossible de couper la recherche de tags (le téléphone peut vibrer en croyant lire l'autre)")
        }
    }

    fun disableEmitterMode(activity: Activity, log: (String) -> Unit) {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return
        runCatching { CardEmulation.getInstance(adapter).unsetPreferredService(activity) }
            .onFailure { log("unsetPreferredService: ${it.javaClass.simpleName}: ${it.message}") }
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching { adapter.resetDiscoveryTechnology(activity) }
                .onFailure { log("resetDiscoveryTechnology: ${it.javaClass.simpleName}: ${it.message}") }
        }
        log("mode émetteur NFC désactivé (priorité du service et recherche de tags rétablies)")
    }
}