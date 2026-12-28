package org.katakomba.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.OsConstants
import androidx.annotation.RequiresApi
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 *   applications ──► tun ──► wireguard-go ──UDP──► pont ──► Tor ──► serveur
 *   sans VPN :       tun ──► porte ──TCP──► Tor ──► Internet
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
    private lateinit var porte: ProcessusPorte
    private lateinit var reseaux: ConnectivityManager
    private lateinit var annonces: NotificationManager

    private var serveur: Serveur? = null      // null : arrêté
    private var options = Options()
    private var optionsTor = emptyList<String>()
    private var tun: ParcelFileDescriptor? = null
    private var tunPour: FormeTun? = null     // de quoi `tun` est fait
    private var tunLocal = false
    private var poste = -1                    // tunnel wireguard-go
    private var portPont = 0
    private var portWg = 0
    private var torPret = false
    private var pontPret = false              // à l'écoute de wireguard-go
    private var pontLie = false               // connecté au serveur
    private var porteLancee = false
    private var portePrete = false
    private var numeroPorte = 0
    private var reseau: Network? = null
    private var debutEcoute = 0L
    private var ronde: ScheduledFuture<*>? = null
    private var attenteTor = 1L               // s, avant de relancer Tor
    private var progresTor = 0L               // dernière avancée de son démarrage
    private var patience = PATIENCE
    /** Relais muets, écartés le temps du démarrage : identité, adresses. */
    private val evites = mutableMapOf<String, List<String>>()
    private var recusTor = 0L
    private var muets = 0
    private var dernierSecours = 0L
    /** Début de l'essai en cours, pour passer au serveur de secours. */
    private var essaiDepuis = 0L
    private var dernierCircuit = 0L
    private var circuitAMesurer = false
    private var tirages = 0
    /** Dernière fois connecté, pour prévenir d'une coupure. */
    private var coupeDepuis = 0L
    private var prevenu = false
    /** Un processus arrêté exprès annonce sa fin : on l'ignore. */
    @Volatile private var dernier = 0         // numéro de la dernière demande
    private val poignee = Poignee()
    private val silence = Silence()
    private var horsLigne = false
    private var numeroTor = 0
    private var numeroPont = 0

    override fun onCreate() {
        super.onCreate()
        val natifs = File(applicationInfo.nativeLibraryDir)
        tor = ProcessusTor(natifs, filesDir)
        pont = ProcessusPont(natifs)
        porte = ProcessusPorte(natifs, filesDir)
        reseaux = getSystemService(ConnectivityManager::class.java)
        annonces = getSystemService(NotificationManager::class.java)
        annonces.createNotificationChannel(
            NotificationChannel(CANAL, getString(R.string.canal_tunnel), NotificationManager.IMPORTANCE_LOW)
        )
        annonces.createNotificationChannel(
            NotificationChannel(ALERTES, getString(R.string.canal_alertes), NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Aussi pour « VPN permanent » : Android démarre lui-même le service.
        premierPlan()
        dernier = startId
        val action = intent?.action
        executer {
            try {
                when (action) {
                    ARRETER -> arreter()
                    APPLIQUER -> appliquer()
                    CIRCUIT -> if (serveur != null) { tirages = 0; nouveauCircuit() }
                    RAFRAICHIR -> if (serveur != null) planifier(0)
                    OUBLIER -> oublierTor()
                    else -> demarrer()
                }
            } finally {
                quitter(startId)
            }
        }
        return if (action == ARRETER) START_NOT_STICKY else START_STICKY
    }

    /**
     * Tunnel arrêté : le service se retire, sauf si une demande plus récente
     * l'attend (deux appuis rapprochés).  Sans ce numéro, l'arrêt emportait le
     * tunnel que l'utilisateur venait de redemander.
     */
    private fun quitter(startId: Int) {
        if (serveur == null && stopSelfResult(startId)) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    /** L'utilisateur a retiré l'autorisation, ou lancé un autre VPN. */
    override fun onRevoke() = executer { arreter(); quitter(dernier) }

    override fun onDestroy() {
        // Déjà arrêté : ne pas toucher à ce que partage un service tout neuf.
        executer { if (serveur != null) liberer() }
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
                    // Et la surveillance continue, pour en sortir.
                    if (serveur != null && ronde?.isDone != false) planifier(5)
                }
            }
        } catch (_: RejectedExecutionException) {
            // service déjà détruit
        }
    }

    private fun plusTard(secondes: Long, action: () -> Unit) =
        fil.schedule({ executer(action) }, secondes, TimeUnit.SECONDS)

    private fun passer(p: Phase) {
        if (Etat.vue.value.phase == p) return
        if (Etat.vue.value.phase == Phase.CONNECTE) coupeDepuis = SystemClock.elapsedRealtime()
        Etat.changer {
            it.copy(phase = p, depuis = if (p == Phase.CONNECTE) SystemClock.elapsedRealtime() else 0)
        }
        if (p != Phase.ARRETE) annonces.notify(1, notification())
    }

    // ── Démarrage, changement de serveur ou de réglages ──────────────────────

    private fun demarrer() {
        if (serveur != null) return
        val s = Serveurs.courant()
        if (s == null) {
            Etat.noter("Aucun serveur.")
            return arreter()
        }
        options = Options.courantes.value
        if (!ouvrir(s, secours = false)) {
            Etat.noter("Android refuse le tunnel : autorisation VPN absente.")
            return arreter()
        }
        actif = true
        silence.oublier()
        prevenu = false
        coupeDepuis = 0
        Relance.armer(this)
        Etat.noter("Trafic bloqué jusqu'à la connexion.")
        lireVerrou()
        // D'abord Tor, qui fixe l'état affiché : le tun est déjà ouvert.
        lancerTor()
        ecouterReseaux()
        planifier(5)
    }

    /** Seul le service VPN peut lire ces réglages système. */
    private fun lireVerrou() {
        if (Build.VERSION.SDK_INT >= 29) {
            Etat.changer { it.copy(permanent = isAlwaysOn, verrou = isLockdownEnabled) }
        }
    }

    private fun verrouille() = Build.VERSION.SDK_INT >= 29 && isLockdownEnabled

    /**
     * Met le tun en place pour `s`.  Android remplace mal un tun : il abat
     * l'ancien avant d'avoir posé les routes du nouveau, et tout passe en clair
     * pendant 20 ms (Vpn.establish, sauf « blocage total »).  Le même sert donc
     * d'un serveur à l'autre tant que l'adresse ne change pas, ce qui est le cas
     * entre serveurs d'un même compte.
     */
    private fun ouvrir(s: Serveur, secours: Boolean): Boolean {
        if (memeTun(s)) {
            arreterWireGuard()
        } else {
            if (tun != null) Etat.noter("Autre adresse : le tunnel est rouvert.")
            val ouvert = ouvrirTun(s.forme) ?: return false
            fermerTun()
            tun = ouvert
            tunPour = s.forme
            tunLocal = options.local
        }
        serveur = s
        portPont = 0                      // choisis au lancement du pont
        tirages = 0
        essaiDepuis = SystemClock.elapsedRealtime()
        Etat.changer { it.copy(serveur = s.id, secours = secours, recus = 0, emis = 0, latence = 0) }
        return true
    }

    private fun memeTun(s: Serveur) =
        tun != null && tunLocal == options.local && tunPour == s.forme

    private fun ouvrirTun(c: FormeTun): ParcelFileDescriptor? {
        val b = Builder()
            .setSession(getString(R.string.app))
            .setMtu(c.mtu)
            .addAddress(c.adresse, 32)
            // Pas d'adresse IPv6 : Android bloque alors tout l'IPv6.
            .addDisallowedApplication(packageName)
            .setBlocking(true)
            .setConfigureIntent(ecran())
        // Sans DNS dans le .conf, Android prendrait celui du Wi-Fi.
        val dns = c.dns.ifEmpty { listOf(DNS_DEFAUT) }
        for (d in dns) b.addDnsServer(d)
        if (options.local) {
            for ((ip, prefixe) in Routes.horsLocal()) b.addRoute(ip, prefixe)
            // Souvent en 10.x : il doit rester dans le tunnel.
            for (d in dns) b.addRoute(d, 32)
        } else {
            b.addRoute("0.0.0.0", 0)
        }
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        return b.establish()
    }

    /** Prend en compte le serveur choisi et les réglages, tunnel monté. */
    private fun appliquer() {
        val actuel = serveur ?: return
        val s = Serveurs.courant() ?: return arreter()
        val avant = options
        options = Options.courantes.value
        // Alertes, secours, seuil du circuit : lus au vol, rien à couper.
        val reprise = s.id != actuel.id || avant.local != options.local ||
            avant.maintien != options.maintien || torOptions() != optionsTor
        if (reprise) {
            silence.oublier()
            changer(s, secours = false)
        }
    }

    private fun changer(s: Serveur, secours: Boolean) {
        if (!ouvrir(s, secours)) {
            arreter()
            return quitter(dernier)
        }
        Etat.noter((if (secours) "Serveur de secours : " else "Serveur : ") + s.nom)
        if (torOptions() != optionsTor) {
            arreterPont()
            numeroTor++
            tor.arreter()
            lancerTor()
        } else if (torPret) {
            relier()
        }
    }

    private fun torOptions(): List<String> {
        val geoip = if (options.paysExclus.isEmpty()) null else tor.geoip { assets.open("geoip") }
        return options.torrc(geoip)
    }

    private fun lancerTor() {
        torPret = false
        optionsTor = torOptions()
        val numero = ++numeroTor
        tor.arreter()
        progresTor = SystemClock.elapsedRealtime()
        recusTor = 0
        Etat.changer { it.copy(bootstrap = 0) }
        if (AccesReseau.interdit()) return interdire()
        attendreTor()
        Etat.noter("Démarrage de Tor.")
        try {
            tor.lancer(
                if (evites.isEmpty()) optionsTor else optionsTor + ProcessusTor.eviter(evites.values.flatten()),
                avancement = { n -> executer { if (numero == numeroTor) avancementTor(n) } },
                fin = { code -> executer { if (numero == numeroTor) torMort(code) } },
            )
        } catch (e: java.io.IOException) {
            Etat.noter("Tor ne démarre pas : ${e.message.orEmpty()}")
            torMort(-1)
        }
    }

    /**
     * Un relais d'entrée qui ne répond pas fige le démarrage de Tor 142 s
     * (mesuré), le temps que sa connexion expire.  On le lui fait sauter au bout
     * de 8 s : il prend le suivant de sa propre liste, comme il l'aurait fait,
     * et retrouve celui-ci une fois prêt.  Trois au plus, car sans vrai réseau
     * tous sont muets, et en écarter davantage en ferait tirer de nouveaux :
     * nuisible à l'anonymat.
     *
     * Tor est relancé à chaque fois : en marche, il attend parfois 50 s avant de
     * redemander ce que le relais muet n'a pas envoyé.
     */
    private fun debloquerTor() {
        val maintenant = SystemClock.elapsedRealtime()
        // Arrêté : torMort() a déjà prévu de le relancer.
        if (torPret || horsLigne || !tor.enMarche()) return
        // Réseau lent : l'annuaire arrive, sans que le pourcentage bouge.
        val recus = tor.recus()
        if (recus - recusTor > 2048) progresTor = maintenant
        recusTor = maxOf(recus, recusTor)
        if (maintenant - progresTor < SILENCE) return
        val muets = if (evites.size < 3) tor.relaisMuets().filterKeys { it !in evites } else emptyMap()
        if (muets.isNotEmpty()) {
            evites += muets.entries.take(3 - evites.size).map { it.toPair() }
            Etat.noter("Un relais ne répond pas à Tor : suivant.")
            return lancerTor()
        }
        if (maintenant - progresTor < patience) return
        Etat.noter("Tor n'avance plus (${Etat.vue.value.bootstrap} %) : relancé, avec les mêmes relais.")
        patience = (patience * 2).coerceAtMost(200_000)
        if (evites.size == 3) evites.clear()
        lancerTor()
    }

    private fun attendreTor() = passer(if (horsLigne) Phase.SANS_RESEAU else Phase.TOR)

    /** Autorisation « Network » de GrapheneOS retirée : le trafic reste bloqué,
     *  et l'utilisateur doit savoir pourquoi. */
    private fun interdire() {
        if (Etat.vue.value.phase == Phase.INTERDIT) return
        Etat.noter("Android interdit le réseau à Katakomba : trafic bloqué.")
        passer(Phase.INTERDIT)
        if (options.prevenir && !Etat.regarde) alerter(R.string.alerte_interdit)
    }

    private fun avancementTor(n: Int) {
        if (n > Etat.vue.value.bootstrap) progresTor = SystemClock.elapsedRealtime()
        Etat.changer { it.copy(bootstrap = n) }
        if (n < 100 || torPret) return
        torPret = true
        if (evites.isNotEmpty()) tor.rappelerTous()
        evites.clear()
        attenteTor = 1
        patience = PATIENCE
        Etat.noter("Tor est prêt.")
        relier()
    }

    /** Pont et WireGuard, ou porte, une fois Tor prêt. */
    private fun relier() {
        if (serveur!!.torSeul) lancerPorte() else lancerPont()
        if (Etat.vue.value.phase == Phase.INTERDIT) return planifier(5)
        essaiDepuis = SystemClock.elapsedRealtime()
        passer(Phase.POIGNEE)
        planifier(1)
    }

    private fun torMort(code: Int) {
        Etat.noter("Tor s'est arrêté (code $code), nouvel essai dans $attenteTor s.")
        torPret = false
        attendreTor()
        val numero = numeroTor
        plusTard(attenteTor) { if (numero == numeroTor && serveur != null) lancerTor() }
        attenteTor = (attenteTor * 2).coerceAtMost(60)
    }

    private fun lancerPont() {
        arreterPont()
        if (AccesReseau.interdit()) return interdire()
        val numero = numeroPont
        circuitAMesurer = true
        if (portPont == 0) choisirPorts()
        pont.lancer(
            serveur!!.conf, tor.socks, portPont, portWg,
            // WireGuard seulement une fois le pont à l'écoute : sinon sa première
            // poignée de main se perd, et la suivante ne part que 5 s après.
            pret = {
                executer {
                    if (numero == numeroPont) {
                        pontPret = true
                        if (poste < 0) monterWireGuard()
                    }
                }
            },
            lie = { oui -> executer { if (numero == numeroPont) pontChange(oui) } },
            fin = { code -> executer { if (numero == numeroPont) pontMort(code) } },
        )
    }

    private fun arreterPont() {
        numeroPont++
        pontPret = false
        pontLie = false
        pont.arreter()
    }

    private fun pontChange(lie: Boolean) {
        pontLie = lie
        if (!lie && Etat.vue.value.phase == Phase.CONNECTE) {
            essaiDepuis = SystemClock.elapsedRealtime()
            passer(Phase.POIGNEE)
        }
        planifier(1)
    }

    private fun pontMort(code: Int) {
        Etat.noter("Le pont s'est arrêté (code $code).")
        if (!pontPret) {                  // jamais à l'écoute : port pris
            arreterWireGuard()
            portPont = 0
        }
        pontChange(false)
        val numero = numeroPont
        plusTard(2) { if (numero == numeroPont && serveur != null) lancerPont() }
    }

    private fun monterWireGuard() {
        val reglages = serveur!!.conf.reglagesWg(portPont, portWg, options.maintien)
        // Une copie : wireguard-go ferme la sienne, le tun lui survit.
        poignee.oublier()
        val p = WireGuard.demarrer(tun!!.dup().detachFd(), reglages)
        if (p >= 0) {
            poste = p
            return
        }
        // Presque toujours un port pris entre-temps par une autre application.
        Etat.noter("wireguard-go refuse de démarrer ($p), nouvel essai.")
        portPont = 0
        val numero = numeroPont
        plusTard(1) { if (numero == numeroPont && serveur != null) lancerPont() }
    }

    // ── Tor seul ─────────────────────────────────────────────────────────────

    /** Une seule fois par tun : il survit aux relances de Tor. */
    private fun lancerPorte() {
        if (AccesReseau.interdit()) return interdire()
        if (porteLancee) return
        porteLancee = true
        val numero = ++numeroPorte
        porte.lancer(
            tun!!, tor.socks, if (Build.VERSION.SDK_INT >= 29) ::proprietaire else null,
            pret = { executer { if (numero == numeroPorte) { portePrete = true; planifier(0) } } },
            mesure = { m ->
                executer {
                    if (numero == numeroPorte) {
                        Etat.changer { it.copy(recus = m.recus, emis = m.emis, latence = m.latence) }
                    }
                }
            },
            fin = { code -> executer { if (numero == numeroPorte) porteMorte(code) } },
        )
    }

    /** Uid de l'application qui ouvre « source port destination port » ; -1 si
     *  Android ne le trouve pas. */
    @RequiresApi(29)
    private fun proprietaire(c: List<String>): Int = try {
        fun bout(i: Int) = InetSocketAddress(InetAddress.getByName(c[i]), c[i + 1].toInt())
        reseaux.getConnectionOwnerUid(OsConstants.IPPROTO_TCP, bout(0), bout(2))
    } catch (_: RuntimeException) {
        -1
    }

    private fun arreterPorte() {
        numeroPorte++
        porteLancee = false
        portePrete = false
        porte.arreter()
    }

    private fun porteMorte(code: Int) {
        Etat.noter("La porte vers Tor s'est arrêtée (code $code).")
        porteLancee = false
        portePrete = false
        if (Etat.vue.value.phase == Phase.CONNECTE) passer(Phase.POIGNEE)
        val numero = numeroPorte
        plusTard(1) { if (numero == numeroPorte && serveur?.torSeul == true && torPret) lancerPorte() }
    }

    /** « Connecté » quand Tor dit avoir un circuit ouvert, sans rien envoyer. */
    private fun surveillerPorte(phase: Phase) {
        porte.mesurer()
        if (tor.circuitOuvert()) {
            if (phase != Phase.CONNECTE) Etat.noter("Connecté par Tor seul.")
            muets = 0
            passer(Phase.CONNECTE)
        } else if (phase == Phase.CONNECTE && ++muets >= 2) {
            Etat.noter("Tor n'a plus de circuit.")
            passer(Phase.MUET)
        }
    }

    /** Le tun reste ouvert, sans issue. */
    private fun arreterWireGuard() {
        if (poste >= 0) WireGuard.arreter(poste)
        poste = -1
    }

    private fun fermerTun() {
        arreterWireGuard()
        arreterPont()                     // d'un VPN à Tor seul, il resterait
        arreterPorte()
        tun?.close()
        tun = null
    }

    // ── Surveillance ─────────────────────────────────────────────────────────

    private fun planifier(secondes: Long) {
        ronde?.cancel(false)
        ronde = plusTard(secondes) { surveiller() }
    }

    private fun surveiller() {
        if (serveur == null) return
        if (Etat.regarde) lireVerrou()
        val phase = Etat.vue.value.phase
        if (phase == Phase.INTERDIT) {
            // GrapheneOS nous relance en rendant l'autorisation ; un autre
            // Android peut ne pas le faire.
            if (!AccesReseau.interdit()) {
                annonces.cancel(2)
                lancerTor()
            }
            return planifier(if (Etat.regarde) 2 else 30)
        }
        if (phase == Phase.TOR) debloquerTor()
        if (portePrete && torPret && phase != Phase.SANS_RESEAU) {
            surveillerPorte(phase)
        } else if (poste >= 0 && torPret && phase != Phase.SANS_RESEAU) {
            val m = WireGuard.mesurer(poste)
            Etat.changer { it.copy(recus = m.recus, emis = m.emis) }
            val fraiche = poignee.fraiche(m.poignee, SystemClock.elapsedRealtime())
            // Une session WireGuard survit à la coupure du pont : la poignée
            // de main seule dirait « connecté » alors que rien ne passe.
            if (fraiche && pontLie) {
                if (phase != Phase.CONNECTE) Etat.noter("Tunnel établi.")
                muets = 0
                passer(Phase.CONNECTE)
                if (circuitAMesurer) mesurerCircuit()
            } else if (!fraiche && poignee.faite && ++muets >= 2) {
                // Deux rondes de suite : au réveil du téléphone, la première
                // trouve toujours une poignée de main trop vieille.
                if (phase != Phase.MUET) essaiDepuis = SystemClock.elapsedRealtime()
                passer(Phase.MUET)
                secourir()
            }
            if (Etat.vue.value.phase != Phase.CONNECTE) basculer()
        }
        ecouterSilence()
        prevenir()
        planifier(
            when (Etat.vue.value.phase) {
                Phase.CONNECTE -> if (Etat.regarde) 2 else 30
                Phase.SANS_RESEAU -> 30
                else -> 2
            }
        )
    }

    /** Un serveur de secours, choisi sans l'utilisateur, ne remet pas le compte
     *  à zéro : le message clignoterait d'un serveur muet à l'autre. */
    private fun ecouterSilence() {
        val attendu = serveur?.torSeul == false && torPret && !horsLigne
        if (!attendu) silence.oublier()
        val muet = attendu &&
            silence.dure(Etat.vue.value.phase == Phase.CONNECTE, SystemClock.elapsedRealtime())
        if (muet == Etat.vue.value.sansReponse) return
        if (muet) Etat.noter("Le serveur ne répond pas : abonnement expiré ?")
        Etat.changer { it.copy(sansReponse = muet) }
    }

    /** Nouveau circuit et nouvelle connexion du pont, au plus un par minute. */
    private fun secourir() {
        val maintenant = SystemClock.elapsedRealtime()
        if (dernierSecours != 0L && maintenant - dernierSecours < 60_000) return
        dernierSecours = maintenant
        Etat.noter("Tunnel muet.")
        nouveauCircuit()
    }

    /**
     * Serveur suivant quand celui-ci ne répond pas.  Rouvrir le tun laisse
     * passer quelques paquets : jamais sans l'utilisateur, sauf si le « blocage
     * total » d'Android les retient.
     */
    private fun basculer() {
        if (!options.bascule || SystemClock.elapsedRealtime() - essaiDepuis < BASCULE) return
        val s = Serveurs.suivant(serveur!!) { memeTun(it) || verrouille() } ?: return
        Etat.noter("${serveur!!.nom} ne répond pas.")
        changer(s, secours = s.id != Serveurs.courant()?.id)
    }

    // ── Circuit Tor ──────────────────────────────────────────────────────────

    /** Tor n'accepte qu'un changement de circuit toutes les 10 s. */
    private fun nouveauCircuit() {
        if (!torPret) return
        val attente = dernierCircuit + 10_000 - SystemClock.elapsedRealtime()
        if (dernierCircuit != 0L && attente > 0) {
            val numero = numeroPont
            plusTard(attente / 1000 + 1) { if (numero == numeroPont && serveur != null) nouveauCircuit() }
            return
        }
        dernierCircuit = SystemClock.elapsedRealtime()
        Etat.noter("Nouveau circuit Tor.")
        tor.commander("SIGNAL NEWNYM")
        Etat.changer { it.copy(latence = 0) }
        if (serveur!!.torSeul) return porte.couper()
        lancerPont()
        essaiDepuis = SystemClock.elapsedRealtime()
        if (Etat.vue.value.phase == Phase.CONNECTE) passer(Phase.POIGNEE)
        planifier(1)
    }

    /**
     * Comme sous Linux : une mesure juste après la connexion, et un nouveau
     * tirage si le circuit est trop lent.  Borné : mieux vaut un tunnel lent
     * qu'une boucle de reconnexions.
     */
    private fun mesurerCircuit() {
        circuitAMesurer = false
        val numero = numeroPont
        val s = serveur!!.conf.serveur
        Thread({
            val ms = Circuit.latence(tor.socks, s)
            executer { if (numero == numeroPont && serveur != null) circuitMesure(ms) }
        }, "mesure").start()
    }

    private fun circuitMesure(ms: Int?) {
        if (ms == null) return Etat.noter("Mesure du circuit impossible.")
        Etat.changer { it.copy(latence = ms) }
        val max = options.latenceMax
        if (max == 0 || ms <= max) return Etat.noter("Circuit : $ms ms.")
        if (tirages >= TIRAGES) return Etat.noter("Circuit gardé après $TIRAGES tirages : $ms ms.")
        tirages++
        Etat.noter("Circuit lent : $ms ms, tirage $tirages/$TIRAGES.")
        nouveauCircuit()
    }

    /** Dépannage : Tor repart de zéro, avec de nouveaux relais d'entrée. */
    private fun oublierTor() {
        val marche = serveur != null
        arreterPont()
        numeroTor++
        tor.arreter()
        ProcessusTor.oublier(filesDir)
        Etat.noter("Tor remis à zéro.")
        if (marche) lancerTor() else arreter()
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
        debutEcoute = SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT >= 31) {
            reseaux.registerBestMatchingNetworkCallback(
                demande, surReseau, Handler(Looper.getMainLooper()),
            )
        } else {
            reseaux.requestNetwork(demande, surReseau)
        }
        // Android n'annonce que les réseaux présents : leur absence se déduit.
        val inscription = debutEcoute
        plusTard(2) {
            if (serveur != null && reseau == null && debutEcoute == inscription && !horsLigne) perdreReseau()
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
        if (serveur == null || nouveau == reseau) return
        // Annonce du réseau déjà en place, à l'inscription : Tor vient de partir.
        val premier = reseau == null && !horsLigne && SystemClock.elapsedRealtime() - debutEcoute < 1000
        reseau = nouveau
        if (nouveau == null) return perdreReseau()
        horsLigne = false
        if (premier) return
        Etat.noter("Changement de réseau.")
        silence.oublier()
        tor.commander("SETCONF DisableNetwork=1", "SETCONF DisableNetwork=0")
        tirages = 0
        Etat.changer { it.copy(latence = 0) }
        if (torPret) relier() else if (Etat.vue.value.phase != Phase.INTERDIT) passer(Phase.TOR)
    }

    private fun perdreReseau() {
        horsLigne = true
        if (Etat.vue.value.phase == Phase.INTERDIT) return    // la vraie cause
        Etat.noter("Pas de réseau.")
        arreterPont()                     // relancé au retour
        tor.commander("SETCONF DisableNetwork=1")
        passer(Phase.SANS_RESEAU)
    }

    // ── Arrêt ────────────────────────────────────────────────────────────────

    private fun liberer() {
        ronde?.cancel(false)
        evites.clear()
        patience = PATIENCE
        numeroTor++
        if (serveur != null) {
            lireVerrou()                  // sans tunnel, Android répond toujours non
            try { reseaux.unregisterNetworkCallback(surReseau) } catch (_: IllegalArgumentException) {}
            Etat.noter("Arrêté.")
        }
        serveur = null
        actif = false
        reseau = null
        horsLigne = false
        torPret = false
        tor.arreter()
        fermerTun()
        annonces.cancel(2)
        // Le « blocage total » d'Android, lui, reste : l'accueil le dit.
        Etat.changer { Vue(permanent = it.permanent, verrou = it.verrou) }
    }

    /** Arrêt voulu ; `liberer` seul laisse l'alarme relancer le tunnel.
     *  Le service lui-même se retire dans `quitter`. */
    private fun arreter() {
        Relance.desarmer(this)
        liberer()
    }

    // ── Notifications ────────────────────────────────────────────────────────

    /** « Prévenir en cas de coupure » : après 30 s, puis au retour.  Sans
     *  réseau, le téléphone le montre déjà. */
    private fun prevenir() {
        val phase = Etat.vue.value.phase
        if (phase == Phase.CONNECTE) {
            if (prevenu) alerter(R.string.alerte_retour)
            prevenu = false
        } else if (options.prevenir && !prevenu && coupeDepuis != 0L && phase != Phase.SANS_RESEAU &&
            SystemClock.elapsedRealtime() - coupeDepuis > 30_000
        ) {
            prevenu = true
            alerter(R.string.alerte_coupure)
        }
    }

    private fun alerter(texte: Int) = annonces.notify(
        2, Notification.Builder(this, ALERTES)
            .setSmallIcon(R.drawable.ic_tunnel)
            .setContentTitle(getString(texte))
            .setContentIntent(ecran())
            .setAutoCancel(true)
            .build()
    )

    private fun ecran() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun notification(): Notification {
        val arret = PendingIntent.getService(
            this, 1, Intent(this, TunnelService::class.java).setAction(ARRETER),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_tunnel)
            .setContentTitle(getString(libelle(Etat.vue.value.phase)))
            .setContentText(serveur?.let { s ->
                listOfNotNull(s.pays?.let(Noms::drapeau), s.nom).joinToString(" ")
            })
            .setContentIntent(ecran())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.s_power_settings_new),
                    getString(R.string.deconnecter), arret,
                ).build()
            )
            .build()
    }

    private fun premierPlan() {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(1, notification())
        }
    }

    private fun choisirPorts() {
        portPont = portLibre()
        do { portWg = portLibre() } while (portWg == portPont)
    }

    /** Libre sur toutes les adresses : wireguard-go n'écoute pas que 127.0.0.1. */
    private fun portLibre() = DatagramSocket(0).use { it.localPort }

    companion object {
        /** Faux dans un processus neuf : c'est ce que regarde Relance. */
        @Volatile var actif = false; private set
        private const val ARRETER = "org.katakomba.android.ARRETER"
        private const val APPLIQUER = "org.katakomba.android.APPLIQUER"
        private const val CIRCUIT = "org.katakomba.android.CIRCUIT"
        private const val RAFRAICHIR = "org.katakomba.android.RAFRAICHIR"
        private const val OUBLIER = "org.katakomba.android.OUBLIER"
        private const val CANAL = "tunnel"
        private const val ALERTES = "alertes"
        private const val DNS_DEFAUT = "9.9.9.9"
        private const val BASCULE = 45_000L   // ms sans réponse avant le secours
        private const val TIRAGES = 3
        private const val SILENCE = 8_000L    // ms sans que Tor avance
        private const val PATIENCE = 12_000L  // sans relais muet, avant de le relancer

        private fun envoyer(c: Context, action: String?) {
            c.startForegroundService(Intent(c, TunnelService::class.java).setAction(action))
        }

        fun demarrer(c: Context) = envoyer(c, null)
        fun arreter(c: Context) = envoyer(c, ARRETER)
        /** Sans effet si le tunnel est arrêté : lu au prochain démarrage. */
        fun appliquer(c: Context) { if (actif) envoyer(c, APPLIQUER) }
        /** Change de serveur, ou s'arrête, si c'est lui qui est en service. */
        fun serveurSupprime(c: Context, id: String) { if (Etat.vue.value.serveur == id) appliquer(c) }
        fun nouveauCircuit(c: Context) { if (actif) envoyer(c, CIRCUIT) }
        fun rafraichir(c: Context) { if (actif) envoyer(c, RAFRAICHIR) }
        fun oublierTor(c: Context) {
            if (actif) envoyer(c, OUBLIER) else ProcessusTor.oublier(c.filesDir)
        }

        fun libelle(p: Phase) = when (p) {
            Phase.ARRETE -> R.string.arrete
            Phase.TOR -> R.string.tor
            Phase.POIGNEE -> R.string.poignee
            Phase.CONNECTE -> R.string.connecte
            Phase.MUET -> R.string.muet
            Phase.SANS_RESEAU -> R.string.sans_reseau
            Phase.INTERDIT -> R.string.interdit
        }
    }
}
