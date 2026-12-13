package com.fostiva.app.ui.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Icône « télécharger depuis Internet » : un NUAGE (= service en ligne, hors de l'app) traversé
 * par une flèche vers le BAS (= récupérer un fichier).
 *
 * Dessinée en vecteur, en TRAIT (comme le reste des icônes Material arrondies de la barre du haut) :
 * elle prend la couleur (tint) de l'Icon qui l'affiche. Volontairement très éloignée de
 * [com.fostiva.app.share.ui.components.ShareTransferIcon] (deux téléphones + flèches
 * d'échange) pour que les deux boutons voisins ne se confondent jamais.
 */
val NotubeDownloadIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "NotubeDownload",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        // Nuage ouvert en bas (la flèche en sort)
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(4f, 14.9f)
            arcTo(7f, 7f, 0f, true, true, 15.71f, 8f)
            horizontalLineTo(17.5f)
            arcTo(4.5f, 4.5f, 0f, false, true, 20f, 16.24f)
        }
        // Flèche vers le bas : tige + pointe
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12f, 12.5f)
            verticalLineTo(20.5f)
            moveTo(8.5f, 17f)
            lineTo(12f, 20.5f)
            lineTo(15.5f, 17f)
        }
    }.build()
}