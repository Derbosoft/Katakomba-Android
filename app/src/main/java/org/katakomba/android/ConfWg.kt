package org.katakomba.android

import java.math.BigInteger
import java.net.InetAddress
import java.util.Base64
import org.katakomba.android.Motif.Quoi

/** Pourquoi un .conf est refusé ; `precision` : un numéro de ligne ou un nom de
 *  champ, jamais une valeur du fichier. */
data class Motif(val quoi: Quoi, val precision: String = "") {
    enum class Quoi(val texte: Int) {
        VOLUMINEUX(R.string.m_volumineux), SECTION(R.string.m_section), LIGNE(R.string.m_ligne),
        UN_PAIR(R.string.m_un_pair), ABSENT(R.string.m_absent), CLE(R.string.m_cle),
        ADRESSE(R.string.m_adresse), SANS_IPV4(R.string.m_sans_ipv4), ENDPOINT(R.string.m_endpoint),
        EMBALLAGE(R.string.m_emballage), IP_PORT(R.string.m_ip_port), IVPN(R.string.m_ivpn),
        ONION(R.string.m_onion), PAS_DE_QR(R.string.pas_de_qr),
    }
}

/** Un .conf refusé, avec chaque motif. */
class ConfRefusee(val motifs: List<Motif>) : Exception(motifs.joinToString()) {
    constructor(quoi: Motif.Quoi) : this(listOf(Motif(quoi)))
}

/**
 * Le tun, le même pour tous les serveurs et pour Tor seul : il n'est jamais
 * remplacé.  `wg/traduction` met à la place l'adresse et le DNS du fournisseur.
 * DNS : celui de `porte/` (dns.rs).  Adresse prise à l'écart des réseaux
 * domestiques courants.  MTU : celui de presque tous les serveurs ; plus grand,
 * Android ouvre moins vite sa fenêtre de réception (1 Mo : 0,2 s de plus).
 */
object Tun {
    const val ADRESSE = "10.111.222.1"
    const val DNS = "198.18.0.1"
    const val MTU = ConfWg.MTU_DEFAUT
}

/**
 * Un fichier .conf WireGuard, contrôlé.  Mêmes règles que `analyser_wg` de
 * Katakomba (validation.py), avec un ajout : l'Endpoint peut être une adresse
 * .onion, que Tor résout lui-même.  Aucun nom n'est jamais résolu hors de Tor.
 */
data class ConfWg(
    val clePrivee: String,
    val clePublique: String,
    val clePartagee: String?,
    val adresse: String,
    val dns: List<String>,
    val mtu: Int,
    val emballage: String,
    /** « hôte:port » TCP que joint le pont, à travers Tor. */
    val serveur: String,
    val cible: String?,
    val uuid: String?,
) {
    /** Jamais les clés, même par accident dans un journal. */
    override fun toString() = "ConfWg($emballage, $serveur)"

    /** Du tun vers ce fournisseur (wg/traduction). */
    fun regles() = "${Tun.ADRESSE} ${Tun.DNS} $adresse ${dns.firstOrNull() ?: DNS_DEFAUT} $mtu"

    /** Options du pont (voir katakomba/pont/src/main.rs). */
    fun optionsPont(): List<String> = buildList {
        add("--emballage"); add(emballage)
        add("--serveur"); add(serveur)
        if (emballage == "ivpn") {
            add("--cible"); add(cible!!)
            add("--uuid"); add(uuid!!)
        }
    }

    /** Réglages de wireguard-go : le pair est joint par le pont local. */
    fun reglagesWg(portPont: Int, portWg: Int, maintien: Int = 25): String = buildString {
        append("private_key=${hexa(clePrivee)}\n")
        append("listen_port=$portWg\n")
        append("replace_peers=true\n")
        append("public_key=${hexa(clePublique)}\n")
        clePartagee?.let { append("preshared_key=${hexa(it)}\n") }
        append("endpoint=127.0.0.1:$portPont\n")
        append("persistent_keepalive_interval=$maintien\n")
        append("allowed_ip=0.0.0.0/0\n")
    }

    companion object {
        const val TAILLE_MAX = 20_000
        const val MTU_DEFAUT = 1320
        private const val DNS_DEFAUT = "9.9.9.9"
        private val MTU = 1280..1420
        private val EMBALLAGES = listOf("proton", "ivpn", "mullvad")
        private val SCRIPTS = setOf("preup", "postup", "predown", "postdown")
        private val COMMENTAIRE =
            Regex("""#\s*katakomba-([a-z]+)\s*=\s*(\S*)\s*$""", RegexOption.IGNORE_CASE)
        private val UUID =
            Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val IPV4 = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")
        private val IPV6 = Regex("[0-9a-fA-F:.]+")
        private val ONION = Regex("""[a-z2-7]{56}\.onion""")
        /** fc00:bbbb:bbbb:bb01::/64, réseau interne de Mullvad. */
        private val MULLVAD_IPV6 = BigInteger("fc00bbbbbbbbbb01", 16)

        fun lire(texte: String): ConfWg {
            if (texte.length > TAILLE_MAX) {
                throw ConfRefusee(Quoi.VOLUMINEUX)
            }
            val refus = mutableListOf<Motif>()
            val vu = mutableMapOf<Pair<String, String>, String>()
            val commentaires = mutableMapOf<String, String>()
            var section = ""
            var pairs = 0
            for ((i, ligne) in texte.replace("\r", "").split("\n").withIndex()) {
                var brute = ligne.trim().removePrefix("\uFEFF")
                val c = COMMENTAIRE.matchEntire(brute)
                if (c != null) {
                    commentaires[c.groupValues[1].lowercase()] = c.groupValues[2]
                    continue
                }
                brute = brute.substringBefore('#').trim()
                if (brute.isEmpty()) continue
                if (brute.startsWith("[") && brute.endsWith("]")) {
                    section = brute.substring(1, brute.length - 1).trim().lowercase()
                    if (section == "peer") pairs++
                    else if (section != "interface") refus += Motif(Quoi.SECTION, "${i + 1}")
                    continue
                }
                val nom = brute.substringBefore('=').trim().lowercase()
                if ('=' !in brute || section !in setOf("interface", "peer")) {
                    refus += Motif(Quoi.LIGNE, "${i + 1}")
                    continue
                }
                if (nom in SCRIPTS) continue   // scripts de wg-quick : jamais exécutés
                val valeur = brute.substringAfter('=').trim()
                // WireGuard accepte plusieurs lignes Address ou DNS : elles
                // s'ajoutent.  Pour le reste, la dernière l'emporte.
                val avant = vu[section to nom].takeIf { nom == "address" || nom == "dns" }
                vu[section to nom] = if (avant == null) valeur else "$avant,$valeur"
            }
            if (pairs != 1) refus += Motif(Quoi.UN_PAIR)

            fun cle(section: String, champ: String, requise: Boolean): String? {
                val v = vu[section to champ.lowercase()]
                if (v == null) {
                    if (requise) refus += Motif(Quoi.ABSENT, champ)
                } else if (!cleValide(v)) {
                    refus += Motif(Quoi.CLE, champ)
                }
                return v
            }
            val clePrivee = cle("interface", "PrivateKey", true)
            val clePublique = cle("peer", "PublicKey", true)
            val clePartagee = cle("peer", "PresharedKey", false)

            var adresse: String? = null
            var mullvad = false
            val adresses = vu["interface" to "address"]
            if (adresses == null) refus += Motif(Quoi.ABSENT, "Address")
            for (morceau in adresses.orEmpty().split(",").map { it.trim() }) {
                if (morceau.isEmpty()) continue
                val ip = ip(morceau.substringBefore('/'))
                if (ip == null) {
                    refus += Motif(Quoi.ADRESSE)
                    break
                }
                if (ip.address.size == 4) {
                    if (adresse == null) adresse = ip.hostAddress
                } else if (BigInteger(1, ip.address.copyOf(8)) == MULLVAD_IPV6) {
                    mullvad = true
                }
            }
            if (adresse == null && adresses != null && Motif(Quoi.ADRESSE) !in refus) {
                refus += Motif(Quoi.SANS_IPV4)
            }

            val dns = mutableListOf<String>()
            for (morceau in vu["interface" to "dns"].orEmpty().split(",")) {
                val ip = ip(morceau.trim()) ?: continue   // domaine de recherche
                if (ip.address.size == 4) dns += ip.hostAddress!!
                if (ip.hostAddress == "10.64.0.1") mullvad = true
            }
            // Un MTU hors bornes est ignoré, comme sur le bureau.
            val mtu = vu["interface" to "mtu"]?.toIntOrNull()?.takeIf { it in MTU } ?: MTU_DEFAUT

            val endpoint = vu["peer" to "endpoint"]
            val hotePort = endpoint?.let { hotePort(it, onion = true) }
            if (endpoint == null) refus += Motif(Quoi.ABSENT, "Endpoint")
            else if (hotePort == null) {
                refus += Motif(Quoi.ENDPOINT)
            }

            val emballage =
                (commentaires["emballage"] ?: if (mullvad) "mullvad" else "proton").lowercase()
            if (emballage !in EMBALLAGES) {
                refus += Motif(Quoi.EMBALLAGE, EMBALLAGES.joinToString())
            }
            fun commentaire(nom: String): String? = commentaires[nom.lowercase()]?.let {
                val hp = hotePort(it, onion = false)
                if (hp == null) refus += Motif(Quoi.IP_PORT, "Katakomba-$nom")
                hp?.let { (h, p) -> assembler(h, p) }
            }
            var serveur = commentaire("Serveur")
            val cible = commentaire("Cible")
            val uuid = commentaires["uuid"]?.lowercase()
            if (emballage == "ivpn") {
                if (serveur == null || cible == null) {
                    refus += Motif(Quoi.IVPN, "Katakomba-Serveur, Katakomba-Cible")
                }
                if (uuid == null || !UUID.matches(uuid)) {
                    refus += Motif(Quoi.IVPN, "Katakomba-UUID")
                }
            } else if (serveur == null && hotePort != null) {
                // Proton (Stealth) et Mullvad (udp-over-tcp) : TCP 443.
                serveur = assembler(hotePort.first, 443)
            }
            if (hotePort != null && ONION.matches(hotePort.first) && emballage != "mullvad") {
                refus += Motif(Quoi.ONION)
            }
            if (refus.isNotEmpty()) throw ConfRefusee(refus)
            return ConfWg(
                clePrivee!!, clePublique!!, clePartagee, adresse!!, dns, mtu,
                emballage, serveur!!, cible, uuid,
            )
        }

        private fun octets(cle: String): ByteArray? =
            try { Base64.getDecoder().decode(cle) } catch (_: IllegalArgumentException) { null }

        private fun cleValide(cle: String) = cle.length == 44 && octets(cle)?.size == 32

        private fun hexa(cle: String) = octets(cle)!!.joinToString("") { "%02x".format(it) }

        /** Une adresse IP littérale, jamais un nom : rien n'est résolu. */
        fun ip(texte: String): InetAddress? {
            val v4 = IPV4.matchEntire(texte)
            if (v4 != null) {
                val o = v4.groupValues.drop(1).map { it.toInt() }
                if (o.any { it > 255 }) return null
                return InetAddress.getByAddress(ByteArray(4) { o[it].toByte() })
            }
            if (':' !in texte || !IPV6.matches(texte)) return null
            return try { InetAddress.getByName(texte) } catch (_: Exception) { null }
        }

        private fun hotePort(texte: String, onion: Boolean): Pair<String, Int>? {
            val port = texte.substringAfterLast(':', "").toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            val brut = texte.substringBeforeLast(':')
            val crochets = brut.startsWith("[") && brut.endsWith("]")
            val hote = brut.removeSurrounding("[", "]")
            if (onion && ONION.matches(hote.lowercase())) return hote.lowercase() to port
            val ip = ip(hote) ?: return null
            if (crochets != (ip.address.size == 16)) return null
            return hote to port
        }

        private fun assembler(hote: String, port: Int) =
            if (':' in hote) "[$hote]:$port" else "$hote:$port"
    }
}
