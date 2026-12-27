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
# Schreibrecht nur im Job publish: oben und im Bau-Job nur Lesen, genau ein contents: write.
[[ $(grep -c 'contents: write' "$workflow") == 1 ]] && ok oneWriteScope || bad oneWriteScope
awk '/^permissions:/{getline; print}' "$workflow" | grep -q 'contents: read' && ok topLevelReadOnly || bad topLevelReadOnly
awk '/^  build:/{b=1} /^  publish:/{b=0} b&&/contents: /' "$workflow" | grep -q 'contents: read' && ok buildReadOnly || bad buildReadOnly
awk '/^  publish:/{b=1} b&&/contents: write/{f=1} END{exit !f}' "$workflow" && ok publishWrites || bad publishWrites
awk '/^  publish:/{b=1} b&&/gradlew/{f=1} END{exit f}' "$workflow" && ok publishDoesNotBuild || bad publishDoesNotBuild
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
# Abfrage schlaegt fehl (Netz): nichts loeschen, trotzdem Fehler
: > "$deleted"
gh() { if [[ $1 == api ]]; then return 1; else echo "gh $*" >> "$deleted"; fi; }
export -f gh
DELETE_TAG=android-v1.2.3 ./android-latest-check.sh >/dev/null 2>&1 && bad latestCheckFailsOnQueryError || ok latestCheckFailsOnQueryError
[[ ! -s "$deleted" ]] && ok latestCheckKeepsReleaseOnQueryError || bad latestCheckKeepsReleaseOnQueryError
# Abfrage gelingt, liefert aber nichts: auch nichts loeschen
gh() { if [[ $1 == api ]]; then echo ""; else echo "gh $*" >> "$deleted"; fi; }
export -f gh
DELETE_TAG=android-v1.2.3 ./android-latest-check.sh >/dev/null 2>&1 && bad latestCheckFailsOnEmpty || ok latestCheckFailsOnEmpty
[[ ! -s "$deleted" ]] && ok latestCheckKeepsReleaseOnEmpty || bad latestCheckKeepsReleaseOnEmpty
rm -f "$deleted"

# --- android-verify-apk.sh: msauth-Adresse gegen Paketname und SHA-1 des Zertifikats (Fake-apksigner und -aapt2)
fakes=$(mktemp -d)
cat > "$fakes/apksigner" <<'EOS'
#!/usr/bin/env bash
echo "Signer #1 certificate SHA-256 digest: 00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"
echo "Signer #1 certificate SHA-1 digest: 000102030405060708090a0b0c0d0e0f10111213"
EOS
cat > "$fakes/aapt2" <<'EOS'
#!/usr/bin/env bash
# $MSAL_HOST und $MSAL_PATH bestimmen den Eintrag mit Schema msauth; PKG ist der Paketname.
if [[ $2 == packagename ]]; then echo "${PKG:-com.prudii.mail}"; exit 0; fi
echo "N: android=http://schemas.android.com/apk/res/android"
echo "  E: manifest (line=2)"
echo "    E: application (line=5)"
echo "      E: activity (line=9)"
echo "        E: intent-filter (line=12)"
echo "          E: data (line=14)"
echo "            A: http://schemas.android.com/apk/res/android:scheme(0x01010027)=\"https\" (Raw: \"https\")"
echo "          E: data (line=20)"
echo "            A: http://schemas.android.com/apk/res/android:host(0x01010028)=\"$MSAL_HOST\" (Raw: \"$MSAL_HOST\")"
[[ -z "$MSAL_PATH" ]] || echo "            A: http://schemas.android.com/apk/res/android:path(0x0101002a)=\"$MSAL_PATH\" (Raw: \"$MSAL_PATH\")"
echo "            A: http://schemas.android.com/apk/res/android:scheme(0x01010027)=\"msauth\" (Raw: \"msauth\")"
EOS
chmod +x "$fakes/apksigner" "$fakes/aapt2"
verify() { APKSIGNER="$fakes/apksigner" AAPT2="$fakes/aapt2" ./android-verify-apk.sh x.apk signed "$@" >/dev/null 2>&1; }
MSAL_HOST=com.prudii.mail MSAL_PATH=/AAECAwQFBgcICQoLDA0ODxAREhM= verify && ok msalHashMatches || bad msalHashMatches
MSAL_HOST=com.prudii.mail MSAL_PATH= verify && bad msalHashMissingFails || ok msalHashMissingFails
MSAL_HOST=com.prudii.mail MSAL_PATH=/ verify && bad msalHashEmptyFails || ok msalHashEmptyFails
MSAL_HOST=com.prudii.mail MSAL_PATH=/rF4QexrCgLtvcQ28wnVxyX6ZWh0= verify && bad msalHashOfTestKeyFails || ok msalHashOfTestKeyFails
MSAL_HOST=com.prudii.mail.debug MSAL_PATH=/AAECAwQFBgcICQoLDA0ODxAREhM= verify && bad msalHostOfOtherAppFails || ok msalHostOfOtherAppFails
rm -rf "$fakes"
exit $fail
