#!/usr/bin/env bash
# Module boundaries of docs/design/10-architecture.md section 3.1 and fixture hygiene of section 15.2.
set -euo pipefail
cd "$(dirname "$0")/.."
fail=0

report() { # report <description> <hits>
  if [[ -n "$2" ]]; then
    echo "boundary violation: $1" >&2
    echo "  ${2//$'\n'/$'\n'  }" >&2
    fail=1
  fi
}

# Tracked and new files, so that a violation shows before it is committed.
files() { git ls-files --cached --others --exclude-standard -- "$@" | while read -r f; do [[ -f "$f" ]] && echo "$f"; done; }

mapfile -t sources < <(files '*.scala')
if [[ "${#sources[@]}" -eq 0 ]]; then echo "no Scala sources found" >&2; exit 1; fi

deny() { # deny <pattern> <description> <allowed path regex>; imports and fully qualified uses, not comments
  report "$2" "$(grep -nHE "(^|[^A-Za-z0-9_.])$1" "${sources[@]}" |
    grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|/?\*|package )' | grep -vE "$3" || true)"
}

deny 'picocli\.' 'picocli outside cli/' '^cli/'
deny 'io\.worxbend\.tui\.' 'Glyphora outside uikit/, tui/ and cli/' '^(uikit|tui|cli)/'
deny 'org\.eclipse\.paho\.' 'Paho outside protocol/' '^protocol/'
deny 'org\.apache\.commons\.net\.' 'Commons Net outside protocol/' '^protocol/'
deny 'com\.typesafe\.config\.' 'Typesafe Config outside config/' '^config/'
deny '(javax\.imageio|java\.awt)\.' 'AWT or ImageIO outside desktop/' '^desktop/'
deny 'io\.worxbend\.bambu\.(protocol|config|cli)([^A-Za-z0-9_]|$)' \
  'protocol, config or cli used by core, sim, uikit or tui' '^(protocol|config|cli|app|desktop)/'
# 20-cli section 9.6: these bypass the writers of AppContext
deny '(Console\.print|Prompt\.)' 'Console.print or Prompt in cli/ outside SetupCmd and Tty' \
  '^(uikit|tui)/|^cli/.*/(SetupCmd|Tty)\.scala:'

# Nor in any other text file, except for the simulator's and the documents' `030XXXXXXXXXXXX`.
mapfile -t texts < <(files ':!*/test/resources/*' ':!mill')
report 'serial number in a tracked file' \
  "$(grep -noHIE '\b0[0-9A-Z]{14}\b' "${texts[@]}" | grep -vE ':(03SIM[0-9]{10}|030XXXXXXXXXXXX)$' || true)"
report 'private address in a tracked file' \
  "$(grep -noHIE '\b(10(\.[0-9]{1,3}){3}|192\.168(\.[0-9]{1,3}){2}|172\.(1[6-9]|2[0-9]|3[01])(\.[0-9]{1,3}){2})\b' \
    "${texts[@]}" || true)"

# No real serial, private address or access code in fixtures and goldens. The simulator serial is the only exception.
mapfile -t fixtures < <(files '*/test/resources/*')
if [[ "${#fixtures[@]}" -gt 0 ]]; then
  report 'serial number in a fixture' \
    "$(grep -noHIE '\b0[0-9A-Z]{14}\b' "${fixtures[@]}" | grep -v ':03SIM0000000000$' || true)"
  report 'private address in a fixture' \
    "$(grep -noHIE '\b(10(\.[0-9]{1,3}){3}|192\.168(\.[0-9]{1,3}){2}|172\.(1[6-9]|2[0-9]|3[01])(\.[0-9]{1,3}){2})\b' \
      "${fixtures[@]}" || true)"
  report 'value of "sn" in a fixture that is neither the simulator serial nor <SERIAL>' \
    "$(grep -noHIE '"sn" *: *"[^"]*"' "${fixtures[@]}" | grep -vE '"(03SIM0000000000|<SERIAL>|)"$' || true)"
  # Reports carry addresses as a little-endian integer; 16908480 is the documentation address 192.0.2.1.
  report 'packed address in a fixture (write 16908480)' \
    "$(grep -noHIE '"ip" *: *("-?[0-9]+"|-?[0-9]+)' "${fixtures[@]}" | grep -vE ': *"?(0|16908480)"?$' || true)"
  report 'access code in a fixture' \
    "$(grep -niHIE 'access.{0,20}\b[0-9a-z]{8}\b' "${fixtures[@]}" || true)"
fi

if [[ "${fail}" -eq 0 ]]; then echo "boundaries ok (${#sources[@]} sources, ${#fixtures[@]} fixtures)"; fi
exit "${fail}"
