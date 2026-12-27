package org.katakomba.android.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.katakomba.android.R

/** Un réglage expliqué ; `choix` : ses valeurs, avec ce que fait chacune. */
private class Explication(
    @DrawableRes val icone: Int, val couleur: Color, @StringRes val titre: Int, val textes: List<Int>,
    val choix: List<Pair<Int, Int>> = emptyList(),
)

/** Dans l'ordre des réglages, avec leurs icônes. */
private val EXPLICATIONS = listOf(
    Explication(R.drawable.s_shield, Orange, R.string.r_blocage, listOf(R.string.a_blocage, R.string.a_blocage_prix)),
    Explication(R.drawable.s_bolt, Orange, R.string.r_demarrage, listOf(R.string.a_demarrage)),
    Explication(R.drawable.s_notifications_active, Cyan, R.string.r_prevenir, listOf(R.string.a_prevenir)),
    Explication(R.drawable.s_swap_horiz, Vert, R.string.r_bascule, listOf(R.string.a_bascule, R.string.a_bascule_limite)),
    Explication(R.drawable.s_home, Orange, R.string.r_local, listOf(R.string.a_local)),
    Explication(
        R.drawable.s_speed, Cyan, R.string.r_vitesse, listOf(R.string.a_vitesse),
        listOf(R.string.r_vitesse_libre to R.string.a_vitesse_libre, R.string.ms_600 to R.string.a_vitesse_600),
    ),
    Explication(
        R.drawable.s_battery_saver, Vert, R.string.r_energie, listOf(R.string.a_energie),
        listOf(
            R.string.r_eco to R.string.a_eco, R.string.r_equilibre to R.string.a_equilibre,
            R.string.r_anonymat to R.string.a_anonymat,
        ),
    ),
    Explication(
        R.drawable.s_block, Rouge, R.string.r_pays, listOf(R.string.a_pays),
        listOf(R.string.quatorze to R.string.a_quatorze),
    ),
    Explication(R.drawable.s_article, Violet, R.string.journal, listOf(R.string.a_journal)),
    Explication(R.drawable.s_restart_alt, Orange, R.string.r_oublier, listOf(R.string.a_oublier)),
)

/** Tous les réglages expliqués au même endroit : l'écran des réglages, lui,
 *  reste court. */
@Composable
fun Aide(fermer: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = fermer)
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Entete(R.string.aide, fermer) {}
        LazyColumn(
            contentPadding = PaddingValues(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(EXPLICATIONS) { e ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Carte).padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Pastille(e.icone, e.couleur)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(e.titre), Modifier.semantics { heading() }, color = Clair, fontSize = 16.sp)
                        for (t in e.textes) Paragraphe(AnnotatedString(stringResource(t)))
                        for ((nom, effet) in e.choix) {
                            val n = stringResource(nom)
                            val gras = SpanStyle(color = Clair, fontWeight = FontWeight.Medium)
                            Paragraphe(AnnotatedString(
                                stringResource(R.string.aide_option, n, stringResource(effet)),
                                listOf(AnnotatedString.Range(gras, 0, n.length)),
                            ))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Paragraphe(texte: AnnotatedString) = Text(texte, color = Discret, fontSize = 14.sp, lineHeight = 20.sp)
