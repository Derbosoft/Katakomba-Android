package org.katakomba.android

import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Phase { ARRETE, TOR, POIGNEE, CONNECTE, MUET, SANS_RESEAU }

/** Ce que montre l'écran.  Écrit par le service, lu par l'activité. */
object Etat {
    @Volatile var phase = Phase.ARRETE; private set
    @Volatile var bootstrap = 0; private set
    @Volatile var recus = 0L; private set
    @Volatile var emis = 0L; private set
    @Volatile var ecouteur: (() -> Unit)? = null

    private val journal = ArrayDeque<String>()
    private val principal = Handler(Looper.getMainLooper())

    fun passer(p: Phase) { if (p != phase) { phase = p; prevenir() } }
    fun tor(n: Int) { bootstrap = n; prevenir() }
    fun octets(r: Long, e: Long) { recus = r; emis = e; prevenir() }

    /** Aucune clé n'y passe : le service n'écrit que des événements, et le
     *  pont neutralise ce qui vient du réseau. */
    fun noter(message: String) {
        val heure = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        synchronized(journal) {
            journal.addLast("$heure $message")
            while (journal.size > 200) journal.removeFirst()
        }
        prevenir()
    }

    fun journal(): String = synchronized(journal) { journal.joinToString("\n") }

    private fun prevenir() { principal.post { ecouteur?.invoke() } }
}
