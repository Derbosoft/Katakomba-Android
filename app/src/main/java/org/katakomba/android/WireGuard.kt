package org.katakomba.android

/** wireguard-go, compilé avec la traduction d'adresses (dossier `wg/`). */
object WireGuard {
    init { System.loadLibrary("wg-go") }

    data class Mesure(val poignee: Long, val recus: Long, val emis: Long)

    /** wireguard-go devient propriétaire de `tun`.  Négatif en cas d'échec. */
    fun demarrer(tun: Int, conf: ConfWg, reglages: String) = allumer(tun, reglages, conf.regles())

    fun arreter() = eteindre()

    fun mesurer(): Mesure = lire().let { Mesure(it[0], it[1], it[2]) }

    private external fun allumer(tun: Int, reglages: String, regles: String): Int
    private external fun eteindre()
    private external fun lire(): LongArray
}
