package org.katakomba.android

import java.io.File

/** Le pont de Katakomba (Rust), en processus fils, même contrat que sous Linux. */
class ProcessusPont(private val natifs: File) {
    private var processus: Process? = null

    /** `pret` : le pont écoute ; `lie` : sa connexion TCP s'ouvre ou tombe.
     *  Appelés depuis le fil qui le lit. */
    fun lancer(
        conf: ConfWg, socks: File, port: Int, portWg: Int,
        pret: () -> Unit, lie: (Boolean) -> Unit, fin: (Int) -> Unit,
    ) {
        val commande = listOf(File(natifs, "libpontwg.so").path) + conf.optionsPont() + listOf(
            "--socks", "unix:${socks.path}",
            "--ecoute", "127.0.0.1:$port",
            // Seuls les paquets de notre WireGuard : une autre application
            // du téléphone peut écrire sur 127.0.0.1.
            "--wireguard", "$portWg",
        )
        val p = ProcessBuilder(commande).redirectErrorStream(true).start()
        processus = p
        Thread({
            try {
                // « HH:MM:SS message » : le journal remet sa propre heure.
                p.inputStream.bufferedReader().forEachLine { ligne ->
                    val message = ligne.drop(9)
                    // Le chemin de la socket n'apprend rien à personne.
                    Etat.noter("Pont : " + message.replace(" (unix:${socks.path})", ""))
                    // Débuts de ligne garantis par le contrat du pont.
                    if (message.startsWith("Écoute UDP")) pret()
                    if (message.startsWith("Connecté")) lie(true)
                    if (message.startsWith("Connexion perdue")) lie(false)
                }
            } catch (_: java.io.IOException) {
                // flux fermé par arreter()
            }
            fin(p.waitFor())
        }, "pont").start()
    }

    fun arreter() {
        processus?.destroy()
        processus?.waitFor()        // le port doit être libre pour le suivant
        processus = null
    }
}
