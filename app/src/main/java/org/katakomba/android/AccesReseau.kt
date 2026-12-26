package org.katakomba.android

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants

/**
 * GrapheneOS permet de retirer le réseau à une application, dès son
 * installation.  Il ne le lui dit pas : checkSelfPermission(INTERNET) répond
 * toujours « accordée » et le réseau paraît seulement absent.  Seul un vrai
 * essai le montre.  Rien n'est émis : la socket est refermée aussitôt.
 *
 * Au retrait comme au retour de l'autorisation, l'application est tuée.
 */
object AccesReseau {
    fun interdit(): Boolean = try {
        Os.close(Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, 0))
        false
    } catch (e: ErrnoException) {
        refus(e.errno)
    }

    /** Un manque de descripteurs ou de mémoire n'est pas une interdiction. */
    private fun refus(errno: Int) = errno == OsConstants.EPERM || errno == OsConstants.EACCES
}
