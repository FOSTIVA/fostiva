package com.fostiva.app.share.model

import com.fostiva.app.R
import com.fostiva.app.i18n.UiText

/** Bilan final d'une session (affiché et loggé). */
data class ShareSummary(
    val sent: Int,
    val skipped: Int,
    val failed: Int,
    val bytes: Long,
    val durationMs: Long,
    val featuresImported: Int = 0,
    val djImported: Int = 0,
    /** Nom final de la playlist recréée chez le récepteur quand une playlist entière a été partagée. */
    val playlist: String? = null,
) {
    /** Bilan affiché (UiText : traduit à l'écran). */
    fun toText(role: ShareRole): UiText {
        val verb = UiText.res(if (role == ShareRole.EMITTER) R.string.share_summary_verb_sent else R.string.share_summary_verb_received)
        val mb = "%.1f".format(bytes / 1_048_576.0)
        val sec = (durationMs / 1000).coerceAtLeast(1)
        val parts = mutableListOf<UiText>(UiText.res(R.string.share_summary_main, sent, verb, mb, sec))
        if (skipped > 0) parts += UiText.res(R.string.share_summary_skipped, skipped)
        if (failed > 0) parts += UiText.res(R.string.share_summary_failed, failed)
        if (role == ShareRole.RECEIVER && featuresImported > 0) parts += UiText.res(R.string.share_summary_features, featuresImported)
        if (role == ShareRole.RECEIVER && playlist != null) parts += UiText.res(R.string.share_summary_playlist, playlist)
        return UiText.Joined(parts, " · ")
    }
}