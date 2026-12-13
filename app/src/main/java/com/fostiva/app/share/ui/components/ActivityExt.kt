package com.fostiva.app.share.ui.components

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity

/** Retrouve l'activité sous-jacente d'un Context Compose (qui peut être enveloppé). */
fun Context.findComponentActivity(): ComponentActivity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is ComponentActivity) return current
        current = current.baseContext
    }
    return null
}