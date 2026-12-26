//! Les noms ne sont résolus nulle part ici : chaque nom demandé reçoit une
//! adresse factice, et c'est le nom que Tor reçoit à la connexion.  Le relais
//! de sortie le résout.  Rien ne sort en clair, les .onion marchent partout, et
//! la réponse est immédiate.

use std::collections::HashMap;

/// 198.18.0.0/15 : réservé aux bancs d'essai, jamais une vraie destination.
pub const PLAGE: u32 = 0xC612_0000;
const TAILLE: u32 = 1 << 17;
/// Serveur DNS annoncé à Android : 198.18.0.1.
pub const SERVEUR: u32 = PLAGE + 1;
/// Courte : si le programme redémarre, les adresses déjà données ne valent plus
/// rien.  Redemander ne coûte rien, la réponse vient du téléphone même.
const DUREE: u32 = 5;

pub const A: u16 = 1;
pub const AAAA: u16 = 28;
pub const SVCB: u16 = 64;
pub const HTTPS: u16 = 65;
pub const PANNE: u8 = 2;
pub const REFUSE: u8 = 5;
pub const INCONNU: u8 = 3;

pub fn factice(ip: u32) -> bool {
    ip & !(TAILLE - 1) == PLAGE
}

#[derive(Debug, PartialEq)]
pub struct Question {
    pub nom: String,
    pub genre: u16,
    /// Fin de la question dans le message.
    fin: usize,
    /// Plus grande réponse acceptée en UDP.
    pub place: usize,
}

/// Une requête ordinaire à une seule question, ou None.
pub fn lire(m: &[u8]) -> Option<Question> {
    if m.len() < 12 || m[2] & 0xF8 != 0 || m[4..6] != [0, 1] {
        return None;
    }
    let mut nom = String::new();
    let mut i = 12;
    loop {
        let n = *m.get(i)? as usize;
        i += 1;
        if n == 0 {
            break;
        }
        // Au-delà de 63 : un renvoi, qui n'a rien à faire dans une question.
        if n > 63 {
            return None;
        }
        let mot = m.get(i..i + n)?;
        i += n;
        if !mot.iter().all(|c| c.is_ascii_alphanumeric() || b"-_".contains(c)) {
            return None;
        }
        if !nom.is_empty() {
            nom.push('.');
        }
        nom.extend(mot.iter().map(|c| c.to_ascii_lowercase() as char));
    }
    let suite = m.get(i..i + 4)?;
    if nom.len() > 253 || suite[2..] != [0, 1] {
        return None;
    }
    let genre = u16::from_be_bytes([suite[0], suite[1]]);
    let fin = i + 4;
    // EDNS : enregistrement OPT, de nom vide, qui donne la place disponible.
    let place = match m.get(fin..fin + 5) {
        Some([0, 0, 41, h, b]) if m[6..10] == [0; 4] => {
            (u16::from_be_bytes([*h, *b]) as usize).clamp(512, 4096)
        }
        _ => 512,
    };
    Some(Question { nom, genre, fin, place })
}

/// Réponse à `m` : code, et adresse IPv4 s'il y en a une.
pub fn repondre(m: &[u8], q: &Question, code: u8, ip: Option<u32>) -> Vec<u8> {
    let mut r = m[..q.fin].to_vec();
    r[2] = 0x80 | (m[2] & 1); // réponse, « récursion voulue » recopié
    r[3] = 0x80 | code; // récursion disponible
    r[6..12].fill(0);
    if let Some(ip) = ip {
        r[7] = 1;
        r.extend([0xC0, 12, 0, 1, 0, 1]); // même nom, A, IN
        r.extend(DUREE.to_be_bytes());
        r.extend([0, 4]);
        r.extend(ip.to_be_bytes());
    }
    r
}

/// Trop longue pour l'UDP : réponse vide marquée « tronquée », que
/// l'application redemande en TCP.
pub fn tronquer(m: &[u8], q: &Question) -> Vec<u8> {
    let mut r = repondre(m, q, 0, None);
    r[2] |= 2;
    r
}

/// Noms ↔ adresses factices.
pub struct Table {
    noms: HashMap<u32, String>,
    adresses: HashMap<String, u32>,
    prochain: u32,
}

impl Table {
    /// `hasard` : point de départ.  Une application qui garde une adresse d'une
    /// exécution précédente ne doit pas tomber sur le nom d'un autre.
    pub fn new(hasard: u32) -> Self {
        Table { noms: HashMap::new(), adresses: HashMap::new(), prochain: hasard % TAILLE }
    }

    pub fn adresse(&mut self, nom: &str) -> u32 {
        if let Some(&ip) = self.adresses.get(nom) {
            return ip;
        }
        // Ni le début (réseau, serveur DNS) ni la fin (diffusion).
        self.prochain = (self.prochain + 1) % TAILLE;
        if self.prochain < 16 || self.prochain == TAILLE - 1 {
            self.prochain = 16;
        }
        let ip = PLAGE + self.prochain;
        if let Some(ancien) = self.noms.insert(ip, nom.to_string()) {
            self.adresses.remove(&ancien);
        }
        self.adresses.insert(nom.to_string(), ip);
        ip
    }

    pub fn nom(&self, ip: u32) -> Option<&str> {
        self.noms.get(&ip).map(String::as_str)
    }
}

#[cfg(test)]
pub mod essais {
    use super::*;

    pub fn requete(nom: &str, genre: u16) -> Vec<u8> {
        let mut m = vec![0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0];
        for mot in nom.split('.').filter(|m| !m.is_empty()) {
            m.push(mot.len() as u8);
            m.extend(mot.as_bytes());
        }
        m.push(0);
        m.extend(genre.to_be_bytes());
        m.extend([0, 1]);
        m
    }

    #[test]
    fn question_et_reponse() {
        let m = requete("WWW.Exemple.net", A);
        let q = lire(&m).unwrap();
        assert_eq!((q.nom.as_str(), q.genre, q.place), ("www.exemple.net", A, 512));
        let r = repondre(&m, &q, 0, Some(0xC612_0102));
        assert_eq!(r[..4], [0x12, 0x34, 0x81, 0x80]);
        assert_eq!(r[4..12], [0, 1, 0, 1, 0, 0, 0, 0]);
        assert_eq!(r[r.len() - 4..], [198, 18, 1, 2]);
        assert_eq!(r.len(), m.len() + 16);
        assert_eq!(repondre(&m, &q, INCONNU, None)[3], 0x83);
        assert_eq!(tronquer(&m, &q)[2] & 2, 2);
    }

    #[test]
    fn edns_donne_la_place() {
        let mut m = requete("a.net", 16);
        m[11] = 1;
        m.extend([0, 0, 41, 0x10, 0, 0, 0, 0, 0, 0, 0]);
        assert_eq!(lire(&m).unwrap().place, 4096);
        // L'enregistrement EDNS ne doit pas rester dans la réponse.
        let q = lire(&m).unwrap();
        assert_eq!(repondre(&m, &q, 0, None).len(), requete("a.net", 16).len());
    }

    #[test]
    fn refusees() {
        assert!(lire(&[]).is_none());
        assert!(lire(&requete("a b.net", A)).is_none());
        assert!(lire(&requete(&vec!["a".repeat(63); 5].join("."), A)).is_none());
        let mut renvoi = requete("a", A);
        renvoi[12] = 0xC0;
        assert!(lire(&renvoi).is_none());
        let mut reponse = requete("a", A);
        reponse[2] |= 0x80;
        assert!(lire(&reponse).is_none());
    }

    #[test]
    fn hasard_ne_panique_pas() {
        let mut x = 7u64;
        let base = requete("un.exemple.net", A);
        for tour in 0..200_000 {
            let mut m = base.clone();
            for _ in 0..1 + tour % 4 {
                x = x.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
                let i = (x >> 33) as usize % m.len();
                m[i] = (x >> 50) as u8;
            }
            m.truncate((x >> 40) as usize % (m.len() + 1) + tour % 2 * 100);
            if let Some(q) = lire(&m) {
                assert!(repondre(&m, &q, 0, Some(1)).len() > 12);
            }
        }
    }

    #[test]
    fn table_stable_puis_recyclee() {
        let mut t = Table::new(TAILLE - 3);
        let a = t.adresse("a.net");
        assert_eq!(t.adresse("a.net"), a);
        assert_eq!(t.nom(a), Some("a.net"));
        for i in 0..TAILLE {
            let ip = t.adresse(&format!("n{i}.net"));
            assert!(factice(ip) && ip != SERVEUR && ip != PLAGE);
        }
        // « a.net » a été évincé : son adresse désigne un autre nom, et lui
        // en reçoit une nouvelle.
        assert_ne!(t.nom(a), Some("a.net"));
        let b = t.adresse("a.net");
        assert_eq!(t.nom(b), Some("a.net"));
        assert!(t.noms.len() < TAILLE as usize && t.noms.len() == t.adresses.len());
    }
}
