package org.katakomba.android

import android.Manifest
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.katakomba.android.ui.Accueil
import org.katakomba.android.ui.Aide
import org.katakomba.android.ui.Carte
import org.katakomba.android.ui.Discret
import org.katakomba.android.ui.Fond
import org.katakomba.android.ui.Icone
import org.katakomba.android.ui.Journal
import org.katakomba.android.ui.Licences
import org.katakomba.android.ui.ListeServeurs
import org.katakomba.android.ui.PaysExclus
import org.katakomba.android.ui.Reglages
import org.katakomba.android.ui.Relief
import org.katakomba.android.ui.Rouge
import org.katakomba.android.ui.Scanner
import org.katakomba.android.ui.Theme
import org.katakomba.android.ui.Violet

private enum class Ecran(val icone: Int, val titre: Int) {
    ACCUEIL(R.drawable.s_shield, R.string.connexion),
    SERVEURS(R.drawable.s_public, R.string.serveurs),
    REGLAGES(R.drawable.s_settings, R.string.reglages),
    SCANNER(0, 0), AIDE(0, 0), PAYS(0, 0), JOURNAL(0, 0), LICENCES(0, 0),
}

class MainActivity : ComponentActivity() {
    private var ecran by mutableStateOf(Ecran.ACCUEIL)
    /** Motifs d'un import refusé, ou null. */
    private var refus by mutableStateOf<List<String>?>(null)
    /** Le réseau est-il retiré à l'application (GrapheneOS) ? */
    private var interdit by mutableStateOf(false)

    private val accord = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) TunnelService.demarrer(this)
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { autoriser() }
    private val fichiers = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::importer)

    override fun onCreate(savedInstanceState: Bundle?) {
        val sombre = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(sombre, sombre)
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString("ecran")?.let { ecran = Ecran.valueOf(it) }
        setContent { Theme { Application() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("ecran", ecran.name)
    }

    override fun onStart() {
        super.onStart()
        Etat.regarde = true
        interdit = AccesReseau.interdit()
        Relance.reprendre(this)
        TunnelService.rafraichir(this)
    }

    override fun onStop() {
        Etat.regarde = false
        super.onStop()
    }

    // ── Connexion ────────────────────────────────────────────────────────────

    private fun basculer() {
        if (Etat.vue.value.phase != Phase.ARRETE) return TunnelService.arreter(this)
        // Demandée ici, quand elle a un sens ; refusée, on se connecte quand même.
        if (Build.VERSION.SDK_INT >= 33 && !demandee()) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            autoriser()
        }
    }

    private fun demandee(): Boolean {
        val p = getSharedPreferences("relance", MODE_PRIVATE)
        return p.getBoolean("notifications", false)
            .also { p.edit().putBoolean("notifications", true).apply() }
    }

    private fun autoriser() {
        val demande = VpnService.prepare(this)
        if (demande != null) accord.launch(demande) else TunnelService.demarrer(this)
    }

    // ── Import ───────────────────────────────────────────────────────────────

    private fun choisirFichiers() = fichiers.launch(arrayOf("*/*"))

    /** Hors du fil de l'écran : lire une grande image prend des secondes. */
    private fun importer(uris: List<Uri>) {
        if (uris.isEmpty()) return
        lifecycleScope.launch {
            val motifs = mutableListOf<String>()
            var ajoutes = 0
            withContext(Dispatchers.IO) {
                for (uri in uris) essayer(motifs) { Importation.fichier(applicationContext, uri); ajoutes++ }
            }
            conclure(ajoutes, motifs)
        }
    }

    private fun qrLu(texte: String) {
        val motifs = mutableListOf<String>()
        var ajoutes = 0
        essayer(motifs) { Serveurs.ajouter(this, texte, null); ajoutes++ }
        conclure(ajoutes, motifs)
    }

    private fun essayer(motifs: MutableList<String>, action: () -> Unit) {
        try {
            action()
        } catch (e: ConfRefusee) {
            // Une seule phrase si ce n'est pas du tout un fichier WireGuard.
            motifs += if (Motif(Motif.Quoi.ABSENT, "PrivateKey") in e.motifs) listOf(getString(R.string.pas_wireguard))
            else e.motifs.map { getString(it.quoi.texte, it.precision) }
        } catch (e: Exception) {
            motifs += e.toString()
        }
    }

    private fun conclure(ajoutes: Int, motifs: List<String>) {
        if (motifs.isNotEmpty()) refus = motifs.distinct()
        // Premier VPN, alors que Tor seul est en service : il prend la suite.
        if (ajoutes > 0 && Etat.vue.value.serveur == Serveurs.TOR && Serveurs.courant()?.torSeul == false) {
            TunnelService.appliquer(this)
        }
        if (ecran == Ecran.SCANNER || ajoutes > 0) {
            // Premier serveur : retour au bouton de connexion.
            ecran = if (Serveurs.liste.value.size <= 1) Ecran.ACCUEIL else Ecran.SERVEURS
        }
    }

    // ── Écran ────────────────────────────────────────────────────────────────

    @Composable
    private fun Application() {
        val vue by Etat.vue.collectAsState()
        val liste by Serveurs.liste.collectAsState()
        val choisi by Serveurs.choisi.collectAsState()
        val options by Options.courantes.collectAsState()
        val courant = Serveurs.choix(liste, choisi)
        // En service, peut-être un serveur de secours.
        val enService = vue.serveur?.let { id -> if (id == Serveurs.TOR) Serveurs.torSeul else liste.find { it.id == id } }
        refus?.let { Refus(it) }
        when (ecran) {
            Ecran.SCANNER -> {
                BackHandler { ecran = Ecran.ACCUEIL }
                return Scanner(::qrLu, ::choisirFichiers) { ecran = Ecran.ACCUEIL }
            }
            Ecran.AIDE -> return Plein { Aide { ecran = Ecran.REGLAGES } }
            Ecran.PAYS -> return Plein { PaysExclus(options) { ecran = Ecran.REGLAGES } }
            Ecran.JOURNAL -> return Plein { Journal { ecran = Ecran.REGLAGES } }
            Ecran.LICENCES -> return Plein { Licences { ecran = Ecran.REGLAGES } }
            else -> {}
        }
        BackHandler(ecran != Ecran.ACCUEIL) { ecran = Ecran.ACCUEIL }
        Scaffold(
            containerColor = Fond,
            bottomBar = {
                NavigationBar(containerColor = Carte) {
                    for (e in Ecran.entries.take(3)) NavigationBarItem(
                        e == ecran, { ecran = e },
                        icon = { Icone(e.icone, if (e == ecran) Violet else Discret) },
                        label = { Text(stringResource(e.titre)) },
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = Relief, selectedTextColor = Violet, unselectedTextColor = Discret,
                        ),
                    )
                }
            },
        ) { marges ->
            Box(Modifier.padding(marges)) {
                when (ecran) {
                    Ecran.SERVEURS -> ListeServeurs(vue, liste, courant, { ecran = Ecran.SCANNER }, ::choisirFichiers)
                    Ecran.REGLAGES -> Reglages(
                        vue, options, { ecran = Ecran.AIDE }, { ecran = Ecran.PAYS }, { ecran = Ecran.JOURNAL }, { ecran = Ecran.LICENCES },
                    )
                    else -> Accueil(
                        vue, interdit, enService ?: courant, ::basculer,
                        { TunnelService.nouveauCircuit(this@MainActivity) }, { ecran = Ecran.SERVEURS },
                        { ecran = Ecran.SCANNER }, ::choisirFichiers,
                        { Serveurs.choisir(this@MainActivity, Serveurs.TOR) },
                    )
                }
            }
        }
    }

    @Composable
    private fun Plein(contenu: @Composable () -> Unit) =
        Box(Modifier.fillMaxSize().background(Fond).safeDrawingPadding()) { contenu() }

    @Composable
    private fun Refus(motifs: List<String>) = AlertDialog(
        { refus = null },
        confirmButton = { TextButton({ refus = null }) { Text(stringResource(android.R.string.ok)) } },
        icon = { Icone(R.drawable.s_warning, Rouge) },
        title = { Text(stringResource(R.string.refuse)) },
        text = { Text(motifs.take(4).joinToString("\n"), color = Discret) },
        containerColor = Carte,
    )
}
