package org.katakomba.android.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.katakomba.android.Phase
import org.katakomba.android.R
import org.katakomba.android.Serveur
import org.katakomba.android.Serveurs
import org.katakomba.android.TunnelService
import org.katakomba.android.Vue

@Composable
fun ListeServeurs(
    vue: Vue, liste: List<Serveur>, choisi: Serveur?, scanner: () -> Unit, fichier: () -> Unit,
) {
    val c = LocalContext.current
    var ouvert by remember { mutableStateOf<Serveur?>(null) }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Titre(R.string.serveurs) }
            items(liste + Serveurs.torSeul, key = { it.id }) { s ->
                val oui = s.id == choisi?.id
                val enService = vue.serveur == s.id && vue.phase != Phase.ARRETE
                val bord by animateColorAsState(
                    if (enService) couleur(vue.phase) else if (oui) Violet else Color.Transparent, label = "bord",
                )
                Row(
                    Modifier.animateItem().fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Carte)
                        .border(2.dp, bord, RoundedCornerShape(24.dp))
                        .selectable(oui, role = Role.RadioButton) {
                            if (!oui || vue.secours) {
                                Serveurs.choisir(c, s.id)
                                TunnelService.appliquer(c)
                            }
                        }.padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Embleme(s)
                    Column(Modifier.weight(1f)) {
                        Text(s.nom, color = Clair, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Fournisseur(s)
                    }
                    if (oui) Icone(R.drawable.s_check_circle, if (enService) bord else Violet)
                    if (s.torSeul) Spacer(Modifier.width(10.dp)) else IconButton({ ouvert = s }) {
                        Icone(R.drawable.s_edit, Discret, 22.dp, stringResource(R.string.modifier))
                    }
                }
            }
        }
        Row(
            Modifier.padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Tuile(R.drawable.s_qr_code_scanner, R.string.scanner, Cyan, Modifier.weight(1f), scanner)
            Tuile(R.drawable.s_folder_open, R.string.fichier, Violet, Modifier.weight(1f), fichier)
        }
    }
    ouvert?.let { s -> Fiche(s, premier = liste.firstOrNull()?.id == s.id) { ouvert = null } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Fiche(s: Serveur, premier: Boolean, fermer: () -> Unit) {
    val c = LocalContext.current
    var nom by remember(s.id) { mutableStateOf(s.nom) }
    var sur by remember(s.id) { mutableStateOf(false) }
    fun finir() {
        if (nom != s.nom) Serveurs.renommer(c, s.id, nom)
        fermer()
    }
    ModalBottomSheet(
        ::finir, containerColor = Carte,
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = false, isAppearanceLightNavigationBars = false,
        ),
    ) {
        Column(
            Modifier.padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Embleme(s, 56.dp)
                OutlinedTextField(
                    nom, { nom = it.take(40) }, Modifier.weight(1f), singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    trailingIcon = { Icone(R.drawable.s_edit, Discret, 20.dp) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { finir() }),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!premier) Tuile(R.drawable.s_arrow_upward, R.string.monter, Cyan, Modifier.weight(1f)) {
                    Serveurs.monter(c, s.id)
                    finir()
                }
                // Deux appuis : la clé effacée ne se retrouve pas.
                Tuile(
                    if (sur) R.drawable.s_warning else R.drawable.s_delete,
                    if (sur) R.string.confirmer else R.string.supprimer, Rouge, Modifier.weight(1f),
                ) {
                    if (sur) {
                        Serveurs.supprimer(c, s.id)
                        TunnelService.serveurSupprime(c, s.id)
                        fermer()
                    } else sur = true
                }
            }
        }
    }
}

@Composable
fun Titre(texte: Int) = Text(
    stringResource(texte), Modifier.padding(top = 20.dp, bottom = 8.dp, start = 4.dp),
    color = Clair, fontSize = 28.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
)
