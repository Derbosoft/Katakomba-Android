#!/usr/bin/env python3
"""Failles connues de Go et de wireguard-go qui atteignent wg/ sur Android.

    outils/failles.py      après outils/natif.sh (il installe Go) ; en ligne

govulncheck suit les appels ; il signale aussi ce qui ne touche que Windows ou
macOS, écarté ici d'après la fiche de la faille.  Code 1 s'il en reste.
"""
import json, os, re, subprocess, sys

VERSION = "v1.11.0"       # de govulncheck ; sommes vérifiées par sum.golang.org
RACINE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GO = re.search(r"^GO=(.+)$", open(f"{RACINE}/outils/natif.sh").read(), re.M)[1]
CACHE, NDK = f"{RACINE}/.cache", os.environ["ANDROID_NDK_ROOT"]
go = f"{CACHE}/go-{GO}/bin"
env = {**os.environ, "PATH": f"{go}:{os.environ['PATH']}", "GOPATH": f"{CACHE}/gopath", "GOCACHE": f"{CACHE}/gocache",
       "GOFLAGS": "-modcacherw", "GOBIN": f"{CACHE}/outils"}
# L'outil demande un Go plus récent que le nôtre : pour lui seul.
subprocess.run(["go", "install", f"golang.org/x/vuln/cmd/govulncheck@{VERSION}"], env={**env, "GOTOOLCHAIN": "auto"}, check=True)
clang = f"{NDK}/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
r = subprocess.run([f"{CACHE}/outils/govulncheck", "-format", "json", "./..."], cwd=f"{RACINE}/wg", capture_output=True, text=True,
                   env={**env, "GOTOOLCHAIN": "local", "GOOS": "android", "GOARCH": "arm64", "CGO_ENABLED": "1", "CC": clang})
if r.returncode: sys.exit(f"govulncheck : {r.stderr}")
fiches, atteintes, config, lu, i = {}, set(), {}, json.JSONDecoder(), 0
while i < len(r.stdout.rstrip()):
    m, i = lu.raw_decode(r.stdout, i)
    while i < len(r.stdout) and r.stdout[i].isspace(): i += 1
    config = m.get("config", config)
    if "osv" in m: fiches[m["osv"]["id"]] = m["osv"]
    # « function » : le code appelle vraiment la fonction en cause.
    if "finding" in m and m["finding"]["trace"][0].get("function"): atteintes.add(m["finding"]["osv"])
if config.get("go_version") != f"go{GO}" or not fiches: sys.exit(f"contrôle non valable : {config}")


def systemes(fiche):
    """Ceux que la faille touche ; vide : tous."""
    imports = [x for a in fiche["affected"] for x in a.get("ecosystem_specific", {}).get("imports", [])]
    return set() if any(not x.get("goos") for x in imports) else {s for x in imports for s in x["goos"]}


reste = 0
for f in sorted(atteintes):
    s = systemes(fiches[f])
    ecartee = bool(s) and not s & {"android", "linux"}
    reste += not ecartee
    print(f"{f} {'écartée, ' + ', '.join(sorted(s)) if ecartee else 'À CORRIGER'} : {fiches[f].get('summary', '')}")
print(f"go {GO}, base du {config.get('db_last_modified')} : {len(fiches)} fiches lues, {len(atteintes)} atteintes, {reste} à corriger")
sys.exit(reste > 0)
