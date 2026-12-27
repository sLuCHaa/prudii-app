#!/usr/bin/env bash
# Laedt Manifest und APK ueber die oeffentlichen Adressen und prueft, dass sie zusammenpassen:
# versionCode wie erwartet, SHA-256 der festen APK und der Datei aus "url" wie im Manifest.
# Aufruf: android-verify-published.sh <manifest-url> <feste-apk-url> <erwarteter-versionCode>
set -uo pipefail
manifest_url=${1:?manifest-url}
stable_url=${2:?apk-url}
want_code=${3:?versionCode}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
get() { curl -fsSL --retry "${RETRIES:-5}" --retry-delay 5 --retry-all-errors -o "$2" "$1"; }

get "$manifest_url" "$tmp/manifest.json" || { echo "FEHLER: Manifest nicht lesbar: $manifest_url" >&2; exit 1; }
code=$(jq -r '.versionCode // empty' "$tmp/manifest.json")
sha=$(jq -r '.sha256 // empty' "$tmp/manifest.json")
url=$(jq -r '.url // empty' "$tmp/manifest.json")
if [[ "$code" != "$want_code" ]]; then
  echo "FEHLER: Manifest hat versionCode '$code', erwartet $want_code" >&2; exit 1
fi
if [[ -z "$sha" || -z "$url" ]]; then
  echo "FEHLER: Manifest ohne sha256 oder url" >&2; exit 1
fi
for address in "$stable_url" "$url"; do
  get "$address" "$tmp/apk" || { echo "FEHLER: APK nicht lesbar: $address" >&2; exit 1; }
  got=$(sha256sum "$tmp/apk" | cut -d' ' -f1)
  if [[ "$got" != "$sha" ]]; then
    echo "FEHLER: SHA-256 von $address ist $got, das Manifest sagt $sha" >&2; exit 1
  fi
done
echo "Oeffentliche Adressen in Ordnung (versionCode $code)"
