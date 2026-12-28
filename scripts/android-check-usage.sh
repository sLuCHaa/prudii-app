#!/usr/bin/env bash
# Prueft die usage.txt von R8 (was der verkleinerte Build entfernt hat): ein entferntes Feld der App, das Listener,
# Callback, Observer oder Receiver heisst, ist fast immer ein Objekt, das nur ueber diese Referenz am Leben bleibt
# (SharedPreferences, Broadcast- und Netzwerk-Callbacks halten es schwach). Dann wirkt es im Release-Build nicht mehr.
# Aufruf: android-check-usage.sh <pfad/zu/usage.txt>
set -uo pipefail
file="${1:?usage.txt fehlt}"
[[ -s "$file" ]] || { echo "usage.txt fehlt oder ist leer: $file" >&2; exit 2; }
# Kopfzeile einer Klasse: ohne Einrueckung, mit Doppelpunkt. Felder haben keine Klammer und keine Zeilennummern.
found=$(awk '
  /^[^ \t]/ { cls = $0; sub(/:$/, "", cls); next }
  cls ~ /^com\.prudii\./ && $0 !~ /\(/ && NF >= 2 {
    name = tolower($NF)
    if (name ~ /(listener|callback|observer|receiver)/) print cls ": " $0
  }
' "$file")
if [[ -n "$found" ]]; then
  echo "R8 hat Felder entfernt, die einen Listener, Callback, Observer oder Receiver halten:" >&2
  echo "$found" >&2
  echo "Entweder die Referenz wirklich nutzen oder eine -keep-Regel in android/app/proguard-rules.pro setzen." >&2
  exit 1
fi
echo "usage.txt: keine entfernten Listener-, Callback-, Observer- oder Receiver-Felder"
