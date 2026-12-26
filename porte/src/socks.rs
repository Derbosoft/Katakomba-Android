//! SOCKS5 vers Tor, par sa socket Unix privée.  Le nom d'utilisateur ne protège
//! rien : Tor donne un circuit à part à chaque nom différent, donc à chaque
//! application.

#[derive(Clone, Debug, PartialEq)]
pub enum Cible {
    Nom(String),
    Ip(u32),
}

/// Seule méthode proposée : nom et mot de passe.
pub const METHODES: [u8; 3] = [5, 1, 2];

pub fn identite(nom: &str) -> Vec<u8> {
    let mut m = vec![1, nom.len() as u8];
    m.extend(nom.as_bytes());
    m.extend([1, b'-']);
    m
}

pub fn connecter(cible: &Cible, port: u16) -> Vec<u8> {
    let mut m = vec![5, 1, 0];
    match cible {
        Cible::Nom(n) => {
            m.extend([3, n.len() as u8]);
            m.extend(n.as_bytes());
        }
        Cible::Ip(ip) => {
            m.push(1);
            m.extend(ip.to_be_bytes());
        }
    }
    m.extend(port.to_be_bytes());
    m
}

/// Longueur de la réponse à CONNECT, une fois qu'on peut la connaître.
pub fn longueur(r: &[u8]) -> Option<usize> {
    match *r.get(3)? {
        1 => Some(10),
        3 => Some(7 + *r.get(4)? as usize),
        4 => Some(22),
        _ => Some(4),
    }
}

#[cfg(test)]
mod essais {
    use super::*;

    #[test]
    fn messages() {
        assert_eq!(identite("app10"), b"\x01\x05app10\x01-");
        assert_eq!(connecter(&Cible::Nom("a.net".into()), 443), b"\x05\x01\x00\x03\x05a.net\x01\xbb");
        assert_eq!(connecter(&Cible::Ip(0x09090909), 53), b"\x05\x01\x00\x01\x09\x09\x09\x09\x00\x35");
        assert_eq!(longueur(&[5, 0, 0]), None);
        assert_eq!(longueur(&[5, 0, 0, 1]), Some(10));
        assert_eq!(longueur(&[5, 0, 0, 3]), None);
        assert_eq!(longueur(&[5, 0, 0, 3, 4]), Some(11));
        assert_eq!(longueur(&[5, 1, 0, 9]), Some(4));
    }
}
