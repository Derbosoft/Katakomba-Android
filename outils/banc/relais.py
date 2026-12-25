"""Faux fournisseur : udp-over-tcp (comme Mullvad) sur une socket Unix, vers
le WireGuard local.  Tor y amène le service .onion du banc.

    python3 relais.py SOCKET PORT_WIREGUARD
"""
import os
import socket
import struct
import sys
import threading

CHEMIN, PORT = sys.argv[1], int(sys.argv[2])


def exact(c, n):
    b = b""
    while len(b) < n:
        d = c.recv(n - len(b))
        if not d:
            raise EOFError
        b += d
    return b


def servir(c):
    u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    u.connect(("127.0.0.1", PORT))

    def descendre():
        try:
            while True:
                p = u.recv(65535)
                if not p:
                    return          # shutdown ci-dessous
                c.sendall(struct.pack(">H", len(p)) + p)
        except OSError:
            pass

    threading.Thread(target=descendre, daemon=True).start()
    try:
        while True:
            n, = struct.unpack(">H", exact(c, 2))
            if n:
                u.send(exact(c, n))
    except (OSError, EOFError):
        pass
    print("fin", flush=True)
    u.shutdown(socket.SHUT_RDWR)
    c.close()


if os.path.exists(CHEMIN):
    os.unlink(CHEMIN)
s = socket.socket(socket.AF_UNIX)
s.bind(CHEMIN)
s.listen()
while True:
    c, _ = s.accept()
    print("connexion", flush=True)
    threading.Thread(target=servir, args=(c,), daemon=True).start()
