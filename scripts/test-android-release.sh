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

# --- Jeder Android-Release ist Vorabversion und nie Latest; das Manifest kommt zuletzt.
flat=$(sed -e ':a' -e '/\\$/N; s/\\\n *//; ta' "$workflow")
creates=$(grep -E 'gh release (create|edit)' <<<"$flat")
[[ $(wc -l <<<"$creates") -ge 3 ]] || bad everyAndroidReleaseIsPrerelease
bare=$(grep -vE -- '--prerelease' <<<"$creates"; grep -vE -- '--latest=false' <<<"$creates")
[[ -z "$bare" ]] && ok everyAndroidReleaseIsPrerelease || bad everyAndroidReleaseIsPrerelease
stable=$(grep -E 'gh release (create|upload) android-stable' <<<"$flat")
[[ $(grep -c 'android-latest.json' <<<"$stable") == 1 && $(tail -n1 <<<"$stable") == *android-latest.json* ]] \
  && ok manifestIsUploadedLast || bad manifestIsUploadedLast
grep -q 'android-verify-published.sh' "$workflow" && ok publicAddressesAreChecked || bad publicAddressesAreChecked
grep -q 'environment: android-release' "$workflow" && ok buildRunsInEnvironment || bad buildRunsInEnvironment
grep -q 'release-notes/\$NAME' "$workflow" && grep -q 'notesByLanguage' "$workflow" && grep -q -- '--argjson size' "$workflow" \
  && ok manifestHasNotesAndSize || bad manifestHasNotesAndSize
grep -q 'mapping.txt' "$workflow" && ok mappingIsKept || bad mappingIsKept
# Ein Release ohne en.txt bricht ab, der Probelauf nicht.
awk '/en.txt fehlt. Ohne/{f=1} END{exit !f}' "$workflow" && ok releaseNeedsEnglishNotes || bad releaseNeedsEnglishNotes
# Desktop-Tags (v*) starten den Android-Ablauf nicht, android-v* startet den Desktop-Ablauf nicht.
[[ $(grep -A1 '^  push:' "$workflow" | grep -c "tags: \['android-v\*'\]") == 1 ]] && ok androidStartsOnlyOnAndroidTags || bad androidStartsOnlyOnAndroidTags
grep -A2 '^  push:' ../.github/workflows/release.yml | grep -q "'v\*'" && ok desktopStartsOnlyOnDesktopTags || bad desktopStartsOnlyOnDesktopTags
case android-v1.2.3 in v*) bad androidTagIsNotDesktopTag ;; *) ok androidTagIsNotDesktopTag ;; esac
# release.yml und src-tauri bleiben gegenueber main unveraendert (ohne origin/main nicht pruefbar).
if base=$(git merge-base HEAD origin/main 2>/dev/null); then
  git diff --quiet "$base" HEAD -- ../.github/workflows/release.yml ../src-tauri && ok releaseYmlUntouched || bad releaseYmlUntouched
else
  echo "skip releaseYmlUntouched (origin/main fehlt)"
fi

# --- android-latest-check.sh mit Fake-gh und Fake-curl ($LATEST_JSON: Inhalt von latest.json, FAIL: Abruf scheitert)
export GH_REPO=test/test
LATEST_JSON='{"version":"1.2.2"}'
curl() { [[ $LATEST_JSON != FAIL ]] && echo "$LATEST_JSON"; }
export -f curl
export LATEST_JSON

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
fake v1.2.2
LATEST_JSON=FAIL ./android-latest-check.sh >/dev/null 2>&1 && bad latestJsonMissingFails || ok latestJsonMissingFails
LATEST_JSON='{"notes":"x"}' ./android-latest-check.sh >/dev/null 2>&1 && bad latestJsonWithoutVersionFails || ok latestJsonWithoutVersionFails
LATEST_JSON='{"version":""}' ./android-latest-check.sh >/dev/null 2>&1 && bad latestJsonEmptyVersionFails || ok latestJsonEmptyVersionFails
[[ ! -s "$deleted" ]] && ok latestJsonProblemDeletesNothing || bad latestJsonProblemDeletesNothing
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
unset -f curl gh

# --- android-verify-published.sh mit Dateiadressen
pub=$(mktemp -d)
urlpub=$(cygpath -m "$pub" 2>/dev/null || echo "$pub") # curl unter Windows kennt /tmp nicht
printf 'apk-inhalt' > "$pub/stable.apk"; cp "$pub/stable.apk" "$pub/versioned.apk"
good=$(sha256sum "$pub/stable.apk" | cut -d' ' -f1)
manifest() { printf '{"versionCode":%s,"versionName":"1.2.3","url":"file://%s","sha256":"%s"}' "$1" "$urlpub/versioned.apk" "$2" > "$pub/m.json"; }
check() { RETRIES=0 ./android-verify-published.sh "file://$urlpub/m.json" "file://$urlpub/stable.apk" 10203 >/dev/null 2>&1; }
manifest 10203 "$good"; check && ok publishedMatches || bad publishedMatches
manifest 10202 "$good"; check && bad publishedWrongCodeFails || ok publishedWrongCodeFails
manifest 10203 "$(printf 'x%.0s' {1..64})"; check && bad publishedWrongShaFails || ok publishedWrongShaFails
manifest 10203 "$good"; printf 'anders' > "$pub/versioned.apk"; check && bad publishedVersionedApkDiffersFails || ok publishedVersionedApkDiffersFails
rm -f "$pub/m.json"; check && bad publishedNoManifestFails || ok publishedNoManifestFails
rm -rf "$pub"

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

# --- android-check-usage.sh: entfernte Felder mit Listener & Co. in com.prudii brechen den Lauf
usage=$(mktemp)
cat > "$usage" <<'EOF'
androidx.foo.Bar:
    java.lang.Object listener
com.prudii.mail.Plain:
    int count
    12:12:void onReceiver(java.lang.Object)
com.prudii.mail.RemovedWhole
EOF
./android-check-usage.sh "$usage" >/dev/null 2>&1 && ok usageCleanPasses || bad usageCleanPasses
cat > "$usage" <<'EOF'
com.prudii.mail.AppSettings:
    android.content.SharedPreferences$OnSharedPreferenceChangeListener listener
EOF
./android-check-usage.sh "$usage" >/dev/null 2>&1 && bad usageRemovedListenerFails || ok usageRemovedListenerFails
for name in changeCallback netObserver mailReceiver; do
  printf 'com.prudii.mail.X:\n    java.lang.Object %s\n' "$name" > "$usage"
  ./android-check-usage.sh "$usage" >/dev/null 2>&1 && bad "usageRemoved $name fails" || ok "usageRemoved $name fails"
done
: > "$usage"
./android-check-usage.sh "$usage" >/dev/null 2>&1 && bad usageEmptyFails || ok usageEmptyFails
rm -f "$usage"
exit $fail
