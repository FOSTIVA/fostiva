package com.fostiva.app.share.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.fostiva.app.share.nfc.NfcPreferredService

/**
 * Active le mode émetteur NFC tant que l'écran d'attente est affiché, et le RÉAPPLIQUE à chaque retour au premier plan :
 * Android annule la priorité du service dès que l'activité passe en pause (boîte de dialogue, notification, verrouillage),
 * et ne la rétablit pas tout seul — la lecture échouait alors sans aucune trace.
 */
@Composable
fun NfcEmitterEffect(activity: ComponentActivity?, log: (String) -> Unit) {
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) activity?.let { NfcPreferredService.enableEmitterMode(it, log) }
        }
        activity?.lifecycle?.addObserver(observer)
        if (activity != null && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            NfcPreferredService.enableEmitterMode(activity, log)
        }
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
            activity?.let { NfcPreferredService.disableEmitterMode(it, log) }
        }
    }
}