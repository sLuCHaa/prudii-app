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
# Microsoft-Anmeldung (nur bei "signed"): msauth-Adresse der APK gegen Paketname und SHA-1 des Zertifikats.
aapt="${AAPT2:-aapt2}"
if ! command -v "$aapt" >/dev/null 2>&1; then
  sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  aapt=$(ls "$sdk"/build-tools/*/aapt2 "$sdk"/build-tools/*/aapt2.exe 2>/dev/null | sort -V | tail -n1 || true)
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
    sha1=$(printf '%s\n' "$out" | sed -n 's/.*certificate SHA-1 digest: *//p' | head -n1 | tr -d ':' | tr 'A-F' 'a-f')
    [[ -n "$sha1" ]] || { echo "SHA-1 des Zertifikats nicht lesbar" >&2; exit 1; }
    [[ -n "$aapt" ]] || { echo "aapt2 nicht gefunden" >&2; exit 2; }
    want_hash=$(printf "$(printf '%s' "$sha1" | sed 's/../\\x&/g')" | base64)
    pkg=$("$aapt" dump packagename "$apk" 2>/dev/null | head -n1 | tr -d '\r')
    # Adresse aus dem Eintrag mit Schema msauth: "<host> <path>"
    msal=$("$aapt" dump xmltree --file AndroidManifest.xml "$apk" 2>/dev/null | tr -d '\r' | awk '
      function val(l) { sub(/^[^"]*"/, "", l); sub(/".*$/, "", l); return l }
      function flush() { if (scheme == "msauth") print host " " path; host = ""; path = ""; scheme = "" }
      /E: data/ { flush(); next }
      /E: / { flush(); next }
      /android:host\(/ { host = val($0) }
      /android:path\(/ { path = val($0) }
      /android:scheme\(/ { scheme = val($0) }
      END { flush() }')
    [[ -n "$pkg" ]] || { echo "Paketname der APK nicht lesbar" >&2; exit 1; }
    [[ -n "$msal" ]] || { echo "Keine msauth-Adresse in der APK" >&2; exit 1; }
    [[ "$msal" != *$'\n'* ]] || { echo "Mehrere msauth-Adressen in der APK" >&2; exit 1; }
    msal_host=${msal%% *}; msal_path=${msal#* }
    [[ "$msal_path" == "/" || -z "$msal_path" ]] && { echo "msauth-Hash fehlt (prudii.releaseSignatureHash leer?)" >&2; exit 1; }
    [[ "$msal_host" == "$pkg" ]] || { echo "msauth-Adresse $msal_host gehoert nicht zu $pkg" >&2; exit 1; }
    [[ "$msal_path" == "/$want_hash" ]] || { echo "msauth-Hash $msal_path passt nicht zum Zertifikat (erwartet /$want_hash)" >&2; exit 1; }
    echo "signiert, Zertifikat $got, msauth://$msal_host$msal_path";;
  *) echo "unsigned|signed" >&2; exit 2;;
esac
