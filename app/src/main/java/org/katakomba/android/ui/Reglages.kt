package org.katakomba.android.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.katakomba.android.BuildConfig
import org.katakomba.android.Energie
import org.katakomba.android.Etat
import org.katakomba.android.Noms
import org.katakomba.android.Options
import org.katakomba.android.Phase
import org.katakomba.android.R
import org.katakomba.android.Serveurs
import org.katakomba.android.TunnelService
import org.katakomba.android.Vue
import java.util.Locale

/** Ouvre un écran des réglages d'Android, absent de certains téléphones.  À
 *  part : sinon, rouvrir Katakomba ramènerait à cet écran. */
internal fun Context.ouvrir(action: String, uri: Uri? = null) = try {
    startActivity(Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
} catch (_: ActivityNotFoundException) {
    startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Reglages(
    vue: Vue, o: Options, aide: () -> Unit, pays: () -> Unit, journal: () -> Unit, licences: () -> Unit,
) {
    val c = LocalContext.current
    /** `tunnel` : le réglage touche au tunnel, repris aussitôt s'il est monté. */
    fun changer(tunnel: Boolean, f: (Options) -> Options) {
        Options.changer(c, f)
        if (tunnel) TunnelService.appliquer(c)
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Titre(R.string.reglages) }
            val texte = stringResource(R.string.aide)
            IconButton(aide, Modifier.padding(top = 12.dp).semantics { contentDescription = texte }) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(Relief).clearAndSetSemantics {},
                    contentAlignment = Alignment.Center,
                ) { Text("?", color = Violet, fontSize = 18.sp) }
            }
        }
        val torSeul = Serveurs.choisi.collectAsState().value == Serveurs.TOR
        Blocage(vue)
        Bloc {
            Interrupteur(R.drawable.s_bolt, Orange, stringResource(R.string.r_demarrage), o.demarrage) { v ->
                changer(false) { it.copy(demarrage = v) }
            }
            Interrupteur(R.drawable.s_notifications_active, Cyan, stringResource(R.string.r_prevenir), o.prevenir) { v ->
                changer(true) { it.copy(prevenir = v) }
            }
            // Tor seul : pas de serveur, donc ni secours ni circuit à lui choisir.
            // Sans blocage total, pas de secours vers un serveur d'une autre adresse.
            val liste by Serveurs.liste.collectAsState()
            val limite = o.bascule && !vue.verrou && vue.phase != Phase.ARRETE &&
                liste.any { it.forme != liste.first().forme }
            if (!torSeul) Interrupteur(
                R.drawable.s_swap_horiz, Vert, stringResource(R.string.r_bascule), o.bascule,
                if (limite) stringResource(R.string.r_bascule_limite) else null,
            ) { v -> changer(true) { it.copy(bascule = v) } }
            Interrupteur(
                R.drawable.s_home, Orange, stringResource(R.string.r_local), o.local,
                if (o.local && vue.verrou) stringResource(R.string.r_local_verrou) else null,
            ) { v -> changer(true) { it.copy(local = v) } }
        }
        if (!torSeul) Bloc {
            Ligne(R.drawable.s_speed, Cyan, stringResource(R.string.r_vitesse), note = stringResource(R.string.r_vitesse_note))
            Choix(
                listOf(0, 1500, 1000, 600), o.latenceMax, { v -> changer(true) { it.copy(latenceMax = v) } },
                { if (it == 0) stringResource(R.string.r_vitesse_libre) else "$it ms" },
            ) { v, teinte -> Barres(when (v) { 0 -> 0; 1500 -> 1; 1000 -> 2; else -> 3 }, teinte) }
        }
        Bloc {
            Ligne(R.drawable.s_battery_saver, Vert, stringResource(R.string.r_energie))
            Choix(
                Energie.entries, o.energie, { v -> changer(true) { it.copy(energie = v) } },
                {
                    stringResource(
                        when (it) {
                            Energie.ECO -> R.string.r_eco
                            Energie.EQUILIBRE -> R.string.r_equilibre
                            Energie.ANONYMAT -> R.string.r_anonymat
                        }
                    )
                },
            ) { v, teinte ->
                Icone(
                    when (v) {
                        Energie.ECO -> R.drawable.s_eco
                        Energie.EQUILIBRE -> R.drawable.s_balance
                        Energie.ANONYMAT -> R.drawable.s_shield_lock
                    }, teinte,
                )
            }
        }
        Bloc(Modifier.clickable(onClick = pays)) {
            Ligne(R.drawable.s_block, Rouge, stringResource(R.string.r_pays)) { Icone(R.drawable.s_chevron_right, Discret) }
            if (o.paysExclus.isNotEmpty()) FlowRow(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) { for (p in o.paysExclus.sorted()) Text(Noms.drapeau(p), fontSize = 22.sp) }
        }
        Bloc {
            Ligne(R.drawable.s_article, Violet, stringResource(R.string.journal), Modifier.clickable(onClick = journal)) {
                Icone(R.drawable.s_chevron_right, Discret)
            }
            var sur by remember { mutableStateOf(false) }
            Ligne(
                R.drawable.s_restart_alt, if (sur) Rouge else Orange,
                stringResource(if (sur) R.string.confirmer else R.string.r_oublier),
                Modifier.clickable {
                    if (sur) TunnelService.oublierTor(c)
                    sur = !sur
                },
            )
            if (Build.VERSION.SDK_INT >= 33) Ligne(
                R.drawable.s_language, Cyan, stringResource(R.string.r_langue),
                Modifier.clickable {
                    c.ouvrir(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", c.packageName, null))
                },
            ) { Text(LocalLocale.current.platformLocale.language.uppercase(), color = Discret, fontSize = 15.sp) }
        }
        Text(
            "Katakomba ${BuildConfig.VERSION_NAME} · ${stringResource(R.string.licences)}",
            Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(CircleShape)
                .clickable(role = Role.Button, onClick = licences).padding(vertical = 14.dp),
            color = Discret, fontSize = 13.sp, textAlign = TextAlign.Center,
        )
    }
}

/** « VPN permanent » : réglage d'Android, que l'application ne peut que montrer. */
@Composable
private fun Blocage(vue: Vue) {
    val c = LocalContext.current
    var ouvert by remember { mutableStateOf(false) }
    val complet = vue.permanent && vue.verrou
    Bloc(Modifier.clickable { ouvert = !ouvert }) {
        Ligne(
            if (complet) R.drawable.s_shield_lock else R.drawable.s_shield, if (complet) Vert else Orange,
            stringResource(R.string.r_blocage), note = stringResource(R.string.r_blocage_note),
        ) {
            if (complet) Icone(R.drawable.s_check_circle, Vert)
            else Icone(R.drawable.s_priority_high, Orange)
        }
        AnimatedVisibility(ouvert) {
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // L'écran d'Android, en réduction : quoi toucher, dans l'ordre.
                Apercu { Icone(R.drawable.s_settings, Violet) }
                Apercu(stringResource(R.string.vpn_permanent)) { Switch(true, null, Modifier.clearAndSetSemantics {}) }
                Apercu(stringResource(R.string.vpn_verrou)) { Switch(true, null, Modifier.clearAndSetSemantics {}) }
                Button({ c.ouvrir(Settings.ACTION_VPN_SETTINGS) }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.ouvrir), fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun Apercu(texte: String = "Katakomba", droite: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Relief)
        .padding(horizontal = 14.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(texte, Modifier.weight(1f), color = Clair, fontSize = 14.sp)
    Box(Modifier.size(52.dp, 36.dp), contentAlignment = Alignment.Center) { droite() }
}

/** Pays où se trouvent la quasi-totalité des relais de sortie. */
private val PAYS = ("us de nl fr gb ch se at pl ro cz fi no dk lu be is ie es pt it gr bg hu sk si hr " +
    "rs ua md lt lv ee ru by tr ca mx br ar cl au nz jp kr sg hk tw cn in id my th vn il ae za").split(' ')
/** Alliance de renseignement dite des « 14 yeux ». */
private val QUATORZE = "us gb ca au nz dk fr nl no de be it es se".split(' ').toSet()

@Composable
fun PaysExclus(o: Options, fermer: () -> Unit) {
    val c = LocalContext.current
    var exclus by remember { mutableStateOf(o.paysExclus) }
    /** Tor ne redémarre qu'une fois, en quittant l'écran. */
    fun finir() {
        if (exclus != Options.courantes.value.paysExclus) {
            Options.changer(c) { it.copy(paysExclus = exclus) }
            TunnelService.appliquer(c)
        }
        fermer()
    }
    androidx.activity.compose.BackHandler(onBack = ::finir)
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Entete(R.string.r_pays, ::finir) {
            val tous = exclus.containsAll(QUATORZE)
            Text(
                stringResource(R.string.quatorze),
                Modifier.clip(CircleShape).background(if (tous) Rouge else Relief)
                    .toggleable(tous, role = Role.Checkbox) { exclus = if (it) exclus + QUATORZE else exclus - QUATORZE }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                color = if (tous) Fond else Clair, fontSize = 14.sp,
            )
        }
        LazyVerticalGrid(
            GridCells.Adaptive(84.dp), contentPadding = PaddingValues(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(PAYS, key = { it }) { p ->
                val exclu = p in exclus
                Column(
                    Modifier.clip(RoundedCornerShape(18.dp)).background(if (exclu) Rouge.copy(alpha = .18f) else Carte)
                        .toggleable(exclu, role = Role.Checkbox) { exclus = if (it) exclus + p else exclus - p }
                        .padding(vertical = 10.dp, horizontal = 4.dp).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(Noms.drapeau(p), Modifier.alpha(if (exclu) .35f else 1f), fontSize = 32.sp)
                        if (exclu) Icone(R.drawable.s_block, Rouge, 38.dp)
                    }
                    Text(
                        Locale.Builder().setRegion(p.uppercase()).build().displayCountry,
                        color = if (exclu) Rouge else Discret, fontSize = 11.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun Journal(fermer: () -> Unit) {
    val c = LocalContext.current
    val textes = LocalResources.current
    val lignes by Etat.journal.collectAsState()
    val position = rememberLazyListState()
    LaunchedEffect(lignes.size) { if (lignes.isNotEmpty()) position.scrollToItem(lignes.size - 1) }
    androidx.activity.compose.BackHandler(onBack = fermer)
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Entete(R.string.journal, fermer) {
            IconButton({
                c.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Katakomba", lignes.joinToString("\n") { "${it.heure} ${it.message.texte(textes)}" }))
            }) { Icone(R.drawable.s_content_copy, Violet, texte = stringResource(R.string.copier)) }
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(bottom = 12.dp).clip(RoundedCornerShape(24.dp)).background(Carte),
            position, contentPadding = PaddingValues(16.dp),
        ) {
            items(lignes) { l ->
                Row(Modifier.padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(l.heure, color = Discret, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    Text(l.message.texte(textes), color = Clair, fontSize = 13.sp, lineHeight = 17.sp)
                }
            }
        }
    }
}

/** Katakomba et ce qu'il embarque : licences libres, textes complets. */
@Composable
fun Licences(fermer: () -> Unit) {
    val textes = LocalResources.current
    val lignes = remember { textes.openRawResource(R.raw.licences).bufferedReader().use { it.readLines() } }
    androidx.activity.compose.BackHandler(onBack = fermer)
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Entete(R.string.licences, fermer) {}
        LazyColumn(
            Modifier.fillMaxSize().padding(bottom = 12.dp).clip(RoundedCornerShape(24.dp)).background(Carte),
            contentPadding = PaddingValues(16.dp),
        ) {
            items(lignes) { l ->
                if (l.startsWith("# ")) Text(l.drop(2), Modifier.padding(top = 18.dp), color = Violet, fontSize = 16.sp)
                else Text(l, color = Discret, fontSize = 11.sp, lineHeight = 15.sp)
            }
        }
    }
}

@Composable
internal fun Entete(titre: Int, retour: () -> Unit, droite: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    IconButton(retour) { Icone(R.drawable.s_arrow_back, texte = stringResource(R.string.retour)) }
    Text(stringResource(titre), Modifier.weight(1f).padding(start = 6.dp), color = Clair, fontSize = 20.sp)
    droite()
}
