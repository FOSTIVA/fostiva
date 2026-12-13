package com.fostiva.app.ui.audio

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Fostiva — Icône du bouton « Trier » (page Audio et écran d'une playlist).
 *
 * NOUVEAU FICHIER (voir discussion — symbole du bouton de tri) : trois traits aux bouts arrondis dont la
 * longueur diminue de haut en bas, TOUS centrés sur l'axe vertical médian — ils dessinent un cône inversé
 * (au lieu des traits alignés à gauche de l'icône Material « Sort »).
 * Largeurs (grille 24×24, bouts arrondis compris) : 18 → 12 → 6.
 * La couleur est celle du `tint` de l'[androidx.compose.material3.Icon] (le noir ci-dessous n'est qu'un gabarit).
 */
val FostivaSortIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "FostivaSort",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
        ) {
            moveTo(4f, 6f);   lineTo(20f, 6f)    // large  : x 3 → 21
            moveTo(7f, 12f);  lineTo(17f, 12f)   // moyen  : x 6 → 18
            moveTo(10f, 18f); lineTo(14f, 18f)   // petit  : x 9 → 15
        }
    }.build()
}