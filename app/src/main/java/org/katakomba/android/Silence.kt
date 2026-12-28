package org.katakomba.android

/**
 * Depuis quand le serveur se tait, alors que Tor marche.  Un abonnement expiré
 * ne se voit pas autrement : le fournisseur ignore la clé, sans rien répondre.
 */
class Silence {
    private var debut = -1L

    fun oublier() { debut = -1 }

    /** `maintenant` : elapsedRealtime.  Vrai quand l'attente devient anormale. */
    fun dure(repond: Boolean, maintenant: Long): Boolean {
        if (repond) debut = -1 else if (debut < 0) debut = maintenant
        return debut >= 0 && maintenant - debut >= ANORMAL
    }

    companion object {
        /** Un serveur valide répond en 5 s environ, à travers Tor. */
        const val ANORMAL = 30_000L
    }
}
