package org.katakomba.android

import java.util.Locale

/** Nom et pays d'un serveur, devinés sans rien demander au réseau. */
object Noms {
    private const val MAX = 40
    private val ISO = Locale.getISOCountries().toSet()
    /** Proton écrit le nom du serveur dans [Peer] : « # CH#10 », « # NL-FREE#12 ». */
    private val PROTON = Regex("""^#\s*([A-Z]{2}(?:-[A-Z]+)*#\d+)\s*$""")

    fun nettoyer(nom: String) =
        nom.filter { !it.isISOControl() }.trim().take(MAX)

    fun fournisseur(conf: ConfWg) = when {
        ".onion" in conf.serveur -> "Onion"
        conf.emballage == "ivpn" -> "IVPN"
        else -> conf.emballage.replaceFirstChar { it.uppercase() }
    }

    /** Nom du fichier, sinon celui écrit dans le .conf, sinon le fournisseur. */
    fun proposer(conf: ConfWg, texte: String, fichier: String?): String {
        val interne = texte.lineSequence().firstNotNullOfOrNull { PROTON.find(it.trim())?.groupValues?.get(1) }
        val externe = fichier?.let { nettoyer(it.removeSuffix(".conf")) }.orEmpty()
        return interne ?: externe.ifEmpty { fournisseur(conf) }
    }

    /** « nl-ams-wg-001 », « wg-CH-12 », « NL#5 » → code du pays.  Dans une
     *  phrase (« serveur de la maison »), seules les majuscules comptent. */
    fun pays(nom: String): String? =
        nom.split(Regex("[^A-Za-z]+")).firstNotNullOfOrNull { mot ->
            val code = if (mot.equals("uk", ignoreCase = true)) "GB" else mot.uppercase()
            code.takeIf { mot.length == 2 && it in ISO && (' ' !in nom.trim() || mot == mot.uppercase()) }
        }

    /** Le drapeau, fait de deux lettres « indicateur régional ». */
    fun drapeau(code: String): String =
        code.uppercase().map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")
}
