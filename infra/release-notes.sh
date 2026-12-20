#!/usr/bin/env bash
# Vypíše novinky jedné verze z ReleaseNotes.kt jako text vydání na GitHubu.
set -euo pipefail
version=${1:?Chybí verze, například 0.8.0}
notes=$(dirname "$0")/../app/src/main/java/cz/hnizdil/callrecorder/ui/settings/ReleaseNotes.kt
news=$(awk -v start="\"$version\", LocalDate" '
    index($0, start) { on = 1; sub(/.*LocalDate.of\([^)]*\),?/, "") }
    on && /^    \),/ { exit }
    on { while (match($0, /"[^"]*"/)) { print "- " substr($0, RSTART + 1, RLENGTH - 2); $0 = substr($0, RSTART + RLENGTH) } }
' "$notes")
[ -n "$news" ] || { echo "Verze $version v ReleaseNotes.kt není." >&2; exit 1; }
cat <<TEXT
## Co je nového

$news

## Instalace

Otevřete tuto stránku v telefonu s Androidem 14 nebo novějším, stáhněte **call-recorder.apk** a klepněte na něj. Když už aplikaci máte, jen se aktualizuje a data zůstanou.
TEXT
