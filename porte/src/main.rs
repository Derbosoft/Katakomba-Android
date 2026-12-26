//! Tor seul, sans VPN : reçoit le trafic du tun et confie chaque connexion TCP
//! à Tor.
//!
//!   applications ──► tun ──► ici (pile TCP, DNS factice) ──► socket de Tor
//!
//! Tor ne transporte que du TCP : l'UDP est refusé poliment, sauf le DNS,
//! auquel on répond ici.  Un seul fil, endormi tant que rien ne se passe.
//!
//! porte-tor --socks CHEMIN --tun CHEMIN [--applications]
//!
//! Le tun arrive par la socket --tun (descripteur de fichier).  Ensuite, une
//! ligne par message.  Sur la sortie : « attend », « pret », « uid N src sport
//! dst dport » (--applications : à qui est cette connexion ?), « etat RECUS
//! EMIS MS CONNEXIONS ».  Sur l'entrée : « uid N NUMERO », « etat »,
//! « couper ».  Entrée fermée : le service est mort, on s'arrête.
//!
//! Aucune adresse ni aucun nom de site n'est jamais écrit dans le journal.

mod dns;
mod paquet;
mod porte;
mod socks;
mod systeme;

fn usage() -> ! {
    eprintln!("usage : porte-tor --socks CHEMIN --tun CHEMIN [--applications]");
    std::process::exit(2)
}

fn main() {
    let (mut chemin, mut tun, mut applications) = (None, None, false);
    let mut args = std::env::args().skip(1);
    while let Some(a) = args.next() {
        match a.as_str() {
            "--socks" => chemin = args.next(),
            "--tun" => tun = args.next(),
            "--applications" => applications = true,
            _ => usage(),
        }
    }
    let (Some(chemin), Some(tun)) = (chemin, tun) else { usage() };
    let erreur = match systeme::recevoir_tun(&tun) {
        Ok(fd) => porte::Porte::new(fd, chemin, applications).tourner(),
        Err(e) => e,
    };
    eprintln!("Arrêt : {erreur}");
    std::process::exit(1)
}
