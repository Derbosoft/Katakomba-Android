#!/usr/bin/env bash
# Faux fournisseur VPN joignable à travers le vrai réseau Tor (service
# .onion), sans compte, sans root et sans rien changer au réseau du PC.
# Écrit ETAT/essai.conf, à importer dans l'application.  Ctrl-C pour arrêter.
#
#   outils/banc/serveur.sh ETAT        (dossier privé, clés d'essai jetables)
set -euo pipefail
ici=$(cd "$(dirname "$0")" && pwd)
etat=$(realpath -m "${1:?usage : $0 ETAT}")
mkdir -p "$etat"; chmod 700 "$etat"; cd "$etat"
umask 077
rm -f pret relais.sock pid
# Par des tubes : le profil AppArmor de wg lui interdit les fichiers d'ici.
[ -s serveur.cle ] || { wg genkey | cat > serveur.cle; wg genkey | cat > client.cle; }
# shellcheck disable=SC2002
cat serveur.cle | wg pubkey | cat > serveur.pub
# shellcheck disable=SC2002
cat client.cle | wg pubkey | cat > client.pub
trap 'trap - EXIT; kill $(jobs -p) $(cat pid) 2>/dev/null; exit' EXIT INT TERM

# shellcheck disable=SC2016  # développés par le second bash
unshare -rnm bash -c 'echo $$ > pid; exec bash "$0" "$1" "$2"' \
  "$ici/interieur.sh" "$ici" "$etat" > relais.log 2>&1 &
until [ -s pid ]; do sleep 0.1; done
slirp4netns --configure --mtu=1500 --disable-host-loopback "$(cat pid)" tap0 > slirp.log 2>&1 &
for _ in $(seq 100); do [ -f pret ] && break; sleep 0.1; done
[ -f pret ] || { cat relais.log slirp.log >&2; exit 1; }

mkdir -p tor/service
printf '%s\n' "DataDirectory $etat/tor" "SocksPort 0" "Log notice file $etat/tor.log" \
  "HiddenServiceDir $etat/tor/service" "HiddenServicePort 443 unix:$etat/relais.sock" > torrc
: > tor.log
tor -f torrc --defaults-torrc /dev/null --quiet &
until [ -s tor/service/hostname ]; do sleep 0.2; done
cat > essai.conf <<F
[Interface]
PrivateKey = $(cat client.cle)
Address = 10.64.0.2/32
DNS = 10.64.0.1

[Peer]
PublicKey = $(cat serveur.pub)
AllowedIPs = 0.0.0.0/0
Endpoint = $(cat tor/service/hostname):443
F
echo "prêt : $etat/essai.conf"
wait
