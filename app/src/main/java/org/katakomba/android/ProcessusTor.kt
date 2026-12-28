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
                        Etat.noter(R.string.j_tor, ligne.substringAfter("] ").take(200))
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

    /** Relais que Tor appelle et qui ne répondent pas : identité et adresses. */
    fun relaisMuets(): Map<String, List<String>> =
        MUET.findAll(lire("GETINFO orconn-status")).map { it.groupValues[1] }.associateWith { id ->
            adresses(lire("GETINFO ns/id/$id"))
        }.filterValues { it.isNotEmpty() }

    /** Fin de l'effet d'[eviter]. */
    fun rappelerTous() = commander("RESETCONF ReachableAddresses")

    /** Octets reçus depuis le lancement ; -1 si Tor ne répond pas. */
    fun recus() = lire("GETINFO traffic/read").substringAfter("traffic/read=", "")
        .lineSequence().first().toLongOrNull() ?: -1

    /** Première ligne de la dernière réponse, ou null si une commande échoue. */
    private fun demander(vararg commandes: String) =
        dialoguer { envoyer -> commandes.map { envoyer(it).takeIf { r -> r.startsWith("250") } ?: return@dialoguer null }.last() }

    /** Réponse entière à une question, vide si elle échoue. */
    private fun lire(question: String) = dialoguer { envoyer ->
        val lignes = mutableListOf(envoyer(question))
        while (lignes.last().getOrNull(3) != ' ' || !lignes.last().take(3).all(Char::isDigit)) lignes += envoyer(null)
        lignes.joinToString("\n")
    }.orEmpty()

    /** `envoyer(null)` lit la ligne suivante sans rien demander. */
    private fun <T> dialoguer(faire: (envoyer: (String?) -> String) -> T?): T? = try {
        LocalSocket().use { s ->
            s.connect(LocalSocketAddress(controle.path, LocalSocketAddress.Namespace.FILESYSTEM))
            s.soTimeout = 5000
            val lecteur = s.inputStream.bufferedReader()
            val cle = temoin.readBytes().joinToString("") { "%02X".format(it) }
            val envoyer = { c: String? ->
                if (c != null) s.outputStream.write("$c\r\n".toByteArray())
                lecteur.readLine() ?: throw java.io.EOFException()
            }
            if (envoyer("AUTHENTICATE $cle").startsWith("250")) faire(envoyer) else null
        }
    } catch (_: java.io.IOException) {
        null
    }

    fun enMarche() = processus?.isAlive == true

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

        /** Option de lancement : sauter ces relais, qui restent dans la liste de Tor. */
        fun eviter(adresses: Collection<String>) =
            "ReachableAddresses " + adresses.joinToString("") { "reject $it:*, " } + "accept *:*"

        /** IPv4 et IPv6 : l'une écartée, Tor rappelle le même relais par l'autre.
         *  « r nom identité empreinte jour heure IPv4 port port », « a [IPv6]:port » */
        fun adresses(relais: String) = relais.lines().mapNotNull { l ->
            when {
                l.startsWith("r ") -> l.split(" ").getOrNull(6)
                l.startsWith("a [") -> l.substring(2, l.indexOf(']') + 1)
                else -> null
            }
        }

        /** À changer avec TOR_VERSION (outils/natif.sh). */
        private const val VERSION_GEOIP = "16.0.4"
        /** Les serveurs VPN sont joints par IP : aucun nom n'est résolu, ni
         *  hors de Tor ni ailleurs.  Avertissement sans objet. */
        private const val ATTENDU = "is giving Tor only an IP address"
        private val MUET = Regex("""\$([0-9A-F]{40})\S* LAUNCHED""")
        private val BOOTSTRAP = Regex("""Bootstrapped (\d{1,3})%""")
    }
}
