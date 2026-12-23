#!/usr/bin/env bash
# Rechnet versionCode aus X.Y.Z (X*10000 + Y*100 + Z) und prueft, dass er steigt.
# Aufruf: android-version.sh <X.Y.Z|android-vX.Y.Z>   -> gibt versionCode aus.
# Die Pruefung gegen android-stable laeuft mit CURRENT_VERSION_CODE (Zahl) oder, wenn
# nicht gesetzt, aus android-latest.json im Release android-stable.
# SKIP_RISE_CHECK=1 laesst die Pruefung aus (nur Bauversuch, kein Release).
set -euo pipefail

v="${1:-}"
v="${v#android-v}"
# Ohne fuehrende Nullen: bash liest 010 sonst als Oktalzahl.
n='(0|[1-9][0-9]{0,5})'
if ! [[ "$v" =~ ^$n\.$n\.$n$ ]]; then
  echo "Version muss X.Y.Z sein, ohne fuehrende Nullen (bekam: '$v')" >&2
  exit 2
fi
x=${BASH_REMATCH[1]} y=${BASH_REMATCH[2]} z=${BASH_REMATCH[3]}
if (( x > 209999 || y > 99 || z > 99 )); then
  echo "Minor und Patch duerfen höchstens 99 sein, Major höchstens 209999" >&2
  exit 2
fi
code=$(( x * 10000 + y * 100 + z ))
if (( code == 0 )); then
  echo "0.0.0 geht nicht: Android verlangt einen versionCode ab 1" >&2
  exit 2
fi

if [[ "${SKIP_RISE_CHECK:-}" != "1" ]]; then
  current="${CURRENT_VERSION_CODE:-}"
  if [[ -z "$current" ]]; then
    if error=$(gh release view android-stable 2>&1 >/dev/null); then
      json=$(gh release download android-stable -p android-latest.json -O -) || {
        echo "android-latest.json im Release android-stable ist nicht lesbar" >&2
        exit 1
      }
      current=$(printf '%s' "$json" | sed -n 's/.*"versionCode"[^0-9]*\([0-9][0-9]*\).*/\1/p' | head -n1)
      if [[ -z "$current" ]]; then
        echo "android-latest.json hat keinen versionCode" >&2
        exit 1
      fi
    elif [[ "$error" != *"release not found"* ]]; then
      # Nur ein sicher fehlendes android-stable (erster Lauf) laesst nichts zum Vergleichen.
      echo "android-stable konnte nicht abgefragt werden: $error" >&2
      exit 1
    fi
  fi
  if [[ -n "$current" ]] && (( code <= current )); then
    echo "versionCode $code ist nicht groesser als der veroeffentlichte $current" >&2
    exit 1
  fi
fi
echo "$code"
