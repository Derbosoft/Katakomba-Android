package org.katakomba.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 *   applications ──► tun ──► wireguard-go ──UDP──► pont ──► Tor ──► serveur
 *
 * Le tun est ouvert en premier et fermé en dernier, et seulement à la demande
 * de l'utilisateur : tant que Tor ou WireGuard n'est pas prêt, le trafic y
 * entre et s'y perd, rien ne sort en clair.  Seule cette application (donc Tor
 * et le pont, ses fils) passe à côté du tunnel.
 *
 * Tout changement d'état passe par un fil unique : jamais deux à la fois.
 */
class TunnelService : VpnService() {
    private val fil = Executors.newSingleThreadScheduledExecutor()
    private lateinit var tor: ProcessusTor
    private lateinit var pont: ProcessusPont
    private lateinit var reseaux: ConnectivityManager

    private var conf: ConfWg? = null          // null : arrêté
    private var tun: ParcelFileDescriptor? = null
    private var poste = -1                    // tunnel wireguard-go
    private var portPont = 0
    private var portWg = 0
    private var torPret = false
    private var pontLie = false
    private var reseau: Network? = null
    private var debutEcoute = 0L
    private var ronde: ScheduledFuture<*>? = null
    private var attenteTor = 1L               // s, avant de relancer Tor
    private var muets = 0
    private var dernierSecours = 0L
    /** Un processus arrêté exprès annonce sa fin : on l'ignore. */
    private var numeroTor = 0
    private var numeroPont = 0

    override fun onCreate() {
        super.onCreate()
        val natifs = File(applicationInfo.nativeLibraryDir)
        tor = ProcessusTor(natifs, filesDir)
        pont = ProcessusPont(natifs)
        reseaux = getSystemService(ConnectivityManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Aussi pour « VPN permanent » : Android démarre lui-même le service.
        premierPlan()
        if (intent?.action == ARRETER) {
            executer { arreter() }
            return START_NOT_STICKY
        }
        executer { demarrer() }
        return START_STICKY
    }

    /** L'utilisateur a retiré l'autorisation, ou lancé un autre VPN. */
    override fun onRevoke() = executer { arreter() }

    override fun onDestroy() {
        executer { liberer() }
        fil.shutdown()
        super.onDestroy()
    }

    private fun executer(action: () -> Unit) {
        try {
            fil.execute {
                try {
                    action()
                } catch (e: Exception) {
                    // Le tun reste ouvert : une erreur bloque, elle ne découvre pas.
                    Etat.noter("Erreur : ${e.javaClass.simpleName} ${e.message.orEmpty()}")
                }
            }
        } catch (_: RejectedExecutionException) {
            // service déjà détruit
        }
    }

    // ── Démarrage ────────────────────────────────────────────────────────────

    private fun demarrer() {
        if (conf != null) return
        val c = Reglages.lire(this)
        if (c == null) {
            Etat.noter("Aucune configuration.")
            return arreter()
        }
        val ouvert = ouvrirTun(c)
        if (ouvert == null) {
            Etat.noter("Android refuse le tunnel : autorisation VPN absente.")
            return arreter()
        }
        tun = ouvert
        conf = c
        actif = true
        Relance.armer(this)
        Etat.noter("Trafic bloqué jusqu'à la connexion.")
        portPont = portLibre()
        do { portWg = portLibre() } while (portWg == portPont)
        ecouterReseaux()
        lancerTor()
    }

    private fun ouvrirTun(c: ConfWg): ParcelFileDescriptor? {
        val b = Builder()
            .setSession(getString(R.string.app))
            .setMtu(c.mtu)
            .addAddress(c.adresse, 32)
            .addRoute("0.0.0.0", 0)
            // Pas d'adresse IPv6 : Android bloque alors tout l'IPv6.
            .addDisallowedApplication(packageName)
            .setBlocking(true)
            .setConfigureIntent(ecran())
        // Sans DNS dans le .conf, Android prendrait celui du Wi-Fi.
        for (d in c.dns.ifEmpty { listOf(DNS_DEFAUT) }) b.addDnsServer(d)
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        return b.establish()
    }

    private fun lancerTor() {
        torPret = false
        val numero = ++numeroTor
        Etat.tor(0)
        Etat.passer(Phase.TOR)
        Etat.noter("Démarrage de Tor.")
        tor.lancer(
            avancement = { n -> executer { if (numero == numeroTor) avancementTor(n) } },
            fin = { code -> executer { if (numero == numeroTor) torMort(code) } },
        )
    }

    private fun avancementTor(n: Int) {
        Etat.tor(n)
        if (n < 100 || torPret) return
        torPret = true
        attenteTor = 1
        Etat.noter("Tor est prêt.")
        lancerPont()
        if (poste < 0) monterWireGuard()
        Etat.passer(Phase.POIGNEE)
        planifier(1)
    }

    private fun torMort(code: Int) {
        Etat.noter("Tor s'est arrêté (code $code), nouvel essai dans $attenteTor s.")
        torPret = false
        Etat.passer(Phase.TOR)
        val numero = numeroTor
        fil.schedule(
            { executer { if (numero == numeroTor && conf != null) lancerTor() } },
            attenteTor, TimeUnit.SECONDS,
        )
        attenteTor = (attenteTor * 2).coerceAtMost(60)
    }

    private fun lancerPont() {
        val numero = ++numeroPont
        pont.arreter()
        pontLie = false
        pont.lancer(
            conf!!, tor.socks, portPont, portWg,
            lie = { oui -> executer { if (numero == numeroPont) pontChange(oui) } },
            fin = { code -> executer { if (numero == numeroPont) pontMort(code) } },
        )
    }

    private fun pontChange(lie: Boolean) {
        pontLie = lie
        if (!lie && Etat.phase == Phase.CONNECTE) Etat.passer(Phase.POIGNEE)
        planifier(1)
    }

    private fun pontMort(code: Int) {
        Etat.noter("Le pont s'est arrêté (code $code).")
        pontChange(false)
        val numero = numeroPont
        fil.schedule(
            { executer { if (numero == numeroPont && conf != null) lancerPont() } },
            2, TimeUnit.SECONDS,
        )
    }

    private fun monterWireGuard() {
        val c = conf!!
        val p = WireGuard.demarrer(tun!!.detachFd(), c.reglagesWg(portPont, portWg))
        tun = null
        check(p >= 0) { "wireguard-go refuse de démarrer ($p)" }
        poste = p
    }

    // ── Surveillance ─────────────────────────────────────────────────────────

    private fun planifier(secondes: Long) {
        ronde?.cancel(false)
        ronde = fil.schedule({ executer { surveiller() } }, secondes, TimeUnit.SECONDS)
    }

    /** WireGuard renouvelle ses clés toutes les 2 min et les refuse après 3 :
     *  passé 200 s sans poignée de main, plus rien ne passe. */
    private fun surveiller() {
        if (conf == null || poste < 0) return
        val m = WireGuard.mesurer(poste)
        Etat.octets(m.recus, m.emis)
        val age = System.currentTimeMillis() / 1000 - m.poignee
        val fraiche = age < POIGNEE_PERIMEE
        if (torPret && Etat.phase != Phase.SANS_RESEAU) {
            // Une session WireGuard survit à la coupure du pont : la poignée
            // de main seule dirait « connecté » alors que rien ne passe.
            if (fraiche && pontLie) {
                if (Etat.phase != Phase.CONNECTE) Etat.noter("Tunnel établi.")
                muets = 0
                Etat.passer(Phase.CONNECTE)
            } else if (!fraiche && m.poignee > 0 && ++muets >= 2) {
                // Deux rondes de suite : au réveil du téléphone, la première
                // trouve toujours une poignée de main trop vieille.
                Etat.passer(Phase.MUET)
                secourir()
            }
        }
        planifier(if (Etat.phase == Phase.CONNECTE) 30 else 2)
    }

    /** Nouveau circuit et nouvelle connexion du pont, au plus un par minute. */
    private fun secourir() {
        val maintenant = System.nanoTime()
        if (dernierSecours != 0L && maintenant - dernierSecours < 60_000_000_000) return
        dernierSecours = maintenant
        Etat.noter("Tunnel muet : nouveau circuit Tor.")
        tor.commander("SIGNAL NEWNYM")
        lancerPont()
    }

    // ── Changements de réseau (Wi-Fi ↔ mobile) ───────────────────────────────

    /**
     * Le meilleur réseau hors VPN.  Surtout pas le réseau « par défaut » : pour
     * l'application propriétaire du VPN, Android répond que c'est son propre
     * tunnel, qui ne change jamais.
     */
    private fun ecouterReseaux() {
        val demande = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        debutEcoute = System.nanoTime()
        if (Build.VERSION.SDK_INT >= 31) {
            reseaux.registerBestMatchingNetworkCallback(
                demande, surReseau, Handler(Looper.getMainLooper()),
            )
        } else {
            reseaux.requestNetwork(demande, surReseau)
        }
    }

    private val surReseau = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = executer { reseauChange(network) }
        override fun onLost(network: Network) = executer { if (network == reseau) reseauChange(null) }
    }

    /**
     * Tor ne remarque un changement de réseau qu'à l'expiration de ses
     * connexions, après des minutes.  On lui fait donc fermer et rouvrir les
     * siennes ; sans réseau, il ne tente plus rien, ce qui épargne la batterie.
     */
    private fun reseauChange(nouveau: Network?) {
        if (conf == null || nouveau == reseau) return
        // Annonce du réseau déjà en place, à l'inscription : Tor vient de partir.
        val premier = reseau == null && System.nanoTime() - debutEcoute < 1_000_000_000
        reseau = nouveau
        if (nouveau == null) {
            Etat.noter("Plus de réseau.")
            numeroPont++                  // arrêt voulu ; relancé au retour
            pontLie = false
            pont.arreter()
            tor.commander("SETCONF DisableNetwork=1")
            Etat.passer(Phase.SANS_RESEAU)
            return
        }
        if (premier) return
        Etat.noter("Changement de réseau.")
        tor.commander("SETCONF DisableNetwork=1", "SETCONF DisableNetwork=0")
        if (torPret) {
            lancerPont()                  // sans l'attente entre deux essais
            Etat.passer(Phase.POIGNEE)
            planifier(2)
        } else {
            Etat.passer(Phase.TOR)
        }
    }

    // ── Arrêt ────────────────────────────────────────────────────────────────

    private fun liberer() {
        ronde?.cancel(false)
        numeroTor++
        numeroPont++
        if (conf != null) {
            try { reseaux.unregisterNetworkCallback(surReseau) } catch (_: IllegalArgumentException) {}
            Etat.noter("Arrêté.")
        }
        conf = null
        actif = false
        reseau = null
        torPret = false
        pontLie = false
        pont.arreter()
        tor.arreter()
        if (poste >= 0) WireGuard.arreter(poste)
        poste = -1
        tun?.close()
        tun = null
        Etat.octets(0, 0)
        Etat.passer(Phase.ARRETE)
    }

    /** Arrêt voulu ; `liberer` seul laisse l'alarme relancer le tunnel. */
    private fun arreter() {
        Relance.desarmer(this)
        liberer()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ── Divers ───────────────────────────────────────────────────────────────

    private fun portLibre() =
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun ecran() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun premierPlan() {
        val canal = NotificationChannel(
            CANAL, getString(R.string.app), NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(canal)
        val n = Notification.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_tunnel)
            .setContentTitle(getString(R.string.app))
            .setContentText(getString(R.string.notification))
            .setContentIntent(ecran())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(1, n)
        }
    }

    companion object {
        /** Faux dans un processus neuf : c'est ce que regarde Relance. */
        @Volatile var actif = false; private set
        const val ARRETER = "org.katakomba.android.ARRETER"
        private const val CANAL = "tunnel"
        private const val DNS_DEFAUT = "9.9.9.9"
        private const val POIGNEE_PERIMEE = 200L

        fun demarrer(c: Context) {
            c.startForegroundService(Intent(c, TunnelService::class.java))
        }

        fun arreter(c: Context) {
            c.startService(Intent(c, TunnelService::class.java).setAction(ARRETER))
        }
    }
}
