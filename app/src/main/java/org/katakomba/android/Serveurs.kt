package org.katakomba.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Serveur(val id: String, val nom: String, val texte: String) {
    val conf: ConfWg by lazy { ConfWg.lire(texte) }
    val pays: String? get() = Noms.pays(nom)
    /** Tor seul, sans VPN : `conf` n'a alors pas de sens. */
    val torSeul get() = id == Serveurs.TOR
    val forme get() = if (torSeul) FORME_TOR else conf.forme

    private companion object {
        /** MTU et DNS : ceux de `porte/` (porte.rs, dns.rs).  Adresse prise à
         *  l'écart des réseaux domestiques courants. */
        val FORME_TOR = FormeTun("10.111.222.1", listOf("198.18.0.1"), 8500)
    }
}

/**
 * Les serveurs importés, dans l'ordre de priorité.  Le fichier contient des
 * clés WireGuard : il est chiffré par une clé du coffre d'Android (Keystore),
 * qui ne quitte pas le téléphone.
 */
object Serveurs {
    const val TOR = "tor"
    val torSeul = Serveur(TOR, "Tor", "")

    private const val COFFRE = "AndroidKeyStore"
    private const val ALIAS = "serveurs"
    private const val CHIFFRE = "AES/GCM/NoPadding"

    private val _liste = MutableStateFlow(emptyList<Serveur>())
    val liste: StateFlow<List<Serveur>> = _liste
    private val _choisi = MutableStateFlow<String?>(null)
    val choisi: StateFlow<String?> = _choisi

    fun courant(): Serveur? = choix(_liste.value, _choisi.value)

    /** Tor seul ne vient jamais de lui-même : sans serveur et sans ce choix,
     *  rien.  Perdre son VPN ne doit pas changer en silence ce que voient les
     *  sites. */
    fun choix(liste: List<Serveur>, choisi: String?): Serveur? =
        if (choisi == TOR) torSeul else liste.find { it.id == choisi } ?: liste.firstOrNull()

    /** Le premier serveur qui convient après `s`, en boucle, ou null. */
    fun suivant(s: Serveur, convient: (Serveur) -> Boolean): Serveur? {
        val l = _liste.value
        val i = l.indexOfFirst { it.id == s.id }
        return (l.drop(i + 1) + l.take(maxOf(i, 0))).firstOrNull(convient)
    }

    private fun fichier(c: Context) = File(c.filesDir, "serveurs.bin")

    fun charger(c: Context) {
        val f = fichier(c)
        if (f.exists()) {
            try {
                val o = JSONObject(String(dechiffrer(f.readBytes()), Charsets.UTF_8))
                val a = o.getJSONArray("serveurs")
                _liste.value = List(a.length()) { i ->
                    a.getJSONObject(i).run { Serveur(getString("id"), getString("nom"), getString("texte")) }
                }.filter { s -> try { s.conf; true } catch (_: ConfRefusee) { false } }
                _choisi.value = o.optString("choisi").ifEmpty { null }
            } catch (e: Exception) {
                // Coffre réinitialisé, fichier abîmé : mis de côté, pas écrasé.
                f.renameTo(File(c.filesDir, "serveurs.illisible"))
                Etat.noter("Serveurs illisibles (${e.javaClass.simpleName}) : à importer de nouveau.")
            }
        }
        // Version 0.1 : un seul serveur, en clair.
        val ancien = File(c.filesDir, "tunnel.conf")
        if (ancien.exists()) {
            try { ajouter(c, ancien.readText(), null) } catch (_: ConfRefusee) {}
            ancien.delete()
        }
    }

    /** Ajoute un serveur ; le même (clé et adresse) n'est pas ajouté deux
     *  fois.  Lève ConfRefusee si le texte n'est pas acceptable. */
    @Synchronized
    fun ajouter(c: Context, texte: String, nom: String?): Serveur {
        val conf = ConfWg.lire(texte)
        _liste.value.find { it.conf.clePrivee == conf.clePrivee && it.conf.serveur == conf.serveur }
            ?.let { return it }
        val base = Noms.proposer(conf, texte, nom)
        val pris = _liste.value.map { it.nom }
        val libre = if (base !in pris) base else (2..999).map { "$base ($it)" }.first { it !in pris }
        val s = Serveur(UUID.randomUUID().toString(), libre, texte)
        ecrire(c, _liste.value + s, if (_liste.value.isEmpty()) s.id else _choisi.value)
        return s
    }

    @Synchronized
    fun choisir(c: Context, id: String) = ecrire(c, _liste.value, id)

    @Synchronized
    fun renommer(c: Context, id: String, nom: String) {
        val propre = Noms.nettoyer(nom).ifEmpty { return }
        ecrire(c, _liste.value.map { if (it.id == id) Serveur(id, propre, it.texte) else it }, _choisi.value)
    }

    @Synchronized
    fun supprimer(c: Context, id: String) {
        val reste = _liste.value.filter { it.id != id }
        ecrire(c, reste, if (_choisi.value == id) reste.firstOrNull()?.id else _choisi.value)
    }

    @Synchronized
    fun monter(c: Context, id: String) {
        val l = _liste.value.toMutableList()
        val i = l.indexOfFirst { it.id == id }
        if (i > 0) { l.add(i - 1, l.removeAt(i)); ecrire(c, l, _choisi.value) }
    }

    private fun ecrire(c: Context, liste: List<Serveur>, choisi: String?) {
        val a = JSONArray()
        for (s in liste) a.put(JSONObject().put("id", s.id).put("nom", s.nom).put("texte", s.texte))
        val o = JSONObject().put("serveurs", a).put("choisi", choisi ?: "")
        val neuf = File(c.filesDir, "serveurs.neuf")
        FileOutputStream(neuf).use { f ->
            f.write(chiffrer(o.toString().toByteArray()))
            f.fd.sync()
        }
        check(neuf.renameTo(fichier(c))) { "écriture impossible" }
        _liste.value = liste
        _choisi.value = choisi
    }

    private fun cle(): SecretKey {
        val coffre = KeyStore.getInstance(COFFRE).apply { load(null) }
        (coffre.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, COFFRE).apply {
            init(
                KeyGenParameterSpec.Builder(
                    ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build()
            )
        }.generateKey()
    }

    private fun chiffrer(clair: ByteArray): ByteArray {
        val c = Cipher.getInstance(CHIFFRE).apply { init(Cipher.ENCRYPT_MODE, cle()) }
        return c.iv + c.doFinal(clair)               // 12 octets d'IV, puis le chiffré
    }

    private fun dechiffrer(o: ByteArray): ByteArray {
        val c = Cipher.getInstance(CHIFFRE)
        c.init(Cipher.DECRYPT_MODE, cle(), GCMParameterSpec(128, o, 0, 12))
        return c.doFinal(o, 12, o.size - 12)
    }
}
