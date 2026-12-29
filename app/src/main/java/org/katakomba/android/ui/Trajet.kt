package org.katakomba.android.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.katakomba.android.Noms
import org.katakomba.android.Phase
import org.katakomba.android.R
import org.katakomba.android.Serveur
import org.katakomba.android.Vue

private val ROND = 44.dp
private val TUNNEL = 54.dp

/** Une étape du trajet : un logo en couleurs, ou une icône à teinter. */
private class Etape(
    val nom: String, @DrawableRes val dessin: Int, val logo: Boolean = false, val drapeau: String? = null,
    val protocole: String? = null,
)

/** Le logo du fournisseur, ou null : serveur personnel, .onion. */
@DrawableRes
private fun logo(s: Serveur) = if (".onion" in s.conf.serveur) null else when (s.conf.emballage) {
    "proton" -> R.drawable.logo_proton
    "mullvad" -> R.drawable.logo_mullvad
    "ivpn" -> R.drawable.logo_ivpn
    else -> null
}

/**
 * Le chemin d'un paquet : téléphone → FAI → Tor → VPN → Internet.  Chaque étape
 * s'allume à son tour.  Connecté, un tunnel entoure la partie où le FAI ne peut
 * rien lire, et un point voyage quand des données passent vraiment.
 */
@Composable
fun Trajet(vue: Vue, serveur: Serveur) {
    val etapes = buildList {
        add(Etape(stringResource(R.string.etape_telephone), R.drawable.s_smartphone))
        add(Etape(stringResource(R.string.etape_fai), R.drawable.s_cell_tower))
        add(Etape("Tor", R.drawable.relais))
        if (!serveur.torSeul) {
            val logo = logo(serveur)
            add(Etape(
                if (logo == null) "VPN" else Noms.fournisseur(serveur.conf), logo ?: R.drawable.s_dns,
                logo != null, serveur.pays?.let(Noms::drapeau), "WireGuard",
            ))
        }
        add(Etape("Internet", R.drawable.s_public))
    }
    val allumees = when (vue.phase) {
        Phase.ARRETE, Phase.INTERDIT -> 0
        Phase.SANS_RESEAU -> 1
        Phase.TOR -> 2
        Phase.POIGNEE, Phase.MUET -> 3
        Phase.CONNECTE -> etapes.size
    }
    val attente = vue.phase in setOf(Phase.TOR, Phase.POIGNEE, Phase.MUET)
    val connecte = vue.phase == Phase.CONNECTE
    val description = etapes.joinToString { listOfNotNull(it.nom, it.protocole).joinToString(" ") }
    val teinte by animateColorAsState(couleur(vue.phase), tween(500), label = "trajet")
    BoxWithConstraints(
        Modifier.fillMaxWidth().widthIn(max = 460.dp).clearAndSetSemantics { contentDescription = description },
    ) {
        // Suit la taille de texte du téléphone, tant que « Téléphone » tient.
        val texte = with(LocalDensity.current) { minOf(12.sp.toDp(), maxWidth / etapes.size / 5).toSp() }
        Liens(vue, etapes.size, allumees, attente, connecte, teinte)
        Row(Modifier.fillMaxWidth().padding(top = (TUNNEL - ROND) / 2)) {
            etapes.forEachIndexed { i, e ->
                Column(
                    Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Noeud(e, i < allumees, teinte)
                    Text(
                        e.nom, Modifier.padding(top = 8.dp), color = if (i < allumees) Clair else Discret, fontSize = texte,
                        letterSpacing = 0.sp, lineHeight = 1.4.em, maxLines = 1, softWrap = false,
                    )
                    if (e.protocole != null) Protocole(e.protocole, i < allumees, texte * .82f)
                }
            }
        }
    }
}

/** Le protocole du VPN.  Ni vert ni orange : ce n'est pas un état. */
@Composable
private fun Protocole(nom: String, allume: Boolean, taille: TextUnit) {
    val c by animateColorAsState(if (allume) Cyan else Discret, tween(500), label = "protocole")
    Text(
        nom, Modifier.clip(CircleShape).background(c.copy(alpha = .14f)).padding(horizontal = 5.dp, vertical = 1.dp),
        color = c, fontSize = taille, letterSpacing = 0.sp, lineHeight = 1.4.em, maxLines = 1, softWrap = false,
    )
}

@Composable
private fun Noeud(e: Etape, allume: Boolean, teinte: Color) {
    val c by animateColorAsState(if (allume) teinte else Discret.copy(alpha = .55f), tween(500), label = "noeud")
    // Opaque : le paquet passe derrière.
    val fond = if (e.logo) Relief else c.copy(alpha = .16f).compositeOver(Fond)
    Box(Modifier.size(ROND)) {
        Box(
            Modifier.fillMaxSize().clip(CircleShape).background(fond)
                .border(1.5.dp, if (allume) c else Relief, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (e.logo) Image(
                painterResource(e.dessin), null,
                // Celui de Mullvad est déjà un rond ; Proton a sa propre marge.
                Modifier.size(when (e.dessin) {
                    R.drawable.logo_mullvad -> ROND - 3.dp
                    R.drawable.logo_proton -> 40.dp
                    else -> 26.dp
                }),
                alpha = if (allume) 1f else .5f,
                colorFilter = if (allume) null else GRIS,
            ) else Icone(e.dessin, c)
        }
        if (e.drapeau != null) Text(
            e.drapeau, Modifier.align(Alignment.BottomEnd).offset(4.dp, 3.dp),
            fontSize = with(LocalDensity.current) { 14.dp.toSp() }, lineHeight = 1.em,
        )
    }
}

private val GRIS = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/** Le tunnel, les pointillés entre les étapes, et les paquets. */
@Composable
private fun Liens(vue: Vue, n: Int, allumees: Int, attente: Boolean, connecte: Boolean, teinte: Color) {
    // Animé seulement pendant une attente, ou au passage de données : au
    // repos, l'écran connecté ne coûte rien.
    val avance = if (attente) rememberInfiniteTransition(label = "lien").animateFloat(
        0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "lien",
    ) else null
    val tunnel by animateFloatAsState(if (connecte) 1f else 0f, tween(900), label = "tunnel")
    val aller = paquet(vue.emis, connecte)
    val retour = paquet(vue.recus, connecte)
    Canvas(Modifier.fillMaxWidth().height(TUNNEL)) {
        val pas = size.width / n
        val y = size.height / 2
        fun x(i: Float) = pas * (i + .5f)
        if (tunnel > 0f) {
            // Jusqu'à l'avant-dernière étape : Tor, ou le VPN.
            val coin = Offset(x(0f) - y, 0f)
            val taille = Size((x(n - 2f) - x(0f)) * tunnel + size.height, size.height)
            drawRoundRect(teinte.copy(alpha = .13f * tunnel), coin, taille, CornerRadius(y))
            drawRoundRect(
                teinte.copy(alpha = .45f * tunnel), coin, taille, CornerRadius(y), Stroke(1.dp.toPx()),
            )
        }
        val rayon = ROND.toPx() / 2
        for (i in 0 until n - 1) {
            val debut = x(i.toFloat()) + rayon
            val vide = pas - 2 * rayon
            for (k in 0..2) {
                val eclat = when {
                    i + 1 < allumees -> .8f
                    avance != null && i + 1 == allumees -> if ((avance.value * 3).toInt() == k) 1f else .3f
                    else -> 0f
                }
                drawCircle(
                    if (eclat > 0f) teinte.copy(alpha = eclat) else Discret.copy(alpha = .3f),
                    minOf(1.8.dp.toPx(), vide / 11), Offset(debut + vide * (k + 1) / 4, y),
                )
            }
        }
        if (connecte) for ((p, c, sens) in listOf(Triple(aller, Violet, 1), Triple(retour, Cyan, -1))) {
            if (p.value <= 0f || p.value >= 1f) continue
            val ou = Offset(x((if (sens > 0) p.value else 1 - p.value) * (n - 1)), y - sens * 5.dp.toPx())
            drawCircle(c.copy(alpha = .3f), 7.dp.toPx(), ou)
            drawCircle(c, 4.dp.toPx(), ou)
        }
    }
}

/** De 0 à 1 à chaque fois que le compteur monte. */
@Composable
private fun paquet(octets: Long, actif: Boolean): Animatable<Float, *> {
    val a = remember { Animatable(1f) }
    val vus = remember { longArrayOf(octets) }
    LaunchedEffect(octets, actif) {
        val neufs = octets > vus[0]
        vus[0] = octets
        a.snapTo(if (neufs && actif) 0f else 1f)
        if (neufs && actif) a.animateTo(1f, tween(1700, easing = LinearEasing))
    }
    return a
}
