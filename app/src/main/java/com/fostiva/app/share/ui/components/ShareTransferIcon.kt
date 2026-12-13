package com.fostiva.app.share.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Icône « transfert entre deux téléphones » : DEUX TÉLÉPHONES (contours arrondis) face à face,
 * reliés par deux flèches d'échange (→ en haut, ← en bas).
 *
 * REDESSINÉE (voir discussion — bouton Notube voisin dans la barre du haut de l'écran Lecture) :
 * l'ancienne version (deux flèches haut/bas avec barres) ressemblait trop à une icône de
 * téléchargement/import, à côté du nouveau bouton « télécharger des chansons ». Ici on lit
 * immédiatement « d'un téléphone à l'autre ». Dessinée en TRAIT : elle prend la couleur (tint) de
 * l'Icon qui l'affiche, comme n'importe quelle icône Material. Le nom [ShareTransferIcon] est
 * conservé : elle sert aussi dans le menu ⋮ d'un titre et dans le hub de partage.
 */
val ShareTransferIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "ShareTransfer",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        // Téléphone de gauche
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) { roundedRect(left = 2.25f, top = 4.5f, right = 7.75f, bottom = 19.5f, radius = 1.6f) }

        // Téléphone de droite
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) { roundedRect(left = 16.25f, top = 4.5f, right = 21.75f, bottom = 19.5f, radius = 1.6f) }

        // Flèche du haut → (gauche vers droite)
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(9.4f, 9.5f); lineTo(14.6f, 9.5f)
            moveTo(12.8f, 7.7f); lineTo(14.6f, 9.5f); lineTo(12.8f, 11.3f)
        }

        // Flèche du bas ← (droite vers gauche)
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(14.6f, 14.5f); lineTo(9.4f, 14.5f)
            moveTo(11.2f, 12.7f); lineTo(9.4f, 14.5f); lineTo(11.2f, 16.3f)
        }
    }.build()
}

/** Rectangle à coins arrondis (contour fermé) — les quatre coins sont des quarts de cercle de rayon [radius]. */
private fun PathBuilder.roundedRect(left: Float, top: Float, right: Float, bottom: Float, radius: Float) {
    moveTo(left + radius, top)
    lineTo(right - radius, top)
    arcTo(radius, radius, 0f, false, true, right, top + radius)
    lineTo(right, bottom - radius)
    arcTo(radius, radius, 0f, false, true, right - radius, bottom)
    lineTo(left + radius, bottom)
    arcTo(radius, radius, 0f, false, true, left, bottom - radius)
    lineTo(left, top + radius)
    arcTo(radius, radius, 0f, false, true, left + radius, top)
    close()
}