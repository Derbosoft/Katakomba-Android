#!/usr/bin/env bash
# Temps de retour du tunnel après un changement de réseau, sur l'émulateur.
# Le tunnel doit être monté, vers le serveur du banc (10.64.0.1 répond au ping).
#
#   outils/reseaux.sh [TOURS]      une vingtaine de secondes par tour
set -euo pipefail
cd "$(dirname "$0")/.."
. outils/env.sh
ok() { adb shell ping -c 1 -W 1 10.64.0.1 >/dev/null 2>&1; }
ip4() { adb shell ip -4 addr show "$1" 2>/dev/null | grep -q inet; }
retour() {
  local d; d=$(date +%s%N)
  while [ $(( ($(date +%s%N) - d) / 1000000000 )) -lt 45 ]; do
    ok && { echo "  $1 : $(( ($(date +%s%N) - d) / 1000000 )) ms"; return; }
  done
  echo "  $1 : PAS de retour en 45 s"; exit 1
}
retour "tunnel monté"
for t in $(seq "${1:-1}"); do
  echo "tour $t"
  adb shell svc wifi disable; while ip4 wlan0; do :; done
  retour "Wi-Fi -> mobile"
  adb shell svc wifi enable; until ip4 wlan0; do sleep 0.2; done; sleep 1
  retour "mobile -> Wi-Fi"
  adb shell cmd connectivity airplane-mode enable; sleep 4
  ok && { echo "  mode avion : le ping passe encore ?!"; exit 1; }
  adb shell cmd connectivity airplane-mode disable
  until ip4 wlan0 || ip4 eth0; do sleep 0.2; done
  retour "sortie du mode avion"
  until ip4 wlan0; do sleep 0.2; done; sleep 2
done
