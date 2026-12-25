package org.katakomba.android

import android.content.Context
import java.io.File

/** Le seul serveur du prototype, dans le dossier privé de l'application. */
object Reglages {
    private fun fichier(c: Context) = File(c.filesDir, "tunnel.conf")

    fun enregistrer(c: Context, texte: String): ConfWg {
        val conf = ConfWg.lire(texte)           // refusé avant toute écriture
        val neuf = File(c.filesDir, "tunnel.conf.neuf")
        neuf.writeText(texte)
        check(neuf.renameTo(fichier(c))) { "écriture impossible" }
        return conf
    }

    fun lire(c: Context): ConfWg? = try {
        ConfWg.lire(fichier(c).readText())
    } catch (_: java.io.IOException) {
        null
    } catch (_: ConfRefusee) {
        null
    }
}
