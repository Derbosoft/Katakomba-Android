//! Les quelques appels système que la bibliothèque standard n'offre pas.

use std::io::{Error, ErrorKind, Result, Write};
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd, RawFd};
use std::os::unix::ffi::OsStrExt;
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::Path;

fn verifier(r: libc::c_int) -> Result<libc::c_int> {
    if r < 0 { Err(Error::last_os_error()) } else { Ok(r) }
}

/// Attend sur `chemin` (dossier privé) le descripteur du tun.
pub fn recevoir_tun(chemin: &str) -> Result<OwnedFd> {
    let _ = std::fs::remove_file(chemin);
    let ecoute = UnixListener::bind(chemin)?;
    println!("attend");
    std::io::stdout().flush()?;
    let (s, _) = ecoute.accept()?;
    let _ = std::fs::remove_file(chemin);
    let fd = recevoir_fd(&s)?;
    non_bloquant(fd.as_raw_fd())?;
    Ok(fd)
}

fn recevoir_fd(s: &UnixStream) -> Result<OwnedFd> {
    let mut octet = [0u8; 1];
    let mut place = [0u64; 8]; // aligné comme cmsghdr
    let mut iov = libc::iovec { iov_base: octet.as_mut_ptr().cast(), iov_len: 1 };
    // SAFETY : msg ne désigne que les tampons ci-dessus, qui vivent jusqu'au
    // bout ; CMSG_* ne lit que ce que recvmsg vient d'y écrire.
    unsafe {
        let mut msg: libc::msghdr = std::mem::zeroed();
        msg.msg_iov = &mut iov;
        msg.msg_iovlen = 1;
        msg.msg_control = place.as_mut_ptr().cast();
        msg.msg_controllen = std::mem::size_of_val(&place) as _;
        if libc::recvmsg(s.as_raw_fd(), &mut msg, libc::MSG_CMSG_CLOEXEC) < 0 {
            return Err(Error::last_os_error());
        }
        let c = libc::CMSG_FIRSTHDR(&msg);
        if c.is_null() || (*c).cmsg_type != libc::SCM_RIGHTS {
            return Err(Error::new(ErrorKind::InvalidData, "tun non reçu"));
        }
        let fd: RawFd = std::ptr::read_unaligned(libc::CMSG_DATA(c).cast());
        Ok(OwnedFd::from_raw_fd(fd))
    }
}

fn non_bloquant(fd: RawFd) -> Result<()> {
    // SAFETY : fcntl sur un descripteur ouvert, sans pointeur.
    unsafe {
        let f = verifier(libc::fcntl(fd, libc::F_GETFL))?;
        verifier(libc::fcntl(fd, libc::F_SETFL, f | libc::O_NONBLOCK))?;
    }
    Ok(())
}

/// Connexion à une socket Unix sans jamais attendre : si Tor est figé, sa file
/// pleine donne une erreur, pas un blocage.
pub fn joindre(chemin: &str) -> Result<UnixStream> {
    let chemin = Path::new(chemin).as_os_str().as_bytes();
    // SAFETY : l'adresse est une variable locale, assez grande pour le chemin,
    // ce qui est vérifié avant la copie ; le descripteur neuf n'a pas d'autre
    // propriétaire.
    unsafe {
        let mut a: libc::sockaddr_un = std::mem::zeroed();
        if chemin.len() >= a.sun_path.len() {
            return Err(Error::new(ErrorKind::InvalidInput, "chemin trop long"));
        }
        a.sun_family = libc::AF_UNIX as _;
        for (d, s) in a.sun_path.iter_mut().zip(chemin) {
            *d = *s as _;
        }
        let genre = libc::SOCK_STREAM | libc::SOCK_NONBLOCK | libc::SOCK_CLOEXEC;
        let fd = OwnedFd::from_raw_fd(verifier(libc::socket(libc::AF_UNIX, genre, 0))?);
        let n = std::mem::size_of::<libc::sockaddr_un>() as _;
        verifier(libc::connect(fd.as_raw_fd(), (&raw const a).cast(), n))?;
        Ok(UnixStream::from(fd))
    }
}

pub fn lire(fd: RawFd, t: &mut [u8]) -> Result<usize> {
    // SAFETY : écrit au plus t.len() octets dans t.
    let n = unsafe { libc::read(fd, t.as_mut_ptr().cast(), t.len()) };
    if n < 0 { Err(Error::last_os_error()) } else { Ok(n as usize) }
}

pub fn ecrire(fd: RawFd, t: &[u8]) -> Result<usize> {
    // SAFETY : lit au plus t.len() octets de t.
    let n = unsafe { libc::write(fd, t.as_ptr().cast(), t.len()) };
    if n < 0 { Err(Error::last_os_error()) } else { Ok(n as usize) }
}

/// Endort le fil jusqu'à un événement ; `ms` négatif : sans limite.
pub fn attendre(fds: &mut [libc::pollfd], ms: i32) -> Result<()> {
    // SAFETY : le tableau et sa longueur vont ensemble.
    match verifier(unsafe { libc::poll(fds.as_mut_ptr(), fds.len() as _, ms) }) {
        Err(e) if e.kind() != ErrorKind::Interrupted => Err(e),
        _ => Ok(()),
    }
}

/// La bibliothèque standard tire au sort, auprès du noyau, la clé de ses tables.
pub fn hasard() -> u64 {
    use std::hash::{BuildHasher, RandomState};
    RandomState::new().hash_one(0)
}
