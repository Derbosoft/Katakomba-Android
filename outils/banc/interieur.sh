#!/usr/bin/env bash
# Dans l'espace réseau du banc : WireGuard, sortie Internet, DNS, relais.
set -euo pipefail
ici=$1 etat=$2
ip link set lo up
# Le profil AppArmor de wg ne lui laisse lire que /etc/wireguard.
mount -t tmpfs tmpfs /etc/wireguard
(umask 077; cp "$etat/serveur.cle" /etc/wireguard/cle)
ip link add wg0 type wireguard
wg set wg0 listen-port 51820 private-key /etc/wireguard/cle \
  peer "$(cat "$etat/client.pub")" allowed-ips 10.64.0.2/32
ip addr add 10.64.0.1/24 dev wg0
ip link set wg0 mtu 1320 up
until ip -4 addr show tap0 2>/dev/null | grep -q inet; do sleep 0.2; done
sysctl -qw net.ipv4.ip_forward=1
nft add table ip banc
nft 'add chain ip banc sortie { type nat hook postrouting priority 100; }'
nft add rule ip banc sortie oifname tap0 masquerade
nft 'add chain ip banc entree { type nat hook prerouting priority -100; }'
# DNS du tunnel (10.64.0.1) : celui de slirp4netns.
nft add rule ip banc entree iifname wg0 ip daddr 10.64.0.1 udp dport 53 dnat to 10.0.2.3
nft add rule ip banc entree iifname wg0 ip daddr 10.64.0.1 tcp dport 53 dnat to 10.0.2.3
echo pret > "$etat/pret"
exec python3 "$ici/relais.py" "$etat/relais.sock" 51820
