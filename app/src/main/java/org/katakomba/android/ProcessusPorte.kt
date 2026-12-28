package org.katakomba.android

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException

/**
 * Tor seul, sans VPN : le programme (Rust, `porte/`) qui confie à Tor chaque
 * connexion TCP du tun.  Processus à part : s'il tombe, le tun reste ouvert
 * chez nous et le trafic reste bloqué.
 */
class ProcessusPorte(private val natifs: File, private val dossier: File) {
    private var processus: Process? = null

    /** Reçus, émis (octets), et temps médian d'ouverture d'une connexion, en ms. */
    data class Mesure(val recus: Long, val emis: Long, val latence: Int)

    /**
     * `application` : numéro (uid) de l'application qui ouvre cette connexion,
     * ou null si Android ne sait pas le dire ; Tor donne un circuit à chacune.
     * Tout est appelé depuis le fil qui lit le programme.
     */
    fun lancer(
        tun: ParcelFileDescriptor, socks: File, application: ((List<String>) -> Int)?,
        pret: () -> Unit, mesure: (Mesure) -> Unit, fin: (Int) -> Unit,
    ) {
        val passage = File(dossier, "porte")
        val p = ProcessBuilder(
            listOf(
                File(natifs, "libportetor.so").path, "--socks", socks.path, "--tun", passage.path,
            ) + if (application != null) listOf("--applications") else emptyList()
        ).redirectErrorStream(true).start()
        processus = p
        Thread({
            try {
                p.inputStream.bufferedReader().forEachLine { ligne ->
                    val mots = ligne.split(' ')
                    when (mots[0]) {
                        "attend" -> donner(tun, passage)
                        "pret" -> pret()
                        "uid" -> dire(p, "uid ${mots[1]} ${application?.invoke(mots.drop(2)) ?: -1}")
                        "etat" -> mesure(Mesure(mots[1].toLong(), mots[2].toLong(), mots[3].toInt()))
                        else -> Etat.noter(R.string.j_porte, Message.traduire(ligne.take(200)))
                    }
                }
            } catch (_: IOException) {
                // flux fermé par arreter()
            }
            fin(p.waitFor())
        }, "porte").start()
    }

    /** Un processus fils n'hérite d'aucun fichier : le tun passe par une socket. */
    private fun donner(tun: ParcelFileDescriptor, passage: File) = LocalSocket().use { s ->
        s.connect(LocalSocketAddress(passage.path, LocalSocketAddress.Namespace.FILESYSTEM))
        s.setFileDescriptorsForSend(arrayOf(tun.fileDescriptor))
        s.outputStream.write(1)
    }

    /** Écrit par deux fils : le service et celui qui lit. */
    private fun dire(p: Process, ligne: String) = synchronized(p) {
        try {
            p.outputStream.run { write("$ligne\n".toByteArray()); flush() }
        } catch (_: IOException) {
            // le programme vient de s'arrêter : `fin` le dira
        }
    }

    /** La réponse arrive par `mesure`. */
    fun mesurer() { processus?.let { dire(it, "etat") } }

    /** Ferme toutes les connexions : rien ne reste sur l'ancien circuit. */
    fun couper() { processus?.let { dire(it, "couper") } }

    fun arreter() {
        processus?.finir()          // il tient une copie du tun
        processus = null
    }
}
