package org.katakomba.android

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process.myPid
import android.system.Os
import java.io.File

/**
 * Tor, en processus fils.  Son proxy et son contrôle sont des sockets Unix
 * dans un dossier privé : sur 127.0.0.1, toute application du téléphone
 * pourrait s'en servir.
 */
class ProcessusTor(private val natifs: File, private val dossier: File) {
    private val donnees = File(dossier, "tor")
    private val controle = File(donnees, "controle")
    private val temoin = File(donnees, "control_auth_cookie")
    val socks = File(donnees, "socks")
    private var processus: Process? = null

    /** `avancement` et `fin` sont appelés depuis le fil qui lit Tor. */
    fun lancer(options: List<String>, avancement: (Int) -> Unit, fin: (Int) -> Unit) {
        donnees.mkdirs()
        Os.chmod(donnees.path, 448)   // 0700, exigé par Tor pour ses sockets
        val torrc = File(donnees, "torrc")
        // KISTLite : l'ordonnanceur KIST interroge le noyau (SIOCOUTQNSD)
        // toutes les 10 ms, ce que SELinux refuse et journalise à chaque fois.
        torrc.writeText(
            """
            DataDirectory ${donnees.path}
            SocksPort unix:${socks.path}
            ControlPort unix:${controle.path}
            CookieAuthentication 1
            CookieAuthFile ${temoin.path}
            ClientOnly 1
            AvoidDiskWrites 1
            Schedulers KISTLite
            Log notice stdout
            __OwningControllerProcess ${myPid()}
            """.trimIndent() + "\n" + options.joinToString("") { "$it\n" }
        )
        val vide = File(donnees, "torrc-defaults").apply { writeText("") }
        val p = ProcessBuilder(
            File(natifs, "libTor.so").path, "-f", torrc.path, "--defaults-torrc", vide.path,
        ).redirectErrorStream(true).apply { environment()["HOME"] = donnees.path }.start()
        processus = p
        Thread({
            try {
                p.inputStream.bufferedReader().forEachLine { ligne ->
                    val n = BOOTSTRAP.find(ligne)?.groupValues?.get(1)?.toInt()
                    if (n != null) avancement(n)
                    else if (("[warn]" in ligne || "[err]" in ligne) && ATTENDU !in ligne) {
                        Etat.noter("Tor : " + ligne.substringAfter("] ").take(200))
                    }
                }
            } catch (_: java.io.IOException) {
                // flux fermé par arreter()
            }
            fin(p.waitFor())
        }, "tor").start()
    }

    /** Envoie des commandes au port de contrôle ; vrai si toutes acceptées. */
    fun commander(vararg commandes: String) = demander(*commandes) != null

    fun circuitOuvert() =
        demander("GETINFO status/circuit-established")?.endsWith("circuit-established=1") == true

    /** Première ligne de la dernière réponse, ou null si une commande échoue. */
    private fun demander(vararg commandes: String): String? = try {
        LocalSocket().use { s ->
            s.connect(LocalSocketAddress(controle.path, LocalSocketAddress.Namespace.FILESYSTEM))
            s.soTimeout = 5000
            val lecteur = s.inputStream.bufferedReader()
            val cle = temoin.readBytes().joinToString("") { "%02X".format(it) }
            var reponse: String? = null
            for (c in listOf("AUTHENTICATE $cle") + commandes) {
                s.outputStream.write("$c\r\n".toByteArray())
                reponse = lecteur.readLine()?.takeIf { it.startsWith("250") } ?: return@use null
            }
            reponse
        }
    } catch (_: java.io.IOException) {
        null
    }

    fun arreter() {
        processus?.finir()          // il verrouille son dossier de données
        processus = null
    }

    /** La base des pays, extraite de l'APK ; null si elle manque. */
    fun geoip(ouvrir: () -> java.io.InputStream): String? = try {
        val f = File(dossier, "geoip-$VERSION_GEOIP")
        if (!f.exists()) {
            val neuf = File(dossier, "geoip.neuf")
            ouvrir().use { e -> neuf.outputStream().use { e.copyTo(it) } }
            neuf.renameTo(f)
            // 10 Mo par version : celle d'avant la mise à jour ne sert plus.
            dossier.listFiles { x -> x.name.startsWith("geoip-") && x != f }?.forEach { it.delete() }
        }
        f.path
    } catch (_: java.io.IOException) {
        null
    }

    companion object {
        /** Oublie relais d'entrée et annuaire ; Tor doit être arrêté. */
        fun oublier(dossier: File) { File(dossier, "tor").deleteRecursively() }

        /** À changer avec TOR_VERSION (outils/natif.sh). */
        private const val VERSION_GEOIP = "16.0.4"
        /** Les serveurs VPN sont joints par IP : aucun nom n'est résolu, ni
         *  hors de Tor ni ailleurs.  Avertissement sans objet. */
        private const val ATTENDU = "is giving Tor only an IP address"
        private val BOOTSTRAP = Regex("""Bootstrapped (\d{1,3})%""")
    }
}
