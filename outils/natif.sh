#!/usr/bin/env bash
# Prépare les binaires natifs d'une architecture dans app/src/main/jniLibs :
#   libTor.so     Tor pour Android, binaire officiel du Tor Project (somme figée)
#   libpontwg.so  le pont WireGuard → Tor de Katakomba, compilé ici
#   libportetor.so  « Tor seul », sans VPN (porte/), compilé ici
#   libwg-go.so   wireguard-go et sa traduction d'adresses (wg/), compilé ici
# Les trois premiers sont des exécutables ; Android n'installe et ne laisse lancer que les
# fichiers nommés lib*.so.
#
#   outils/natif.sh {arm64-v8a|x86_64}
set -euo pipefail
cd "$(dirname "$0")/.."
. outils/env.sh

TOR_VERSION=16.0.4
API=26
case "${1:-}" in
  arm64-v8a) cible=aarch64-linux-android; arch=aarch64; goarch=arm64
             somme=b2f633359e1484912cd4edf5ea1290aebb0a9f3f1993f4efcf73cb8fe3e9b9b0 ;;
  x86_64)    cible=x86_64-linux-android; arch=x86_64; goarch=amd64
             somme=012130ae0cdc85ac53447e2b0b27741622a3472406e831ffebf4f4deab0b7e46 ;;
  *) echo "usage : $0 {arm64-v8a|x86_64}" >&2; exit 2 ;;
esac
sortie="app/src/main/jniLibs/$1"
mkdir -p "$sortie" .cache

archive=".cache/tor-expert-bundle-android-$arch-$TOR_VERSION.tar.gz"
[ -f "$archive" ] || curl -fsS --proto '=https' -o "$archive" \
  "https://archive.torproject.org/tor-package-archive/torbrowser/$TOR_VERSION/${archive#.cache/}"
echo "$somme  $archive" | sha256sum -c --quiet
tar xzOf "$archive" tor/libTor.so > "$sortie/libTor.so"
# Pays des relais, pour exclure des pays de sortie.
mkdir -p app/src/main/assets
tar xzOf "$archive" data/geoip > app/src/main/assets/geoip

llvm="$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin"
export PATH="$llvm:$PATH"
c=${cible//-/_}; C=${c^^}
# Sans chemin : OpenSSL inscrit sa ligne de compilation dans le binaire, et
# Rust les chemins de ses sources.  Ceux de ce PC ne regardent personne.
export "CC_$c=$cible$API-clang" "AR_$c=llvm-ar" "RANLIB_$c=llvm-ranlib"
export RUSTFLAGS="--remap-path-prefix=$CARGO_HOME=/cargo --remap-path-prefix=$RUSTUP_HOME=/rustup --remap-path-prefix=$PWD=/src"
export "CARGO_TARGET_${C}_LINKER=$llvm/$cible$API-clang"
construire() { # dossier, programme, nom dans l'APK
  (cd "$1" && cargo build -q --release --locked --target "$cible" --target-dir "target/$abi")
  cp "$1/target/$abi/$cible/release/$2" "$sortie/$3"
}
abi=$1
construire pont pont-wg libpontwg.so
construire porte porte-tor libportetor.so

# Go, à la version de wireguard-android, avec sa retouche : l'horloge de Go
# s'arrête pendant la veille, et les sessions WireGuard y survivraient.
GO=1.24.3
go="$PWD/.cache/go-$GO"
if [ ! -f "$go/pret" ]; then
  archive=".cache/go$GO.linux-amd64.tar.gz"
  [ -f "$archive" ] || curl -fsSL --proto '=https' -o "$archive" "https://dl.google.com/go/${archive#.cache/}"
  echo "3333f6ea53afa971e9078895eaa4ac7204a8c6b5c68c10e6bc9a33e8e391bdd8  $archive" | sha256sum -c --quiet
  rm -rf "$go"; mkdir "$go"
  tar xzf "$archive" -C "$go" --strip-components=1
  patch -s -p1 -f -N -r- -d "$go" < wg/goruntime-boottime-over-monotonic.diff
  touch "$go/pret"
fi
(
  export PATH="$go/bin:$PATH" GOPATH="$PWD/.cache/gopath" GOCACHE="$PWD/.cache/gocache"
  export GOTOOLCHAIN=local GOFLAGS="-modcacherw -mod=readonly"
  cd wg
  go vet ./traduction
  go test ./traduction
  # Pages de 16 Ko : Android 15 et suivants.
  CC="$cible$API-clang" CGO_ENABLED=1 GOOS=android GOARCH=$goarch \
  CGO_LDFLAGS="-O2 -g -Wl,-soname=libwg-go.so -Wl,--build-id=none -Wl,-z,max-page-size=16384" \
    go build -trimpath -buildvcs=false -buildmode c-shared -ldflags="-s -w -buildid=" \
      -o "../$sortie/libwg-go.so" .
)
rm -f "$sortie/libwg-go.h"
chmod 755 "$sortie"/lib*.so
if grep -aq "$HOME" "$sortie"/lib{pontwg,portetor,wg-go}.so; then
  echo "un programme contient encore des chemins de ce PC" >&2; exit 1
fi
ls -l "$sortie"
