package org.katakomba.android.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.katakomba.android.Noms
import org.katakomba.android.R
import org.katakomba.android.Serveur

val Fond = Color(0xFF0B0912)
val Carte = Color(0xFF181428)
val Relief = Color(0xFF262040)
val Clair = Color(0xFFECE9F5)
val Discret = Color(0xFFA49DBB)
val Violet = Color(0xFF9B6BFF)
val Cyan = Color(0xFF45E6FF)
val Vert = Color(0xFF4ADE95)
val Orange = Color(0xFFFFB454)
val Rouge = Color(0xFFFF6B7D)

/** Toujours sombre : l'identité de Katakomba. */
@Composable
fun Theme(contenu: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Violet, onPrimary = Fond, secondary = Cyan, onSecondary = Fond,
        background = Fond, onBackground = Clair, surface = Fond, onSurface = Clair,
        surfaceVariant = Carte, onSurfaceVariant = Discret, error = Rouge,
        surfaceContainer = Carte, surfaceContainerLow = Carte, surfaceContainerHigh = Carte,
        secondaryContainer = Relief, onSecondaryContainer = Clair, outline = Relief,
    ),
    content = contenu,
)

@Composable
fun Icone(@DrawableRes id: Int, couleur: Color = Clair, taille: Dp = 24.dp, texte: String? = null) =
    Icon(painterResource(id), texte, Modifier.size(taille), tint = couleur)

/** Icône dans une pastille de couleur. */
@Composable
fun Pastille(@DrawableRes id: Int, couleur: Color, taille: Dp = 44.dp) = Box(
    Modifier.size(taille).clip(RoundedCornerShape(taille / 3)).background(couleur.copy(alpha = .16f)),
    contentAlignment = Alignment.Center,
) { Icone(id, couleur, taille * .55f) }

@Composable
fun Bloc(modifier: Modifier = Modifier, contenu: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Carte), content = contenu,
)

/** Une ligne de réglage : pastille, titre court, et ce qui va à droite. */
@Composable
fun Ligne(
    @DrawableRes icone: Int, couleur: Color, titre: String, modifier: Modifier = Modifier,
    note: String? = null, droite: @Composable () -> Unit = {},
) = Row(
    modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(14.dp),
) {
    Pastille(icone, couleur)
    Column(Modifier.weight(1f)) {
        Text(titre, color = Clair, fontSize = 16.sp)
        if (note != null) Text(note, color = Discret, fontSize = 13.sp, lineHeight = 17.sp)
    }
    droite()
}

@Composable
fun Interrupteur(
    @DrawableRes icone: Int, couleur: Color, titre: String, actif: Boolean,
    note: String? = null, changer: (Boolean) -> Unit,
) = Ligne(
    icone, if (actif) couleur else Discret, titre,
    Modifier.toggleable(actif, role = Role.Switch, onValueChange = changer), note,
) {
    Switch(
        actif, null,
        colors = SwitchDefaults.colors(
            checkedTrackColor = Violet, checkedThumbColor = Fond,
            uncheckedTrackColor = Relief, uncheckedThumbColor = Discret, uncheckedBorderColor = Relief,
        ),
    )
}

/** Choix exclusif, par images : `dessin` reçoit la couleur à employer. */
@Composable
fun <T> Choix(
    valeurs: List<T>, choisie: T, choisir: (T) -> Unit, libelle: @Composable (T) -> String,
    dessin: @Composable (T, Color) -> Unit,
) = Row(
    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    for (v in valeurs) {
        val oui = v == choisie
        val couleur = if (oui) Fond else Discret
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                .background(if (oui) Violet else Relief)
                .selectable(oui, role = Role.RadioButton) { choisir(v) }
                .padding(vertical = 12.dp, horizontal = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            dessin(v, couleur)
            Text(
                libelle(v), color = couleur, fontSize = 12.sp, maxLines = 1,
                fontWeight = if (oui) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }
}

/** Barres de signal : `n` allumées sur trois. */
@Composable
fun Barres(n: Int, couleur: Color, hauteur: Dp = 22.dp) = Row(
    horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom,
) {
    for (i in 1..3) Box(
        Modifier.size(hauteur * .24f, hauteur * (.34f + .22f * i)).clip(RoundedCornerShape(2.dp))
            .background(if (i <= n) couleur else couleur.copy(alpha = .25f))
    )
}

/** Drapeau du serveur, ou son symbole si le pays est inconnu. */
@Composable
fun Embleme(s: Serveur, taille: Dp = 48.dp) = Box(
    Modifier.size(taille).clip(CircleShape).background(Relief), contentAlignment = Alignment.Center,
) {
    val pays = s.pays
    when {
        pays != null -> Text(Noms.drapeau(pays), fontSize = (taille.value * .52f).sp)
        s.torSeul || ".onion" in s.conf.serveur -> Icone(R.drawable.s_layers, Violet, taille * .5f)
        else -> Icone(R.drawable.s_dns, Violet, taille * .5f)
    }
}

/** Le fournisseur, sauf si le nom du serveur le dit déjà. */
@Composable
fun Fournisseur(s: Serveur) {
    val f = if (s.torSeul) stringResource(R.string.tor_seul_note) else Noms.fournisseur(s.conf)
    if (s.torSeul || !s.nom.startsWith(f, ignoreCase = true)) Text(f, color = Discret, fontSize = 13.sp)
}

/** Grand bouton d'import : une image, un mot. */
@Composable
fun Tuile(
    @DrawableRes icone: Int, @StringRes titre: Int, couleur: Color,
    modifier: Modifier = Modifier, appui: () -> Unit,
) = Column(
    modifier.clip(RoundedCornerShape(24.dp)).background(couleur.copy(alpha = .14f))
        .clickable(role = Role.Button, onClick = appui).padding(vertical = 18.dp, horizontal = 8.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    Icone(icone, couleur, 36.dp)
    Text(
        stringResource(titre), color = Clair, fontSize = 15.sp, textAlign = TextAlign.Center,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}
