#!/usr/bin/env bash
# Prueft die Signatur einer APK mit apksigner.
# Aufruf: android-verify-apk.sh <apk> unsigned|signed [erwarteter SHA-256 des Zertifikats]
set -uo pipefail
apk="${1:?apk}"; want="${2:?unsigned|signed}"; cert="${3:-}"
signer="${APKSIGNER:-apksigner}"
if ! command -v "$signer" >/dev/null 2>&1; then
  sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  signer=$(ls "$sdk"/build-tools/*/apksigner "$sdk"/build-tools/*/apksigner.bat 2>/dev/null | sort -V | tail -n1 || true)
  [[ -n "$signer" ]] || { echo "apksigner nicht gefunden" >&2; exit 2; }
fi
out=$("$signer" verify --print-certs "$apk" 2>&1); rc=$?
case "$want" in
  unsigned)
    if (( rc == 0 )); then echo "APK ist signiert, erwartet: nicht signiert" >&2; exit 1; fi
    echo "nicht signiert (wie erwartet)";;
  signed)
    (( rc == 0 )) || { echo "Signatur ungueltig: $out" >&2; exit 1; }
    got=$(printf '%s\n' "$out" | sed -n 's/.*certificate SHA-256 digest: *//p' | head -n1 | tr -d ':' | tr 'A-F' 'a-f')
    if [[ -n "$cert" ]]; then
      want_c=$(printf '%s' "$cert" | tr -d ': ' | tr 'A-F' 'a-f')
      [[ "$got" == "$want_c" ]] || { echo "Zertifikat $got passt nicht zu $want_c" >&2; exit 1; }
    fi
    echo "signiert, Zertifikat $got";;
  *) echo "unsigned|signed" >&2; exit 2;;
esac
