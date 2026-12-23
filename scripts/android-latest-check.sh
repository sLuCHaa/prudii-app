#!/usr/bin/env bash
# Prueft, dass "Latest" ein Desktop-Tag (v...) ist, nie ein android-Tag.
# Bei Fehler wird (mit DELETE_TAG=<tag>) der eben angelegte Release geloescht.
# Aufruf: android-latest-check.sh   (GH_REPO gesetzt; "gh" kann eine Funktion sein)
set -uo pipefail
latest=$(gh api "repos/${GH_REPO:?GH_REPO}/releases/latest" --jq .tag_name) || latest=""
if [[ "$latest" == v* ]]; then
  echo "Latest ist $latest (Desktop), in Ordnung"
  exit 0
fi
echo "FEHLER: Latest ist '$latest', erwartet ein Tag mit v" >&2
if [[ -n "${DELETE_TAG:-}" ]]; then
  gh release delete "$DELETE_TAG" --yes --cleanup-tag || true
fi
exit 1
