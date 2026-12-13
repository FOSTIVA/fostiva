package com.fostiva.app.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.fostiva.app.ui.audio.LocalUiLog

/**
 * Fostiva — Feuille du bas STANDARD de l'application (File de lecture, Historique, Sorties réseau,
 * menus ⋮, sélecteur de playlist, éditeur de groupe…).
 *
 * ════════════════════════════════════════════════════════════════════
 * POURQUOI CE COMPOSANT
 * ════════════════════════════════════════════════════════════════════
 * Une feuille `ModalBottomSheet` seule peut monter presque jusqu'en haut de l'écran : l'utilisateur
 * perd alors le fil de l'endroit où il se trouve dans l'application. Toutes les feuilles passent
 * donc par ici : leur contenu est PLAFONNÉ à [SHEET_MAX_HEIGHT_FRACTION] de la hauteur de l'écran
 * (entre 2/3 et 3/4) ; au-delà, c'est le contenu (liste) qui défile, la feuille ne grandit plus.
 * On voit ainsi toujours un bandeau de l'écran précédent au-dessus de la feuille.
 *
 * Le geste « glisser vers le bas pour fermer » vient de [ModalBottomSheet] (inchangé) : il fonctionne
 * aussi quand une liste est affichée dans la feuille (le défilement de la liste cède la main à la
 * feuille une fois en haut).
 *
 * ════════════════════════════════════════════════════════════════════
 * CONTRAT POUR LE CONTENU
 * ════════════════════════════════════════════════════════════════════
 * [content] reçoit une hauteur MAXIMALE finie (mais pas de hauteur minimale) :
 *  - une liste (LazyColumn) doit être placée avec `Modifier.weight(1f, fill = false)` si des éléments
 *    fixes (boutons, pied de page) doivent rester visibles sous elle ;
 *  - un contenu non scrollable plus haut que le plafond doit être enveloppé dans un
 *    `verticalScroll` (voir ContextMenuSheet).
 *
 * @param name nom du panneau, pour le fichier de logs commun (catégorie UI, tag « Panneau »)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FostivaBottomSheet(
    name: String,
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val log = LocalUiLog.current
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val maxContentHeight = (screenHeightDp * SHEET_MAX_HEIGHT_FRACTION).dp

    LaunchedEffect(Unit) {
        log(
            "Panneau",
            "« $name » ouvert — hauteur max du contenu ${maxContentHeight.value.toInt()} dp " +
                    "(${(SHEET_MAX_HEIGHT_FRACTION * 100).toInt()} % de $screenHeightDp dp), au-delà la liste défile",
        )
    }

    ModalBottomSheet(
        onDismissRequest = {
            log("Panneau", "« $name » fermé par geste (glissé vers le bas) ou toucher hors du panneau")
            onDismissRequest()
        },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = modifier,
    ) {
        Column(modifier = Modifier.heightIn(max = maxContentHeight), content = content)
    }
}

/** Part de la hauteur d'écran occupée au maximum par le contenu d'une feuille (entre 2/3 et 3/4). */
const val SHEET_MAX_HEIGHT_FRACTION = 0.70f