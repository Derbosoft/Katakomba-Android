//! La boucle : tun d'un côté, une connexion à Tor par flux de l'autre.

use crate::dns::{self, Table};
use crate::paquet::{self, Bouts};
use crate::socks::{self, Cible};
use crate::systeme;
use smoltcp::iface::{Config, Interface, SocketHandle, SocketSet};
use smoltcp::phy::{Checksum, Device, DeviceCapabilities, Medium, RxToken, TxToken};
use smoltcp::socket::tcp::{Socket, SocketBuffer, State};
use smoltcp::time::{Duration, Instant};
use smoltcp::wire::{HardwareAddress, IpAddress, IpCidr, Ipv4Address};
use std::collections::{HashMap, VecDeque};
use std::io::{Error, ErrorKind, Read, Write};
use std::os::fd::{AsRawFd, OwnedFd, RawFd};
use std::os::unix::net::UnixStream;

/// Celle du tun (Serveur.kt).  Grande : rien ne sort tel quel sur le réseau, et
/// moins de paquets, c'est moins de réveils.
const MTU: usize = 8500;
const TAMPON: usize = 64 * 1024;
const FLUX_MAX: usize = 512;
const DNS_MAX: usize = 32;
/// Paquets lus d'affilée avant de s'occuper du reste.
const SALVE: usize = 128;
/// Résolveur des questions autres que A, posées à travers Tor (Quad9).
const RESOLVEUR: u32 = 0x0909_0909;
/// L'application a fini d'écrire.  Tor ne sait pas fermer un seul sens : on lui
/// laisse ce temps, sans nouvelle donnée, pour finir de répondre.
const GRACE: Duration = Duration::from_secs(10);

struct Tun {
    fd: OwnedFd,
    recu: Option<Vec<u8>>,
}

struct Recu(Vec<u8>);
struct Emis(RawFd);

impl RxToken for Recu {
    fn consume<R, F: FnOnce(&[u8]) -> R>(self, f: F) -> R {
        f(&self.0)
    }
}

impl TxToken for Emis {
    fn consume<R, F: FnOnce(&mut [u8]) -> R>(self, n: usize, f: F) -> R {
        let mut t = vec![0; n];
        let r = f(&mut t);
        // File pleine : paquet perdu, TCP le renverra.
        let _ = systeme::ecrire(self.0, &t);
        r
    }
}

impl Device for Tun {
    type RxToken<'a> = Recu;
    type TxToken<'a> = Emis;

    fn receive(&mut self, _: Instant) -> Option<(Recu, Emis)> {
        self.recu.take().map(|p| (Recu(p), Emis(self.fd.as_raw_fd())))
    }

    fn transmit(&mut self, _: Instant) -> Option<Emis> {
        Some(Emis(self.fd.as_raw_fd()))
    }

    fn capabilities(&self) -> DeviceCapabilities {
        let mut c = DeviceCapabilities::default();
        c.medium = Medium::Ip;
        c.max_transmission_unit = MTU;
        // Les paquets viennent du noyau, par la mémoire : rien à vérifier.
        c.checksum.ipv4 = Checksum::Tx;
        c.checksum.tcp = Checksum::Tx;
        c
    }
}

#[derive(PartialEq, Clone, Copy)]
enum Etape {
    /// Attend de savoir de quelle application il s'agit.
    Application,
    Methode,
    Identite,
    Demande,
    Relie,
}

enum Sorte {
    /// Paquet d'ouverture retenu : l'application ne se croit connectée que
    /// quand Tor l'est vraiment.  (L'option pause_synack de la pile y servirait,
    /// mais tourne à vide pendant l'attente : smoltcp 0.14.)
    Ouverture(Vec<u8>),
    Tcp(SocketHandle),
    /// Question DNS portée en TCP ; réponse attendue en UDP.
    Dns { question: Vec<u8> },
}

struct Flux {
    sorte: Sorte,
    bouts: Bouts,
    cible: Cible,
    port: u16,
    etape: Etape,
    tor: Option<UnixStream>,
    /// Reçu de Tor et pas encore exploité (réponses SOCKS, réponse DNS).
    recu: Vec<u8>,
    debut: Instant,
    /// Tor n'accepte plus rien pour l'instant.
    plein: bool,
    /// L'application a fini d'écrire : abandon à cette date.
    fin: Option<Instant>,
}

pub struct Porte {
    tun: Tun,
    socks: String,
    applications: bool,
    pile: Interface,
    prises: SocketSet<'static>,
    flux: HashMap<u64, Flux>,
    par_bouts: HashMap<Bouts, u64>,
    numero: u64,
    table: Table,
    recus: u64,
    emis: u64,
    delais: VecDeque<u32>,
    commandes: Vec<u8>,
    zero: std::time::Instant,
}

impl Porte {
    pub fn new(fd: OwnedFd, socks: String, applications: bool) -> Self {
        let mut tun = Tun { fd, recu: None };
        let mut config = Config::new(HardwareAddress::Ip);
        config.random_seed = systeme::hasard();
        let mut pile = Interface::new(config, &mut tun, Instant::ZERO);
        // Répond au nom de toutes les adresses.
        pile.set_any_ip(true);
        let soi = Ipv4Address::from_bits(dns::SERVEUR);
        pile.update_ip_addrs(|a| {
            let _ = a.push(IpCidr::new(IpAddress::Ipv4(soi), 0));
        });
        let _ = pile.routes_mut().add_default_ipv4_route(soi);
        Porte {
            tun,
            socks,
            applications,
            pile,
            prises: SocketSet::new(vec![]),
            flux: HashMap::new(),
            par_bouts: HashMap::new(),
            numero: 0,
            table: Table::new(systeme::hasard() as u32),
            recus: 0,
            emis: 0,
            delais: VecDeque::new(),
            commandes: Vec::new(),
            zero: std::time::Instant::now(),
        }
    }

    fn maintenant(&self) -> Instant {
        ecoule(&self.zero)
    }

    fn dire(&self, ligne: &str) -> Result<(), Error> {
        let mut s = std::io::stdout().lock();
        writeln!(s, "{ligne}")?;
        s.flush()
    }

    /// Tourne jusqu'à une erreur dont on ne peut pas se remettre.
    pub fn tourner(mut self) -> Error {
        if let Err(e) = self.dire("pret") {
            return e;
        }
        loop {
            if let Err(e) = self.tour() {
                return e;
            }
        }
    }

    fn tour(&mut self) -> Result<(), Error> {
        let mut fds = vec![
            libc::pollfd { fd: 0, events: libc::POLLIN, revents: 0 },
            libc::pollfd { fd: self.tun.fd.as_raw_fd(), events: libc::POLLIN, revents: 0 },
        ];
        let mut ids = Vec::with_capacity(self.flux.len());
        for (&id, f) in &self.flux {
            let Some(tor) = &f.tor else { continue };
            let mut events = 0;
            if f.etape != Etape::Relie || self.place(f) {
                events |= libc::POLLIN;
            }
            if f.plein {
                events |= libc::POLLOUT;
            }
            // Rien d'attendu : à l'écart (-1).  Sinon une socket fermée par Tor
            // réveillerait sans arrêt, tant que l'application ne lit pas.
            let fd = if events == 0 { -1 } else { tor.as_raw_fd() };
            fds.push(libc::pollfd { fd, events, revents: 0 });
            ids.push(id);
        }
        systeme::attendre(&mut fds, self.delai())?;

        if fds[0].revents != 0 {
            self.entree()?;
        }
        if fds[1].revents != 0 {
            self.lire_tun()?;
        }
        for (id, p) in ids.iter().zip(&fds[2..]) {
            if p.revents & libc::POLLOUT != 0 {
                if let Some(f) = self.flux.get_mut(id) {
                    f.plein = false;
                }
            }
            if p.revents & (libc::POLLIN | libc::POLLHUP | libc::POLLERR) != 0 {
                self.depuis_tor(*id)?;
            }
        }
        self.vers_tor();
        let t = self.maintenant();
        self.pile.poll(t, &mut self.tun, &mut self.prises);
        self.balayer();
        Ok(())
    }

    /// L'application a-t-elle de la place pour ce que Tor enverrait ?
    fn place(&self, f: &Flux) -> bool {
        match f.sorte {
            Sorte::Tcp(h) => self.prises.get::<Socket>(h).can_send(),
            _ => true,
        }
    }

    /// Temps à dormir, en ms ; -1 : jusqu'au prochain événement.
    fn delai(&mut self) -> i32 {
        let t = self.maintenant();
        let pile = self.pile.poll_delay(t, &self.prises);
        let grace = self.flux.values().filter_map(|f| f.fin).min().map(|f| if f > t { f - t } else { Duration::ZERO });
        match pile.into_iter().chain(grace).min() {
            // Arrondi au-dessus : sinon on tourne à vide la dernière ms.
            Some(d) => d.total_micros().div_ceil(1000).min(3_600_000) as i32,
            None => -1,
        }
    }

    // ── Le service ───────────────────────────────────────────────────────────

    fn entree(&mut self) -> Result<(), Error> {
        let mut t = [0; 4096];
        match systeme::lire(0, &mut t) {
            Ok(0) => return Err(Error::new(ErrorKind::UnexpectedEof, "le service est parti")),
            Ok(n) => self.commandes.extend(&t[..n]),
            Err(e) if e.kind() == ErrorKind::Interrupted => return Ok(()),
            Err(e) => return Err(e),
        }
        while let Some(i) = self.commandes.iter().position(|&c| c == b'\n') {
            let ligne: Vec<u8> = self.commandes.drain(..=i).collect();
            let ligne = String::from_utf8_lossy(&ligne);
            let mots: Vec<&str> = ligne.split_whitespace().collect();
            match mots[..] {
                ["uid", n, uid] => {
                    let (Ok(n), Ok(uid)) = (n.parse(), uid.parse::<i64>()) else { continue };
                    if self.flux.get(&n).is_some_and(|f| f.etape == Etape::Application) {
                        self.saluer(n, uid);
                    }
                }
                ["etat"] => {
                    let mut d: Vec<u32> = self.delais.iter().copied().collect();
                    d.sort_unstable();
                    let mediane = d.get(d.len() / 2).copied().unwrap_or(0);
                    self.dire(&format!("etat {} {} {mediane} {}", self.recus, self.emis, self.flux.len()))?;
                }
                // Nouveau circuit demandé : plus rien ne doit suivre l'ancien.
                ["couper"] => {
                    let tous: Vec<u64> = self.flux.keys().copied().collect();
                    tous.into_iter().for_each(|id| self.rompre(id));
                    self.delais.clear();
                }
                _ => {}
            }
        }
        Ok(())
    }

    // ── Depuis les applications ──────────────────────────────────────────────

    fn lire_tun(&mut self) -> Result<(), Error> {
        for _ in 0..SALVE {
            let mut p = vec![0; MTU];
            match systeme::lire(self.tun.fd.as_raw_fd(), &mut p) {
                Ok(0) => return Err(Error::new(ErrorKind::UnexpectedEof, "tun fermé")),
                Ok(n) => p.truncate(n),
                Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::Interrupted) => break,
                Err(e) => return Err(e),
            }
            let Some(q) = paquet::lire(&p) else { continue };
            let b = q.bouts;
            if q.protocole == paquet::UDP {
                if b.dport == 53 {
                    let question = q.donnees_udp().to_vec();
                    self.dns(b, &question);
                } else if !diffusion(b.dst) {
                    let _ = systeme::ecrire(self.tun.fd.as_raw_fd(), &paquet::injoignable(&p, &b));
                }
                continue;
            }
            if q.ouverture() {
                self.ouvrir(b, p)?;
            } else {
                self.avaler(p);
            }
        }
        Ok(())
    }

    /// Donne un paquet à la pile.  S'il ne concerne aucune prise, elle répond
    /// « connexion refusée ».
    fn avaler(&mut self, p: Vec<u8>) {
        self.tun.recu = Some(p);
        let t = self.maintenant();
        self.pile.poll_ingress_single(t, &mut self.tun, &mut self.prises);
    }

    fn ouvrir(&mut self, b: Bouts, p: Vec<u8>) -> Result<(), Error> {
        if let Some(&id) = self.par_bouts.get(&b) {
            match self.flux.get(&id).map(|f| &f.sorte) {
                // Répétition : la réponse viendra avec celle de Tor.
                Some(Sorte::Ouverture(_)) => return Ok(()),
                Some(Sorte::Tcp(h)) if self.prises.get::<Socket>(*h).state() == State::SynReceived => {
                    self.avaler(p);
                    return Ok(());
                }
                _ => self.retirer(id),
            }
        }
        let Some(cible) = self.destination(&b).filter(|_| self.faire_place()) else {
            self.avaler(p);
            return Ok(());
        };
        let id = self.ajouter(Sorte::Ouverture(p), b, cible, b.dport);
        self.par_bouts.insert(b, id);
        if !self.applications {
            self.saluer(id, -1);
            return Ok(());
        }
        // De quelle application vient cette connexion ?
        let ip = Ipv4Address::from_bits;
        self.dire(&format!("uid {id} {} {} {} {}", ip(b.src), b.sport, ip(b.dst), b.dport))
    }

    fn destination(&self, b: &Bouts) -> Option<Cible> {
        match b.dst {
            // DNS en TCP, pour les réponses trop longues ; pas de DNS chiffré ici.
            dns::SERVEUR if b.dport == 53 => Some(Cible::Ip(RESOLVEUR)),
            ip if dns::factice(ip) => self.table.nom(ip).map(|n| Cible::Nom(n.to_string())),
            ip if diffusion(ip) => None,
            ip => Some(Cible::Ip(ip)),
        }
    }

    /// Au plus FLUX_MAX connexions ; celles que l'application a déjà fermées
    /// laissent leur place, la plus ancienne d'abord.
    fn faire_place(&mut self) -> bool {
        if self.flux.len() < FLUX_MAX {
            return true;
        }
        let vieux = self.flux.iter().filter_map(|(&id, f)| Some((f.fin?, id))).min();
        vieux.map(|(_, id)| self.retirer(id)).is_some()
    }

    /// Tor a joint la destination : la pile peut accepter la connexion.
    fn accepter(&mut self, id: u64) -> bool {
        let Some(f) = self.flux.get_mut(&id) else { return true };
        let Sorte::Ouverture(p) = &mut f.sorte else { return false };
        let (p, b) = (std::mem::take(p), f.bouts);
        let tampon = || SocketBuffer::new(vec![0; TAMPON]);
        let mut s = Socket::new(tampon(), tampon());
        s.set_nagle_enabled(false);
        s.set_ack_delay(None);
        // Connexion abandonnée sans le dire (application tuée).
        s.set_keep_alive(Some(Duration::from_secs(300)));
        s.set_timeout(Some(Duration::from_secs(620)));
        if s.listen((IpAddress::Ipv4(Ipv4Address::from_bits(b.dst)), b.dport)).is_err() {
            return false;
        }
        f.sorte = Sorte::Tcp(self.prises.add(s));
        // Encore à l'écoute après cela (ouverture mal formée) : balayée.
        self.avaler(p);
        true
    }

    fn ajouter(&mut self, sorte: Sorte, bouts: Bouts, cible: Cible, port: u16) -> u64 {
        self.numero += 1;
        self.flux.insert(self.numero, Flux {
            sorte, bouts, cible, port,
            etape: Etape::Application,
            tor: None,
            recu: Vec::new(),
            debut: self.maintenant(),
            plein: false,
            fin: None,
        });
        self.numero
    }

    fn dns(&mut self, b: Bouts, m: &[u8]) {
        let Some(q) = dns::lire(m) else {
            // Nom impossible : une réponse évite une longue attente.
            if m.len() >= 12 && m[2] & 0x80 == 0 {
                let mut r = m[..12].to_vec();
                r[2] = 0x80 | (m[2] & 1);
                r[3] = 0x80 | dns::INCONNU;
                r[4..].fill(0);
                self.repondre(&b, &r);
            }
            return;
        };
        let onion = q.nom.ends_with(".onion");
        let r = match q.genre {
            _ if q.nom.ends_with(".local") => dns::repondre(m, &q, dns::INCONNU, None),
            dns::A if !q.nom.is_empty() => {
                let ip = self.table.adresse(&q.nom);
                dns::repondre(m, &q, 0, Some(ip))
            }
            // Pas d'IPv6, et rien qui donne une adresse ou promette QUIC.
            dns::AAAA | dns::HTTPS | dns::SVCB => dns::repondre(m, &q, 0, None),
            _ if onion => dns::repondre(m, &q, 0, None),
            // Le reste (MX, SRV, TXT…) est demandé à un vrai résolveur, par Tor.
            _ => {
                let attente = self.flux.values().filter(|f| matches!(f.sorte, Sorte::Dns { .. })).count();
                if attente >= DNS_MAX || self.flux.len() >= FLUX_MAX {
                    dns::repondre(m, &q, dns::REFUSE, None)
                } else {
                    let id = self.ajouter(Sorte::Dns { question: m.to_vec() }, b, Cible::Ip(RESOLVEUR), 53);
                    return self.saluer(id, -1);
                }
            }
        };
        self.repondre(&b, &r);
    }

    fn repondre(&self, b: &Bouts, r: &[u8]) {
        let _ = systeme::ecrire(self.tun.fd.as_raw_fd(), &paquet::reponse_udp(b, r));
    }

    // ── Vers Tor ─────────────────────────────────────────────────────────────

    fn saluer(&mut self, id: u64, uid: i64) {
        let Some(f) = self.flux.get_mut(&id) else { return };
        // Gardé jusqu'à l'étape où Tor le demande.
        f.recu = match f.sorte {
            Sorte::Dns { .. } => b"dns".to_vec(),
            _ if uid < 0 => b"autre".to_vec(),
            _ => format!("app{uid}").into_bytes(),
        };
        f.etape = Etape::Methode;
        f.tor = systeme::joindre(&self.socks).ok();
        if !f.tor.as_mut().is_some_and(|t| envoyer(t, &socks::METHODES)) {
            self.rompre(id);
        }
    }

    fn depuis_tor(&mut self, id: u64) -> Result<(), Error> {
        let Some(f) = self.flux.get_mut(&id) else { return Ok(()) };
        if f.etape == Etape::Relie {
            if let Sorte::Tcp(h) = f.sorte {
                self.relayer(id, h);
                return Ok(());
            }
        }
        let Some(tor) = f.tor.as_mut() else { return Ok(()) };
        let mut t = [0; 4096];
        // Au moins une lecture ; jamais au-delà de la réponse SOCKS, dont la
        // suite appartient à l'application.
        let voulu = match f.etape {
            Etape::Methode | Etape::Identite => 2,
            Etape::Demande => {
                let connu = f.recu.len();
                socks::longueur(&f.recu).unwrap_or(5) - connu
            }
            _ => t.len(),
        };
        let n = match tor.read(&mut t[..voulu]) {
            Ok(0) => {
                self.rompre(id);
                return Ok(());
            }
            Ok(n) => n,
            Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::Interrupted) => return Ok(()),
            Err(_) => {
                self.rompre(id);
                return Ok(());
            }
        };
        let suite = match f.etape {
            Etape::Methode => {
                let nom = String::from_utf8_lossy(&f.recu).into_owned();
                f.etape = Etape::Identite;
                t[..n] == [5, 2] && envoyer(tor, &socks::identite(&nom))
            }
            Etape::Identite => {
                f.etape = Etape::Demande;
                f.recu.clear();
                f.debut = ecoule(&self.zero);
                t[..n] == [1, 0] && envoyer(tor, &socks::connecter(&f.cible, f.port))
            }
            Etape::Demande => {
                f.recu.extend(&t[..n]);
                match socks::longueur(&f.recu) {
                    Some(l) if f.recu.len() >= l => {
                        let bon = f.recu[1] == 0;
                        f.recu.clear();
                        f.etape = Etape::Relie;
                        bon && self.relie(id)
                    }
                    _ => f.recu.len() < 2 || f.recu[1] == 0,
                }
            }
            Etape::Relie => {
                f.recu.extend(&t[..n]);
                if let Some(l) = f.recu.get(..2) {
                    let l = u16::from_be_bytes([l[0], l[1]]) as usize;
                    if f.recu.len() >= 2 + l {
                        self.reponse_dns(id, l);
                    }
                }
                true
            }
            Etape::Application => true,
        };
        if !suite {
            self.rompre(id);
        }
        Ok(())
    }

    /// Tor a joint la destination.
    fn relie(&mut self, id: u64) -> bool {
        let t = self.maintenant();
        let Some(f) = self.flux.get_mut(&id) else { return true };
        self.delais.push_back((t - f.debut).total_millis() as u32);
        if self.delais.len() > 9 {
            self.delais.pop_front();
        }
        match &f.sorte {
            Sorte::Dns { question } => {
                let mut m = (question.len() as u16).to_be_bytes().to_vec();
                m.extend(question);
                f.tor.as_mut().is_some_and(|t| envoyer(t, &m))
            }
            _ => self.accepter(id),
        }
    }

    fn reponse_dns(&mut self, id: u64, l: usize) {
        let Some(f) = self.flux.remove(&id) else { return };
        let Sorte::Dns { question } = &f.sorte else { return };
        let reponse = &f.recu[2..2 + l];
        // Même numéro que la question : c'est tout ce que l'UDP garantirait.
        if l < 12 || reponse[..2] != question[..2] {
            return;
        }
        match dns::lire(question) {
            Some(q) if l > q.place => self.repondre(&f.bouts, &dns::tronquer(question, &q)),
            _ => self.repondre(&f.bouts, reponse),
        }
    }

    /// Tor → application, tant qu'il y a de quoi et de la place.
    fn relayer(&mut self, id: u64, h: SocketHandle) {
        let Some(f) = self.flux.get_mut(&id) else { return };
        let s = self.prises.get_mut::<Socket>(h);
        let mut fini = false;
        while let (true, Some(tor)) = (s.can_send(), f.tor.as_mut()) {
            let r = s.send(|t| match tor.read(t) {
                Ok(n) => (n, Ok(n)),
                Err(e) => (0, Err(e)),
            });
            match r {
                Ok(Ok(0)) => {
                    // Tout ce qui est en file part avant la fermeture.
                    s.close();
                    f.tor = None;
                }
                Ok(Ok(n)) => {
                    self.recus += n as u64;
                    if f.fin.is_some() {
                        f.fin = Some(ecoule(&self.zero) + GRACE);
                    }
                }
                Ok(Err(e)) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::Interrupted) => break,
                _ => {
                    fini = true;
                    break;
                }
            }
        }
        if fini {
            self.rompre(id);
        }
    }

    /// Applications → Tor, pour tous les flux qui ont de quoi.
    fn vers_tor(&mut self) {
        let t = self.maintenant();
        let mut rompus = Vec::new();
        for (&id, f) in &mut self.flux {
            let Sorte::Tcp(h) = f.sorte else { continue };
            if f.etape != Etape::Relie {
                continue;
            }
            let s = self.prises.get_mut::<Socket>(h);
            while s.can_recv() && !f.plein {
                // Tor a fermé, l'application écrit encore : elle doit le savoir.
                let Some(tor) = f.tor.as_mut() else {
                    rompus.push(id);
                    break;
                };
                let r = s.recv(|t| match tor.write(t) {
                    Ok(n) => (n, Ok(n)),
                    Err(e) => (0, Err(e)),
                });
                match r {
                    Ok(Ok(n)) => self.emis += n as u64,
                    Ok(Err(e)) if e.kind() == ErrorKind::WouldBlock => f.plein = true,
                    Ok(Err(e)) if e.kind() == ErrorKind::Interrupted => {}
                    _ => {
                        rompus.push(id);
                        break;
                    }
                }
            }
            if s.state() == State::CloseWait && !s.can_recv() {
                match f.fin {
                    None => f.fin = Some(t + GRACE),
                    Some(fin) if fin <= t => {
                        s.close();
                        f.tor = None;
                        f.fin = None;
                    }
                    _ => {}
                }
            }
        }
        rompus.into_iter().for_each(|id| self.rompre(id));
    }

    // ── Fins ─────────────────────────────────────────────────────────────────

    /// Coupe net : l'application reçoit « connexion refusée » ou « coupée ».
    /// La prise est retirée au prochain balayage, une fois ce message parti.
    fn rompre(&mut self, id: u64) {
        let Some(f) = self.flux.get_mut(&id) else { return };
        f.tor = None;
        f.fin = None;
        match &mut f.sorte {
            Sorte::Ouverture(p) => {
                let p = std::mem::take(p);
                self.retirer(id);
                self.avaler(p); // sans prise : « connexion refusée »
            }
            Sorte::Tcp(h) => self.prises.get_mut::<Socket>(*h).abort(),
            Sorte::Dns { question } => {
                let echec = dns::lire(question).map(|q| dns::repondre(question, &q, dns::PANNE, None));
                let b = f.bouts;
                self.flux.remove(&id);
                if let Some(r) = echec {
                    self.repondre(&b, &r);
                }
            }
        }
    }

    /// Retire les connexions finies.  TIME-WAIT ne sert à rien ici : entre le
    /// noyau et nous, aucun paquet ne traîne en route.
    fn balayer(&mut self) {
        let finis: Vec<u64> = self.flux.iter().filter(|(_, f)| match f.sorte {
            Sorte::Tcp(h) => matches!(
                self.prises.get::<Socket>(h).state(),
                State::Closed | State::TimeWait | State::Listen
            ),
            _ => false,
        }).map(|(&id, _)| id).collect();
        finis.into_iter().for_each(|id| self.retirer(id));
    }

    fn retirer(&mut self, id: u64) {
        let Some(f) = self.flux.remove(&id) else { return };
        if let Sorte::Tcp(h) = f.sorte {
            self.prises.remove(h);
        }
        if !matches!(f.sorte, Sorte::Dns { .. }) {
            self.par_bouts.remove(&f.bouts);
        }
    }
}

/// Diffusion et adresses qui ne désignent personne.
fn diffusion(ip: u32) -> bool {
    ip >> 28 >= 14 || ip >> 24 == 0 || ip >> 24 == 127
}

/// Horloge monotone, arrêtée quand le téléphone dort.
fn ecoule(zero: &std::time::Instant) -> Instant {
    Instant::from_micros(zero.elapsed().as_micros() as i64)
}

/// Quelques octets dans une socket neuve ou vide : ils y tiennent toujours.
fn envoyer(s: &mut UnixStream, m: &[u8]) -> bool {
    matches!(s.write(m), Ok(n) if n == m.len())
}
