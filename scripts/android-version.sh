#!/usr/bin/env bash
# Rechnet versionCode aus X.Y.Z (X*10000 + Y*100 + Z) und prueft, dass er steigt.
# Aufruf: android-version.sh <X.Y.Z|android-vX.Y.Z>   -> gibt versionCode aus.
# Die Pruefung gegen android-stable laeuft mit CURRENT_VERSION_CODE (Zahl) oder, wenn
# nicht gesetzt und gh da ist, aus android-latest.json im Release android-stable.
# SKIP_RISE_CHECK=1 laesst die Pruefung aus (nur Bauversuch, kein Release).
set -euo pipefail

v="${1:-}"
v="${v#android-v}"
if ! [[ "$v" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]]; then
  echo "Version muss X.Y.Z sein (bekam: '$v')" >&2
  exit 2
fi
x=${BASH_REMATCH[1]} y=${BASH_REMATCH[2]} z=${BASH_REMATCH[3]}
if (( y > 99 || z > 99 )); then
  echo "Minor und Patch duerfen höchstens 99 sein" >&2
  exit 2
fi
code=$(( x * 10000 + y * 100 + z ))

if [[ "${SKIP_RISE_CHECK:-}" != "1" ]]; then
  current="${CURRENT_VERSION_CODE:-}"
  if [[ -z "$current" ]] && command -v gh >/dev/null 2>&1; then
    # Kein Release android-stable (erster Lauf): nichts zum Vergleichen.
    if json=$(gh release download android-stable -p android-latest.json -O - 2>/dev/null); then
      current=$(printf '%s' "$json" | sed -n 's/.*"versionCode"[^0-9]*\([0-9][0-9]*\).*/\1/p' | head -n1)
    fi
  fi
  if [[ -n "$current" ]] && (( code <= current )); then
    echo "versionCode $code ist nicht groesser als der veroeffentlichte $current" >&2
    exit 1
  fi
fi
echo "$code"
