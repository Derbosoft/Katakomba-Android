package org.katakomba.android

/** Tout l'IPv4 moins les réseaux privés, pour laisser le réseau local joignable. */
object Routes {
    /** RFC 1918 et adresses automatiques. */
    val LOCAUX = listOf("10.0.0.0" to 8, "172.16.0.0" to 12, "192.168.0.0" to 16, "169.254.0.0" to 16)

    fun entier(ip: String) = ip.split('.').fold(0L) { n, o -> n shl 8 or o.toLong() }
    private fun texte(n: Long) = listOf(24, 16, 8, 0).joinToString(".") { "${n shr it and 255}" }

    fun horsLocal(): List<Pair<String, Int>> {
        val locaux = LOCAUX.map { (ip, p) -> entier(ip) to p }
        fun couper(debut: Long, prefixe: Int): List<Pair<Long, Int>> {
            val fin = debut + (1L shl (32 - prefixe))
            val touche = locaux.filter { (d, p) -> d < fin && debut < d + (1L shl (32 - p)) }
            if (touche.isEmpty()) return listOf(debut to prefixe)
            if (touche.any { (_, p) -> p <= prefixe }) return emptyList()   // tout entier local
            return couper(debut, prefixe + 1) + couper(debut + (1L shl (31 - prefixe)), prefixe + 1)
        }
        return couper(0, 0).map { (d, p) -> texte(d) to p }
    }
}
