#!/usr/bin/env bash
# Tests fuer die Release-Skripte, ohne Netz (gh wird durch eine Funktion ersetzt).
# Der echte Lauf gegen ein Test-Repo (workflow_dispatch, dry_run=false) steht noch aus.
set -uo pipefail
cd "$(dirname "$0")"
fail=0
ok()  { echo "ok   $1"; }
bad() { echo "FAIL $1"; fail=1; }

# --- android-version.sh
[[ $(SKIP_RISE_CHECK=1 ./android-version.sh android-v1.2.3) == 10203 ]] && ok versionCodeFromTag || bad versionCodeFromTag
[[ $(CURRENT_VERSION_CODE=10202 ./android-version.sh 1.2.3) == 10203 ]] && ok versionCodeMayRise || bad versionCodeMayRise
CURRENT_VERSION_CODE=10203 ./android-version.sh 1.2.3 >/dev/null 2>&1 && bad versionCodeMustRise || ok versionCodeMustRise
./android-version.sh 1.2 >/dev/null 2>&1 && bad versionRejectsShort || ok versionRejectsShort
for v in 1.08.0 1.010.0 01.2.3 210000.0.0 1.100.0 0.0.0; do
  SKIP_RISE_CHECK=1 ./android-version.sh "$v" >/dev/null 2>&1 && bad "versionRejects $v" || ok "versionRejects $v"
done

# Fake-gh: $VIEW ist die Fehlermeldung von "release view" (leer: vorhanden), $JSON der Inhalt des Manifests.
gh() {
  case "$2" in
    view) [[ -z "$VIEW" ]] || { echo "$VIEW" >&2; return 1; } ;;
    download) [[ -n "$JSON" ]] || return 1; echo "$JSON" ;;
  esac
}
export -f gh
rise() { VIEW="$1" JSON="$2" ./android-version.sh 1.2.3 2>/dev/null; }
[[ $(rise "release not found" "") == 10203 ]] && ok firstReleaseNeedsNoStable || bad firstReleaseNeedsNoStable
[[ $(rise "" '{"versionCode": 10202}') == 10203 ]] && ok risesOverStable || bad risesOverStable
rise "" '{"versionCode": 10203}' >/dev/null && bad mustRiseOverStable || ok mustRiseOverStable
rise "error connecting to api.github.com" "" >/dev/null && bad unreachableStableStops || ok unreachableStableStops
rise "" "" >/dev/null && bad missingManifestStops || ok missingManifestStops
rise "" '{}' >/dev/null && bad manifestWithoutCodeStops || ok manifestWithoutCodeStops

# --- android-release.yml: Texte aus dem Tag gehen nie durch GITHUB_OUTPUT, ein neuer Tag zeigt auf den gebauten Stand.
workflow=../.github/workflows/android-release.yml
grep -q 'notes<<' "$workflow" && bad notesStayOutOfOutput || ok notesStayOutOfOutput
grep -q 'gh release create "$TAG".*--target "$GITHUB_SHA"' "$workflow" && ok releaseTargetsBuiltCommit || bad releaseTargetsBuiltCommit
# Der Probelauf ohne Tag-Eingabe braucht eine Version, die sich bauen laesst.
default=$(sed -n "s/^ *TAG: .*'\(android-v[^']*\)' }}$/\1/p" "$workflow")
SKIP_RISE_CHECK=1 ./android-version.sh "$default" >/dev/null 2>&1 && ok dryRunDefaultTagBuilds || bad dryRunDefaultTagBuilds

unset -f gh

# --- android-latest-check.sh mit Fake-gh
export GH_REPO=test/test
export -f 2>/dev/null
fake() { # $1 = tag, das "Latest" meldet
  eval "gh() { if [[ \$1 == api ]]; then echo '$1'; else echo \"gh \$*\" >> \"$deleted\"; fi; }"
  export -f gh
}
deleted=$(mktemp)
fake android-v1.2.3
DELETE_TAG=android-v1.2.3 ./android-latest-check.sh >/dev/null 2>&1 && bad latestCheckFailsWhenAndroidIsLatest \
  || { grep -q "release delete android-v1.2.3" "$deleted" && ok latestCheckFailsWhenAndroidIsLatest || bad latestCheckDeletes; }
: > "$deleted"
fake v1.2.2
./android-latest-check.sh >/dev/null 2>&1 && ok latestCheckPassesForDesktopTag || bad latestCheckPassesForDesktopTag
[[ ! -s "$deleted" ]] && ok latestCheckKeepsRelease || bad latestCheckKeepsRelease
rm -f "$deleted"
exit $fail
