package org.katakomba.android

import com.wireguard.android.backend.GoBackend

/**
 * wireguard-go, par ses fonctions natives.  GoBackend ne les expose qu'à
 * travers son propre VpnService, qui ouvre le tunnel trop tard pour nous : le
 * nôtre doit bloquer le trafic avant même le démarrage de Tor.
 */
object WireGuard {
    private fun methode(nom: String, vararg types: Class<*>) =
        GoBackend::class.java.getDeclaredMethod(nom, *types).apply { isAccessible = true }

    private val entier = Int::class.javaPrimitiveType!!
    private val allumer = methode("wgTurnOn", String::class.java, entier, String::class.java)
    private val eteindre = methode("wgTurnOff", entier)
    private val lire = methode("wgGetConfig", entier)

    init { System.loadLibrary("wg-go") }

    data class Mesure(val poignee: Long, val recus: Long, val emis: Long)

    /** wireguard-go devient propriétaire de `tun`.  Négatif en cas d'échec. */
    fun demarrer(tun: Int, reglages: String) =
        allumer.invoke(null, "katakomba", tun, reglages) as Int

    fun arreter(poste: Int) { eteindre.invoke(null, poste) }

    fun mesurer(poste: Int): Mesure {
        // Le texte rendu contient la clé privée : il ne sort pas d'ici.
        val texte = lire.invoke(null, poste) as String? ?: ""
        fun champ(nom: String) = texte.lineSequence()
            .firstOrNull { it.startsWith("$nom=") }?.substringAfter('=')?.toLongOrNull() ?: 0
        return Mesure(champ("last_handshake_time_sec"), champ("rx_bytes"), champ("tx_bytes"))
    }
}
