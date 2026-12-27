#!/usr/bin/env bash
# Prueft, dass "Latest" ein Desktop-Tag (v...) ist, nie ein android-Tag, und dass der
# Desktop-Updater (releases/latest/download/latest.json) noch eine Version findet.
# Geloescht wird (mit DELETE_TAG=<tag>) nur, wenn die Abfrage gelungen ist und Latest
# sicher kein v*-Tag ist. Bei Netz- oder Abfragefehlern bleibt alles stehen (Exit 1).
# Aufruf: android-latest-check.sh   (GH_REPO gesetzt; "gh" kann eine Funktion sein)
set -uo pipefail
if ! latest=$(gh api "repos/${GH_REPO:?GH_REPO}/releases/latest" --jq .tag_name); then
  echo "FEHLER: Latest konnte nicht abgefragt werden; nichts geloescht, bitte von Hand pruefen" >&2
  exit 1
fi
if [[ "$latest" == v* ]]; then
  echo "Latest ist $latest (Desktop), in Ordnung"
  # Geloescht wird hier nichts: Ein fehlendes latest.json liegt nicht am Android-Release.
  if ! json=$(curl -fsSL --retry 3 --retry-all-errors "https://github.com/$GH_REPO/releases/latest/download/latest.json") \
     || ! jq -e '.version | strings | length > 0' <<<"$json" >/dev/null 2>&1; then
    echo "FEHLER: releases/latest/download/latest.json ist nicht lesbar oder ohne Version" >&2
    exit 1
  fi
  exit 0
fi
echo "FEHLER: Latest ist '$latest', erwartet ein Tag mit v" >&2
if [[ -n "$latest" && -n "${DELETE_TAG:-}" ]]; then
  gh release delete "$DELETE_TAG" --yes --cleanup-tag || true
fi
exit 1
