package org.katakomba.android

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Energie { ECO, EQUILIBRE, ANONYMAT }

/** Réglages, repris de ceux de Katakomba qui ont un sens sur un téléphone. */
data class Options(
    /** Se connecter au démarrage du téléphone (« autostart »). */
    val demarrage: Boolean = false,
    /** Notification si la connexion tombe, puis à son retour. */
    val prevenir: Boolean = true,
    /** Serveur suivant quand le serveur choisi ne répond pas. */
    val bascule: Boolean = true,
    /** Réseau local joignable hors du tunnel (imprimante, télé…). */
    val local: Boolean = false,
    /** « circuit_max_ms » : au-delà, nouveau tirage de circuit ; 0 : jamais. */
    val latenceMax: Int = 1500,
    val energie: Energie = Energie.EQUILIBRE,
    /** « ExcludeExitNodes » : codes ISO de pays, en minuscules. */
    val paysExclus: Set<String> = emptySet(),
) {
    /** Lignes ajoutées au torrc. */
    fun torrc(geoip: String?): List<String> = buildList {
        when (energie) {
            Energie.ECO -> add("ReducedConnectionPadding 1")
            Energie.EQUILIBRE -> {}
            Energie.ANONYMAT -> add("ConnectionPadding 1")
        }
        val pays = paysExclus.filter { PAYS.matches(it) }.sorted()
        if (pays.isNotEmpty() && geoip != null) {
            add("GeoIPFile $geoip")
            // Tor situe les relais par leur IPv4.  Base IPv6 vide : sinon il
            // cherche un fichier absent et annonce, à tort, ne rien pouvoir exclure.
            add("GeoIPv6File /dev/null")
            add("ExcludeExitNodes " + pays.joinToString(",") { "{$it}" })
        }
    }

    /** Le tunnel doit être réveillé assez souvent pour renouveler ses clés
     *  (toutes les 2 min) avant que la poignée de main passe pour périmée. */
    val maintien get() = if (energie == Energie.ECO) 55 else 25

    companion object {
        private val PAYS = Regex("[a-z]{2}")
        private val _courantes = MutableStateFlow(Options())
        val courantes: StateFlow<Options> = _courantes

        private fun fichier(c: Context) =
            c.getSharedPreferences("options", Context.MODE_PRIVATE)

        fun charger(c: Context) {
            val p = fichier(c)
            val d = Options()
            _courantes.value = Options(
                demarrage = p.getBoolean("demarrage", d.demarrage),
                prevenir = p.getBoolean("prevenir", d.prevenir),
                bascule = p.getBoolean("bascule", d.bascule),
                local = p.getBoolean("local", d.local),
                latenceMax = p.getInt("latence_max", d.latenceMax),
                energie = Energie.entries.getOrElse(p.getInt("energie", d.energie.ordinal)) { d.energie },
                paysExclus = p.getStringSet("pays_exclus", d.paysExclus)!!.toSet(),
            )
        }

        fun changer(c: Context, f: (Options) -> Options) {
            val o = f(_courantes.value)
            _courantes.value = o
            fichier(c).edit()
                .putBoolean("demarrage", o.demarrage)
                .putBoolean("prevenir", o.prevenir)
                .putBoolean("bascule", o.bascule)
                .putBoolean("local", o.local)
                .putInt("latence_max", o.latenceMax)
                .putInt("energie", o.energie.ordinal)
                .putStringSet("pays_exclus", o.paysExclus)
                .apply()
        }
    }
}
