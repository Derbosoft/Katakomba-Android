package org.katakomba.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Le journal se lit en entier dans chaque langue. */
class MessageTest {
    private fun textes(dossier: String): (Int) -> String {
        val noms = R.string::class.java.fields.associate { it.name to it.getInt(null) }
        val l = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$dossier/strings.xml")).getElementsByTagName("string")
        val t = (0 until l.length).associate { i ->
            l.item(i).run { noms[attributes.getNamedItem("name").nodeValue] to textContent.replace("\\'", "'") }
        }
        return { t[it] ?: t.getValue(null) }
    }

    private val anglais = textes("values")
    private val francais: (Int) -> String =
        textes("values-fr").let { fr -> { id -> if (id == R.string.j_brut) anglais(id) else fr(id) } }

    @Test fun phrasesDuPont() {
        for ((phrase, en) in listOf(
            "Écoute UDP sur 127.0.0.1:51871." to "Listening for UDP on 127.0.0.1:51871.",
            "Connexion : Proton 192.0.2.1:443 (TLS, SNI a.example), via Tor…" to
                "Connecting: Proton 192.0.2.1:443 (TLS, SNI a.example), via Tor…",
            "Connexion : IVPN 192.0.2.1:80 (VMess sur TCP) → 192.0.2.2:53, via accès direct…" to
                "Connecting: IVPN 192.0.2.1:80 (VMess over TCP) → 192.0.2.2:53, via direct access…",
            "Connecté (TLSv1.3)." to "Connected (TLSv1.3).",
            "Échec : SOCKS : échec de la connexion (code 4)" to "Failed: SOCKS: connection failed (code 4)",
            "Connexion perdue : TLS : connexion fermée par le serveur" to
                "Connection lost: TLS: connection closed by the server",
            // Ce que cite le pont passe tel quel, même s'il ressemble à un format.
            "Échec : le serveur V2Ray refuse : HTTP/1.1 500 %s %1\$s" to
                "Failed: the V2Ray server refuses: HTTP/1.1 500 %s %1\$s",
            "Phrase d'un pont à venir 100 %" to "Phrase d'un pont à venir 100 %",
        )) {
            assertEquals(en, Message.traduire(phrase).texte(anglais))
            assertEquals(phrase, Message.traduire(phrase).texte(francais))
        }
    }

    /** Une phrase ajoutée au pont ou à la porte sans sa traduction échoue ici. */
    @Test fun aucunePhraseOubliee() {
        val appel = Regex("""\b(?:erreur|Erreur|ecrire|Error::new|eprintln!)\((?:ErrorKind::\w+,)?\s*(?:&?format!\(\s*)?"((?:[^"\\]|\\.)*)"""")
        val phrases = listOf("../katakomba/pont/src", "../porte/src").flatMap { d ->
            File(d).listFiles { f -> f.extension == "rs" && f.name != "essais.rs" }!!.flatMap { f ->
                appel.findAll(f.readText().substringBefore("#[cfg(test)]\nmod essais").substringBefore("#[cfg(test)]\npub mod essais"))
                    .map { it.groupValues[1].replace(Regex("""\{[^}]*\}"""), "7") }
            }
        }.filter { !it.startsWith("usage") && "pont-wg: erreur" !in it }.toSet()
        assertTrue("$phrases", phrases.size > 25)
        assertEquals(emptyList<String>(), phrases.filter { Message.traduire(it).id == R.string.j_brut })
    }

    @Test fun chaqueLangueEstComplete() {
        for (c in R.string::class.java.fields.filter { it.name.startsWith("j_") || it.name.startsWith("p_") }) {
            val id = c.getInt(null)
            val (en, fr) = anglais(id) to francais(id)
            val details = Regex("""%\d\${'$'}[sd]""")
            assertEquals(c.name, details.findAll(en).map { it.value }.toList().sorted(), details.findAll(fr).map { it.value }.toList().sorted())
            assertFalse("${c.name} : $en", en.any { it in 'À'..'ÿ' })
        }
    }
}
