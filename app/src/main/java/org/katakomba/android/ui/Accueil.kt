package org.katakomba.android.ui

import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.katakomba.android.Noms
import org.katakomba.android.Phase
import org.katakomba.android.R
import org.katakomba.android.Serveur
import org.katakomba.android.TunnelService
import org.katakomba.android.Vue

fun couleur(p: Phase) = when (p) {
    Phase.ARRETE -> Violet
    Phase.CONNECTE -> Vert
    Phase.INTERDIT -> Rouge
    else -> Orange
}

@Composable
fun Accueil(
    vue: Vue, interdit: Boolean, serveur: Serveur?, basculer: () -> Unit, circuit: () -> Unit,
    serveurs: () -> Unit, scanner: () -> Unit, fichier: () -> Unit, torSeul: () -> Unit,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    // Centré quand tout tient, défilant sur un petit écran ou en grand texte.
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) { Contenu(vue, interdit, serveur, basculer, circuit, serveurs, scanner, fichier, torSeul) }
}

@Composable
private fun ColumnScope.Contenu(
    vue: Vue, interdit: Boolean, serveur: Serveur?, basculer: () -> Unit, circuit: () -> Unit,
    serveurs: () -> Unit, scanner: () -> Unit, fichier: () -> Unit, torSeul: () -> Unit,
) {
    if (serveur == null) {
        Image(painterResource(R.drawable.embleme), null, Modifier.size(220.dp))
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.bienvenue), color = Clair, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(28.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Tuile(R.drawable.s_qr_code_scanner, R.string.scanner, Cyan, Modifier.weight(1f), scanner)
            Tuile(R.drawable.s_folder_open, R.string.fichier, Violet, Modifier.weight(1f), fichier)
        }
        Spacer(Modifier.height(12.dp))
        Bloc(Modifier.clickable(role = Role.Button, onClick = torSeul)) {
            Ligne(
                R.drawable.s_layers, Vert, stringResource(R.string.sans_vpn),
                note = stringResource(R.string.tor_seul_note),
            ) { Icone(R.drawable.s_chevron_right, Discret) }
        }
        return
    }
    Spacer(Modifier.height(16.dp))
    Trajet(vue, serveur)
    Spacer(Modifier.height(24.dp))
    GrosBouton(vue, basculer)
    Spacer(Modifier.height(16.dp))
    val teinte by animateColorAsState(if (vue.phase == Phase.ARRETE) Clair else couleur(vue.phase), label = "etat")
    Text(
        stringResource(TunnelService.libelle(vue.phase)),
        color = teinte, fontSize = 26.sp, fontWeight = FontWeight.SemiBold,
    )
    Box(Modifier.height(24.dp), contentAlignment = Alignment.Center) {
        when (vue.phase) {
            Phase.CONNECTE -> Duree(vue.depuis)
            Phase.TOR -> Text("${vue.bootstrap} %", color = Discret, fontSize = 15.sp)
            else -> {}
        }
    }
    Spacer(Modifier.height(14.dp))
    if (interdit || vue.phase == Phase.INTERDIT) {
        ReseauInterdit()
        Spacer(Modifier.height(14.dp))
    }
    if (vue.phase == Phase.ARRETE && vue.verrou) {
        InternetBloque()
        Spacer(Modifier.height(14.dp))
    }
    AnimatedVisibility(vue.phase == Phase.CONNECTE) {
        Column { Mesures(vue, circuit); Spacer(Modifier.height(14.dp)) }
    }
    Bloc(Modifier.clickable(onClick = serveurs)) {
        Row(
            Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Embleme(serveur)
            Column(Modifier.weight(1f)) {
                Text(serveur.nom, color = Clair, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (vue.secours) Text(stringResource(R.string.secours), color = Orange, fontSize = 13.sp)
                else Fournisseur(serveur)
            }
            Icone(R.drawable.s_chevron_right, Discret)
        }
    }
    Spacer(Modifier.height(20.dp))
}

/** GrapheneOS : l'autorisation « Network » est retirée.  Un appui mène au
 *  bon écran. */
@Composable
private fun ReseauInterdit() {
    val c = LocalContext.current
    Bloc(Modifier.clickable(role = Role.Button) {
        c.ouvrir(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", c.packageName, null))
    }) {
        Ligne(
            R.drawable.s_block, Rouge, stringResource(R.string.interdit_titre),
            note = stringResource(R.string.interdit_aide),
        ) { Icone(R.drawable.s_chevron_right, Discret) }
    }
}

/** « Bloquer les connexions sans VPN » est actif, d'office sous GrapheneOS :
 *  déconnecté, le téléphone n'a plus Internet du tout. */
@Composable
private fun InternetBloque() {
    val c = LocalContext.current
    Bloc(Modifier.clickable(role = Role.Button) { c.ouvrir(Settings.ACTION_VPN_SETTINGS, null) }) {
        Ligne(
            R.drawable.s_shield_lock, Orange, stringResource(R.string.bloque_titre),
            note = stringResource(R.string.bloque_aide),
        ) { Icone(R.drawable.s_chevron_right, Discret) }
    }
}

/** Téléphone → Tor → serveur → Internet : chaque étape s'allume à son tour. */
@Composable
private fun Trajet(vue: Vue, serveur: Serveur) {
    val etapes = when (vue.phase) {
        Phase.ARRETE, Phase.SANS_RESEAU, Phase.INTERDIT -> 0
        Phase.TOR -> 1
        Phase.POIGNEE, Phase.MUET -> 2
        Phase.CONNECTE -> 4
    }
    val description = stringResource(if (serveur.torSeul) R.string.trajet_tor else R.string.trajet)
    Row(
        Modifier.fillMaxWidth().widthIn(max = 420.dp).semantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val teinte = couleur(vue.phase)
        Noeud(R.drawable.s_smartphone, etapes >= 1, teinte)
        Lien(etapes >= 2, etapes == 1, teinte)
        Noeud(R.drawable.s_layers, etapes >= 2, teinte)
        if (!serveur.torSeul) {
            Lien(etapes >= 3, etapes == 2, teinte)
            Noeud(R.drawable.s_dns, etapes >= 3, teinte, serveur.pays?.let(Noms::drapeau))
        }
        Lien(etapes >= 4, serveur.torSeul && etapes == 2, teinte)
        Noeud(R.drawable.s_public, etapes >= 4, teinte)
    }
}

@Composable
private fun Noeud(icone: Int, allume: Boolean, teinte: Color, drapeau: String? = null) {
    val c by animateColorAsState(if (allume) teinte else Discret.copy(alpha = .55f), tween(500), label = "noeud")
    Box(Modifier.size(46.dp)) {
        Box(
            Modifier.fillMaxSize().clip(CircleShape).background(c.copy(alpha = .15f)),
            contentAlignment = Alignment.Center,
        ) { Icone(icone, c) }
        if (drapeau != null) Text(drapeau, Modifier.align(Alignment.BottomEnd), fontSize = 14.sp)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Lien(allume: Boolean, avance: Boolean, teinte: Color) {
    // Animé seulement pendant une attente : l'écran connecté ne coûte rien.
    val phase = if (avance) rememberInfiniteTransition(label = "lien").animateFloat(
        0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "lien",
    ).value else 0f
    Canvas(Modifier.weight(1f).height(46.dp)) {
        val n = 4
        for (i in 0 until n) {
            val x = size.width * (i + .5f) / n
            val eclat = when {
                allume -> 1f
                avance -> if ((phase * n).toInt() == i) 1f else .25f
                else -> 0f
            }
            drawCircle(
                if (eclat > 0f) teinte.copy(alpha = eclat) else Discret.copy(alpha = .3f),
                3.dp.toPx(), Offset(x, size.height / 2),
            )
        }
    }
}

/**
 * L'emblème, au centre de trois anneaux : les trois relais de Tor.  Ils se
 * remplissent l'un après l'autre pendant son démarrage.
 */
@Composable
private fun GrosBouton(vue: Vue, appui: () -> Unit) {
    val teinte by animateColorAsState(couleur(vue.phase), tween(600), label = "teinte")
    val progres by animateFloatAsState(
        when (vue.phase) {
            Phase.ARRETE, Phase.SANS_RESEAU, Phase.INTERDIT -> 0f
            Phase.TOR -> vue.bootstrap / 100f
            else -> 1f
        }, tween(600), label = "progres",
    )
    val attente = vue.phase in setOf(Phase.TOR, Phase.POIGNEE, Phase.MUET)
    val tour = if (attente) rememberInfiniteTransition(label = "tour").animateFloat(
        0f, 360f, infiniteRepeatable(tween(4000, easing = LinearEasing), RepeatMode.Restart), label = "tour",
    ).value else 0f
    val action = stringResource(if (vue.phase == Phase.ARRETE) R.string.connecter else R.string.deconnecter)
    Box(
        Modifier.widthIn(max = 290.dp).fillMaxWidth(.8f).aspectRatio(1f).clip(CircleShape)
            .clickable(
                remember { MutableInteractionSource() }, androidx.compose.material3.ripple(color = teinte),
                role = Role.Button, onClickLabel = action, onClick = appui,
            ).semantics { contentDescription = action },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val trait = 7.dp.toPx()
            drawCircle(
                Brush.radialGradient(
                    listOf(teinte.copy(alpha = if (vue.phase == Phase.ARRETE) .16f else .30f), Color.Transparent)
                )
            )
            for (i in 0..2) {
                val rayon = size.minDimension / 2 - trait - i * 15.dp.toPx()
                val coin = Offset(center.x - rayon, center.y - rayon)
                val part = (progres * 3 - i).coerceIn(0f, 1f)
                drawCircle(teinte.copy(alpha = .13f), rayon, style = Stroke(trait))
                val depart = -90f + tour * (if (i % 2 == 0) 1 else -1)
                if (part > 0f) drawArc(
                    teinte.copy(alpha = 1f - .22f * i), depart, 360f * part, false, coin,
                    Size(rayon * 2, rayon * 2), style = Stroke(trait, cap = StrokeCap.Round),
                )
            }
        }
        val gris = if (progres == 0f && !attente) .35f else 1f
        Image(
            painterResource(R.drawable.embleme), null, Modifier.fillMaxSize(.66f),
            colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(gris) }),
        )
        Box(
            Modifier.align(Alignment.BottomCenter).size(60.dp).clip(CircleShape).background(Fond).padding(5.dp)
                .clip(CircleShape).background(teinte),
            contentAlignment = Alignment.Center,
        ) { Icone(R.drawable.s_power_settings_new, Fond, 28.dp) }
    }
}

@Composable
private fun Duree(depuis: Long) {
    var maintenant by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(depuis) {
        while (true) { maintenant = SystemClock.elapsedRealtime(); delay(1000) }
    }
    Text(
        DateUtils.formatElapsedTime((maintenant - depuis).coerceAtLeast(0) / 1000),
        color = Discret, fontSize = 15.sp,
    )
}

/** 3 barres sous 600 ms, 2 sous 1 200, 1 au-delà ; 0 : pas de mesure. */
fun barres(ms: Int) = when { ms <= 0 -> 0; ms < 600 -> 3; ms < 1200 -> 2; else -> 1 }

/** Ko, Mo, Go : « 572 octet(s) » n'apprend rien. */
@Composable
private fun volume(octets: Long): String {
    val unites = stringResource(R.string.unites).split(' ')
    var v = octets / 1000.0
    var i = 0
    while (v >= 1000 && i < unites.size - 1) { v /= 1000; i++ }
    val locale = LocalLocale.current.platformLocale
    return String.format(locale, if (v < 10) "%.1f %s" else "%.0f %s", v, unites[i])
}

@Composable
private fun Mesures(vue: Vue, circuit: () -> Unit) {
    val connecte = vue.phase == Phase.CONNECTE
    val teinte = if (connecte) Clair else Discret.copy(alpha = .5f)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Mesure(volume(vue.recus), teinte) {
            Icone(R.drawable.s_arrow_downward, if (connecte) Cyan else teinte, 20.dp, stringResource(R.string.recu))
        }
        Mesure(volume(vue.emis), teinte) {
            Icone(R.drawable.s_arrow_upward, if (connecte) Violet else teinte, 20.dp, stringResource(R.string.envoye))
        }
        val nouveau = stringResource(R.string.nouveau_circuit)
        Mesure(
            if (connecte && vue.latence > 0) "${vue.latence} ms" else "–", teinte,
            if (connecte) Modifier.clickable(onClickLabel = nouveau, onClick = circuit) else Modifier,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val n = if (connecte) barres(vue.latence) else 0
                Barres(n, when (n) { 3 -> Vert; 2 -> Orange; 1 -> Rouge; else -> teinte }, 20.dp)
                Icone(R.drawable.s_refresh, teinte, 18.dp, nouveau)
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Mesure(
    valeur: String, teinte: Color, modifier: Modifier = Modifier, image: @Composable () -> Unit,
) = Column(
    Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).background(Carte).then(modifier).padding(vertical = 12.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    Box(Modifier.height(22.dp), contentAlignment = Alignment.Center) { image() }
    Text(valeur, color = teinte, fontSize = 14.sp, maxLines = 1)
}
