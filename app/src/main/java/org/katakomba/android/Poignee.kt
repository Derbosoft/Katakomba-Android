package org.katakomba.android

/**
 * Âge de la dernière poignée de main WireGuard.  wireguard-go la date avec
 * l'horloge du téléphone, qui saute (réglage, réseau mobile, réveil) : une
 * avance d'une heure ferait passer un bon tunnel pour mort, un recul un tunnel
 * mort pour bon.  Seul compte donc le moment où cette date a changé, relevé
 * avec une horloge qui ne saute pas.
 */
class Poignee {
    private var date = 0L
    private var vueA = 0L

    /** Un nouveau WireGuard repart de zéro. */
    fun oublier() { date = 0; vueA = 0 }

    /** Il y en a eu au moins une. */
    val faite get() = date > 0

    /** `lue` : la date donnée par wireguard-go ; `maintenant` : elapsedRealtime. */
    fun fraiche(lue: Long, maintenant: Long): Boolean {
        if (lue != date) { date = lue; vueA = maintenant }
        return date > 0 && maintenant - vueA < PERIMEE
    }

    companion object {
        /** WireGuard renouvelle ses clés toutes les 2 min et les refuse après
         *  3 : passé 200 s, plus rien ne passe. */
        const val PERIMEE = 200_000L
    }
}
