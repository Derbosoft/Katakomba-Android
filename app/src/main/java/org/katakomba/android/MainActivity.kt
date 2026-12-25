package org.katakomba.android

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var etat: TextView
    private lateinit var detail: TextView
    private lateinit var bouton: Button
    private lateinit var serveur: TextView
    private lateinit var journal: TextView
    private lateinit var defilement: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.principal)
        etat = findViewById(R.id.etat)
        detail = findViewById(R.id.detail)
        bouton = findViewById(R.id.bouton)
        serveur = findViewById(R.id.serveur)
        journal = findViewById(R.id.journal)
        defilement = findViewById(R.id.defilement)
        bouton.setOnClickListener { basculer() }
        findViewById<Button>(R.id.importer).setOnClickListener { choisir() }
        findViewById<Button>(R.id.permanent).setOnClickListener {
            startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
        }
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
    }

    override fun onStart() {
        super.onStart()
        Etat.ecouteur = ::afficher
        afficher()
    }

    override fun onStop() {
        Etat.ecouteur = null
        super.onStop()
    }

    private fun basculer() {
        if (Etat.phase != Phase.ARRETE) return TunnelService.arreter(this)
        if (Reglages.lire(this) == null) return choisir()
        val accord = VpnService.prepare(this)
        if (accord != null) startActivityForResult(accord, ACCORD)
        else TunnelService.demarrer(this)
    }

    private fun choisir() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        startActivityForResult(i, FICHIER)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(demande: Int, resultat: Int, donnees: Intent?) {
        super.onActivityResult(demande, resultat, donnees)
        if (resultat != RESULT_OK) return
        if (demande == ACCORD) TunnelService.demarrer(this)
        if (demande == FICHIER) donnees?.data?.let { importer(it) }
    }

    private fun importer(uri: android.net.Uri) {
        try {
            val octets = contentResolver.openInputStream(uri)!!.use { f ->
                // Un octet de plus que permis : ConfWg refuse alors le fichier.
                val tampon = ByteArray(ConfWg.TAILLE_MAX + 1)
                var n = 0
                while (n < tampon.size) {
                    val k = f.read(tampon, n, tampon.size - n)
                    if (k < 0) break
                    n += k
                }
                tampon.copyOf(n)
            }
            Reglages.enregistrer(this, String(octets, Charsets.UTF_8))
            if (Etat.phase != Phase.ARRETE) Etat.noter(getString(R.string.au_prochain))
        } catch (e: Exception) {
            val motif = if (e is ConfRefusee) e.motifs.joinToString("\n") else e.toString()
            AlertDialog.Builder(this).setTitle(R.string.refuse).setMessage(motif)
                .setPositiveButton(android.R.string.ok, null).show()
        }
        afficher()
    }

    private fun afficher() {
        val phase = Etat.phase
        etat.setText(
            when (phase) {
                Phase.ARRETE -> R.string.arrete
                Phase.TOR -> R.string.tor
                Phase.POIGNEE -> R.string.poignee
                Phase.CONNECTE -> R.string.connecte
                Phase.MUET -> R.string.muet
                Phase.SANS_RESEAU -> R.string.sans_reseau
            }
        )
        etat.setTextColor(
            getColor(
                when (phase) {
                    Phase.CONNECTE -> R.color.vert
                    Phase.ARRETE -> R.color.texte
                    else -> R.color.orange
                }
            )
        )
        detail.text = when (phase) {
            Phase.ARRETE -> getString(R.string.detail_arrete)
            Phase.TOR -> getString(R.string.detail_tor, Etat.bootstrap)
            Phase.CONNECTE -> getString(
                R.string.detail_connecte,
                Formatter.formatShortFileSize(this, Etat.recus),
                Formatter.formatShortFileSize(this, Etat.emis),
            )
            else -> getString(R.string.detail_bloque)
        }
        bouton.setText(if (phase == Phase.ARRETE) R.string.connecter else R.string.deconnecter)
        val conf = Reglages.lire(this)
        serveur.text = if (conf == null) getString(R.string.aucun_serveur)
        else "${conf.emballage} · ${conf.serveur}"
        val texte = Etat.journal()
        if (journal.text.toString() != texte) {
            journal.text = texte
            defilement.post { defilement.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private companion object {
        const val ACCORD = 1
        const val FICHIER = 2
    }
}
