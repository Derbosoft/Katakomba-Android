package org.katakomba.android

import android.content.res.Resources

/** Un message du journal, écrit dans la langue de l'écran au moment de l'afficher. */
class Message(val id: Int, vararg val details: Any) {
    /** `lire` donne le texte d'un identifiant ; un détail peut être un message. */
    fun texte(lire: (Int) -> String): String =
        lire(id).format(*details.map { if (it is Message) it.texte(lire) else it }.toTypedArray())

    fun texte(r: Resources) = texte(r::getString)

    companion object {
        /**
         * Le pont est celui de Linux, inchangé : il écrit en français.  Ses
         * phrases sont reconnues ici ; une phrase inconnue reste telle quelle.
         * PiecesTest vérifie que toutes celles de ses sources y sont.
         */
        private val PHRASES = listOf(
            """Écoute UDP sur (.+)\.""" to R.string.p_ecoute,
            """Écoute impossible sur (\S+) : (.+)""" to R.string.p_ecoute_impossible,
            """Connexion : (.+), via (.+)…""" to R.string.p_connexion,
            """Connecté \((.+)\)\.""" to R.string.p_connecte,
            """Connexion perdue : (.+)""" to R.string.p_perdue,
            """Échec : (.+)""" to R.string.p_echec,
            """Arrêt : (.+)""" to R.string.p_arret,
            """TLS : (.+)""" to R.string.p_tls,
            """OpenSSL : (.+)""" to R.string.p_openssl,
            """(.+) \(VMess sur TCP\) → (.+)""" to R.string.p_vmess,
            "accès direct" to R.string.p_direct,
            "délai dépassé, pas de réponse" to R.string.p_delai,
            "connexion fermée par le serveur" to R.string.p_fermee,
            "adresse sans port : (.+)" to R.string.p_sans_port,
            "adresse invalide : (.+)" to R.string.p_adresse,
            "(.+) : aucune adresse" to R.string.p_aucune_adresse,
            "proxy SOCKS : adresse IP attendue : (.+)" to R.string.p_socks_ip,
            "le proxy SOCKS refuse la connexion sans mot de passe" to R.string.p_socks_refus,
            "nom d'hôte invalide pour SOCKS : (.+)" to R.string.p_socks_nom,
            """SOCKS : échec de la connexion \(code (\d+)\)""" to R.string.p_socks_echec,
            """paquet de (\d+) octets : hors format""" to R.string.p_paquet,
            "fin de la session VMess" to R.string.p_vmess_fin,
            "trame vide" to R.string.p_trame_vide,
            "type de trame inconnu : (.+)" to R.string.p_trame_inconnue,
            """réponse VMess indéchiffrable \(.+\)""" to R.string.p_vmess_illisible,
            "réponse VMess inattendue" to R.string.p_vmess_inattendue,
            "en-tête HTTP du serveur trop long" to R.string.p_entete,
            "le serveur V2Ray refuse : (.*)" to R.string.p_v2ray,
            // La porte (porte/).
            "le service est parti" to R.string.p_service,
            "tun fermé" to R.string.p_tun_ferme,
            "tun non reçu" to R.string.p_tun_absent,
            "chemin trop long" to R.string.p_chemin,
        ).map { (phrase, id) -> Regex(phrase) to id }

        /** Une phrase du pont ou de la porte. */
        fun traduire(phrase: String): Message {
            for ((forme, id) in PHRASES) {
                val r = forme.matchEntire(phrase) ?: continue
                return Message(id, *r.groupValues.drop(1).map(::traduire).toTypedArray())
            }
            return Message(R.string.j_brut, phrase)
        }
    }
}
