package org.katakomba.android

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Une ligne du journal. */
class Ligne(val heure: String, val message: Message)

enum class Phase { ARRETE, TOR, POIGNEE, CONNECTE, MUET, SANS_RESEAU, INTERDIT }

/** Tout ce que montrent l'écran, la tuile et la notification. */
data class Vue(
    val phase: Phase = Phase.ARRETE,
    /** Démarrage de Tor, en %. */
    val bootstrap: Int = 0,
    val recus: Long = 0,
    val emis: Long = 0,
    /** SystemClock.elapsedRealtime() de la connexion. */
    val depuis: Long = 0,
    /** Médiane mesurée sur le circuit, en ms ; 0 : pas encore. */
    val latence: Int = 0,
    val serveur: String? = null,
    /** Vrai sur un autre serveur que celui choisi. */
    val secours: Boolean = false,
    /** Le serveur VPN se tait depuis trop longtemps. */
    val sansReponse: Boolean = false,
    /** Réglages système « VPN permanent » et « Bloquer sans VPN ». */
    val permanent: Boolean = false,
    val verrou: Boolean = false,
)

/** Écrit par le service, lu par l'interface. */
object Etat {
    private val _vue = MutableStateFlow(Vue())
    val vue: StateFlow<Vue> = _vue
    private val _journal = MutableStateFlow(emptyList<Ligne>())
    val journal: StateFlow<List<Ligne>> = _journal

    /** L'écran est-il visible ?  Le service mesure alors plus souvent. */
    @Volatile var regarde = false

    fun changer(f: (Vue) -> Vue) = _vue.update(f)

    /** Aucune clé n'y passe : le service n'écrit que des événements, et le
     *  pont neutralise ce qui vient du réseau. */
    fun noter(message: Message) {
        val heure = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        _journal.update { (it + Ligne(heure, message)).takeLast(200) }
    }

    fun noter(id: Int, vararg details: Any) = noter(Message(id, *details))
}
