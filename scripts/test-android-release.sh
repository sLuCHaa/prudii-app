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
