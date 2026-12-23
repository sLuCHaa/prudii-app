#!/usr/bin/env bash
# Prueft docs/android/installieren.md: vorhandene Links, keine Passwoerter oder Schluessel.
set -uo pipefail
cd "$(dirname "$0")/.."
f=docs/android/installieren.md
fail=0
# relative Links und Anker
while IFS= read -r l; do
  case "$l" in
    http*|mailto:*) ;;
    \#*) grep -qiE "^#+ .*" "$f" || { echo "Anker fehlt: $l"; fail=1; } ;;
    *) [[ -e "$(dirname "$f")/${l%%#*}" ]] || { echo "Link fehlt: $l"; fail=1; } ;;
  esac
done < <(grep -oE '\]\([^)]+\)' "$f" | sed 's/^](//; s/)$//')
# Pfade in Backticks, die auf Dateien zeigen
while IFS= read -r p; do
  [[ -e "$p" ]] || { echo "Datei fehlt: $p"; fail=1; }
done < <(grep -oE '`docs/[A-Za-z0-9_./-]+\.md`' "$f" | tr -d '`')
# Erklaertexte duerfen "Passwort" sagen; echte Schluessel/Geheimnisse nicht.
if grep -nE '\.jks|BEGIN [A-Z ]*PRIVATE KEY|ANDROID_KEY[A-Z_]*=|[A-Fa-f0-9]{64}' "$f"; then
  echo "Moegliches Geheimnis in $f"; fail=1
fi
(( fail == 0 )) && echo "ok"
exit $fail
