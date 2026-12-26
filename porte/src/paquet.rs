//! Paquets IPv4 : juste ce qu'il faut pour trier le trafic du tun et répondre
//! aux datagrammes UDP.

pub const TCP: u8 = 6;
pub const UDP: u8 = 17;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct Bouts {
    pub src: u32,
    pub sport: u16,
    pub dst: u32,
    pub dport: u16,
}

pub struct Paquet<'a> {
    pub protocole: u8,
    pub bouts: Bouts,
    /// En-tête de transport compris.
    pub charge: &'a [u8],
}

fn u16a(o: &[u8], i: usize) -> u16 {
    u16::from_be_bytes([o[i], o[i + 1]])
}

fn u32a(o: &[u8], i: usize) -> u32 {
    u32::from_be_bytes([o[i], o[i + 1], o[i + 2], o[i + 3]])
}

/// Un paquet TCP ou UDP entier ; None pour le reste (IPv6, ICMP, fragments).
pub fn lire(p: &[u8]) -> Option<Paquet<'_>> {
    if p.len() < 20 || p[0] >> 4 != 4 {
        return None;
    }
    let tete = (p[0] & 15) as usize * 4;
    let total = u16a(p, 2) as usize;
    if tete < 20 || total > p.len() || u16a(p, 6) & 0x3FFF != 0 {
        return None;
    }
    let charge = p.get(tete..total)?;
    let minimum = match p[9] {
        TCP => 20,
        UDP => 8,
        _ => return None,
    };
    if charge.len() < minimum {
        return None;
    }
    Some(Paquet {
        protocole: p[9],
        bouts: Bouts {
            src: u32a(p, 12),
            dst: u32a(p, 16),
            sport: u16a(charge, 0),
            dport: u16a(charge, 2),
        },
        charge,
    })
}

impl Paquet<'_> {
    /// Demande d'ouverture : SYN sans ACK.
    pub fn ouverture(&self) -> bool {
        self.protocole == TCP && self.charge[13] & 0x12 == 0x02
    }

    pub fn donnees_udp(&self) -> &[u8] {
        let n = (u16a(self.charge, 4) as usize).clamp(8, self.charge.len());
        &self.charge[8..n]
    }
}

fn somme(parts: &[&[u8]]) -> u16 {
    // Chaque partie est de longueur paire, sauf peut-être la dernière.
    let mut s = 0u32;
    for p in parts {
        for m in p.chunks(2) {
            s += (m[0] as u32) << 8 | *m.get(1).unwrap_or(&0) as u32;
        }
    }
    while s >> 16 != 0 {
        s = (s & 0xFFFF) + (s >> 16);
    }
    !(s as u16)
}

fn ip(protocole: u8, src: u32, dst: u32, charge: &[u8]) -> Vec<u8> {
    let mut p = vec![0x45, 0, 0, 0, 0, 0, 0x40, 0, 64, protocole, 0, 0];
    p[2..4].copy_from_slice(&((20 + charge.len()) as u16).to_be_bytes());
    p.extend(src.to_be_bytes());
    p.extend(dst.to_be_bytes());
    let s = somme(&[&p]);
    p[10..12].copy_from_slice(&s.to_be_bytes());
    p.extend(charge);
    p
}

/// Réponse UDP à un datagramme venu de `b`.
pub fn reponse_udp(b: &Bouts, donnees: &[u8]) -> Vec<u8> {
    let mut u = Vec::with_capacity(8 + donnees.len());
    u.extend(b.dport.to_be_bytes());
    u.extend(b.sport.to_be_bytes());
    let n = ((8 + donnees.len()) as u16).to_be_bytes();
    u.extend(n);
    u.extend([0, 0]);
    u.extend(donnees);
    let pseudo = [&b.dst.to_be_bytes()[..], &b.src.to_be_bytes(), &[0, UDP], &n].concat();
    let s = match somme(&[&pseudo, &u]) {
        0 => 0xFFFF, // 0 voudrait dire « pas de somme »
        s => s,
    };
    u[6..8].copy_from_slice(&s.to_be_bytes());
    ip(UDP, b.dst, b.src, &u)
}

/// « Port injoignable » : l'application passe aussitôt en TCP (QUIC → HTTPS)
/// au lieu d'attendre une réponse qui ne viendra pas.
pub fn injoignable(original: &[u8], b: &Bouts) -> Vec<u8> {
    let tete = (original[0] & 15) as usize * 4;
    let mut c = vec![3, 3, 0, 0, 0, 0, 0, 0];
    c.extend(&original[..original.len().min(tete + 8)]);
    let s = somme(&[&c]);
    c[2..4].copy_from_slice(&s.to_be_bytes());
    ip(1, b.dst, b.src, &c)
}

#[cfg(test)]
mod essais {
    use super::*;

    const B: Bouts = Bouts { src: 0x0A6F_0001, sport: 5000, dst: 0x0909_0909, dport: 443 };

    #[test]
    fn udp_aller_retour() {
        for taille in [0usize, 1, 2, 3, 1400] {
            let r = reponse_udp(&B, &vec![0xAB; taille]);
            assert_eq!(somme(&[&r[..20]]), 0);
            let p = lire(&r).unwrap();
            assert_eq!((p.bouts.src, p.bouts.sport), (B.dst, B.dport));
            assert_eq!((p.bouts.dst, p.bouts.dport), (B.src, B.sport));
            assert_eq!(p.donnees_udp(), vec![0xAB; taille]);
            assert!(!p.ouverture());
        }
    }

    #[test]
    fn refus_icmp() {
        let u = reponse_udp(&B, b"bonjour, monde");
        let r = injoignable(&u, &lire(&u).unwrap().bouts);
        assert_eq!(r.len(), 20 + 8 + 28);
        assert_eq!((r[9], r[20], r[21]), (1, 3, 3));
        assert_eq!(somme(&[&r[20..]]), 0);
        assert!(lire(&r).is_none());
    }

    #[test]
    fn hasard_ne_panique_pas() {
        let mut x = 3u64;
        let mut suivant = || {
            x = x.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            (x >> 33) as usize
        };
        for _ in 0..200_000 {
            let mut p = reponse_udp(&B, &[1; 24]);
            p[9] = [6, 17, 1][suivant() % 3];
            for _ in 0..suivant() % 4 {
                let i = suivant() % p.len();
                p[i] = suivant() as u8;
            }
            p.truncate(suivant() % 70);
            if let Some(q) = lire(&p) {
                q.ouverture();
                if q.protocole == UDP {
                    q.donnees_udp();
                    injoignable(&p, &q.bouts);
                }
            }
        }
    }
}
