package com.fostiva.app.data.model

/**
 * Fostiva — Modèle domaine : Résultat de scan de bibliothèque
 *
 * Sealed class émise par [LibraryScanner] au fil du scan.
 * Collectée par [LibraryViewModel] pour mettre à jour la progression
 * et afficher les statistiques finales.
 */
sealed class ScanResult {

    /** Le scan vient de démarrer. */
    data object Started : ScanResult()

    /**
     * Progression intermédiaire.
     * @param scanned   Nombre de fichiers analysés jusqu'ici.
     * @param total     Nombre total de fichiers détectés par MediaStore.
     */
    data class Progress(
        val scanned: Int,
        val total: Int,
    ) : ScanResult() {
        /** Progression [0f, 1f]. */
        val fraction: Float get() = if (total > 0) scanned.toFloat() / total else 0f
    }

    /**
     * Scan terminé avec succès.
     * @param newSongs      Pistes ajoutées (inexistantes en DB).
     * @param updatedSongs  Pistes mises à jour (métadonnées changées).
     * @param missingSongs  Pistes marquées manquantes (fichier supprimé).
     * @param totalSongs    Total de pistes dans la bibliothèque après scan.
     */
    data class Completed(
        val newSongs: Int,
        val updatedSongs: Int,
        val missingSongs: Int,
        val totalSongs: Int,
        val durationMs: Long,
    ) : ScanResult()

    /**
     * Scan échoué (permission refusée, erreur I/O, etc.).
     * @param reason    Description de l'erreur pour le log.
     */
    data class Failed(val reason: String) : ScanResult()
}
