#!/usr/bin/env bash
# Consistency of the documents: the rules of docs/design/00-contracts.md section 7.
set -euo pipefail
shopt -s globstar nullglob
cd "$(dirname "$0")/.."
fail=0

report() { # report <description> <hits>
  if [[ -n "$2" ]]; then
    echo "docs: $1" >&2
    echo "  ${2//$'\n'/$'\n'  }" >&2
    fail=1
  fi
}

docs=(README.md CHANGELOG.md THIRD-PARTY-LICENSES/README.md CONTRIBUTING.md SECURITY.md CODE_OF_CONDUCT.md CLAUDE.md .github/*.md docs/**/*.md)

# Rule 1: retired names, above the review log and outside the glossary that lists them.
retired='PrinterSnapshot|CtlError|CliContext|CliDeps|UiBridge|CorePort|CameraDecoder|assess\(|DoublePress|ConnState'
retired+='|bambu printer |bambu print (start|pause|resume|stop)\b|profiles\.conf|ui\.json|current-profile'
retired+='|--require-ack|--allow-model-mismatch'
for doc in docs/design/*.md; do
  [[ "${doc}" == docs/design/00-contracts.md ]] && continue
  report 'retired name (docs/design/00-contracts.md section 3 has the replacement)' \
    "$(sed '/^## Review resolutions/,$d' "${doc}" | grep -nE -- "${retired}" |
      grep -vE 'There is no|needs no' | sed "s|^|${doc}:|" || true)"
done

# Rule 2: scenario names come from the table of 10-architecture section 13.2.
architecture=docs/design/10-architecture.md
# shellcheck disable=SC2016  # the backticks are Markdown
mapfile -t scenarios < <(sed -n '/^### 13\.2 /,/^### 13\.3 /s/^| `\([a-z-]*\)`.*/\1/p' "${architecture}")
if [[ "${#scenarios[@]}" -eq 0 ]]; then report 'no scenario table found' "${architecture} section 13.2"; fi
unknown_scenarios() {
  local hit name
  # shellcheck disable=SC2016
  # `--demo status` is the flag without a value followed by a command, so only `--demo=` names a scenario for sure
  grep -noHP -- '(--demo=|BAMBU_DEMO=|--scenario[= ]|__sim |[Ss]cenarios? `|(?!^)\G`(, | and )`)\K[a-z][a-z0-9-]*' \
    "${docs[@]}" | while read -r hit; do
    name="${hit##*:}"
    [[ " ${scenarios[*]} true " == *" ${name} "* ]] || echo "${hit}"
  done
}
report 'scenario that 10-architecture section 13.2 does not list' "$(unknown_scenarios)"

# Rule 3: every command the TUI document shows exists in commands.tsv. Rows may carry a flag, a note or `a|b` at the end.
mapfile -t paths < <(tail -n +2 docs/design/commands.tsv | cut -f1 | sed -E 's/ (--|\().*//' | grep -v '^(' |
  awk '{ n = split($NF, last, "|"); $NF = ""; for (i = 1; i <= n; i++) print $0 last[i] }' | sort -u)
unknown_commands() {
  local hit words path
  grep -noHE '\bbambu [a-z_][a-z_-]*( [a-z][a-z-]*)*' docs/design/30-tui.md | while read -r hit; do
    words="${hit#*:*:bambu } "
    for path in "${paths[@]}"; do
      [[ "${words}" == "${path} "* ]] && continue 2
    done
    echo "${hit}"
  done
}
report 'command in 30-tui.md that is not a path in commands.tsv' "$(unknown_commands)"

# The same for what users read, where only the commands that are built count. `bambu profile` alone lists the printers.
mapfile -t built < <(awk -F '\t' '$7 ~ /^v0/ { print $1 }' docs/design/commands.tsv | sed -E 's/ (--|\().*//' |
  awk '{ n = split($NF, last, "|"); $NF = ""; for (i = 1; i <= n; i++) print $0 last[i] }' | sort -u)
unbuilt_commands() {
  local hit words path
  grep -noHP '(^|`|\$ ?\(?)\Kbambu [a-z_][a-z_-]*( [a-z][a-z-]*(?![a-z.=/-]))*' \
    README.md docs/guide/*.md docs/develop/*.md site/home.html |
    while read -r hit; do
      words="${hit#*:*:bambu } "
      for path in "${built[@]}"; do
        [[ "${words}" == "${path} "* || "${words}" == "${path%% *} " ]] && continue 2
      done
      echo "${hit}"
    done
}
report 'command in the guide that is not built (docs/design/commands.tsv)' "$(unbuilt_commands)"

# Rule 4: nothing that identifies a real printer. Allowed: the simulator's serial and access code, and `030XXXXXXXXXXXX`.
data=("${docs[@]}" docs/**/*.tsv */test/resources/**/*.{json,jsonl,txt,tsv,md,conf})
report 'private address (write <PRINTER_IP>)' \
  "$(grep -noHE '\b(10(\.[0-9]{1,3}){3}|192\.168(\.[0-9]{1,3}){2}|172\.(1[6-9]|2[0-9]|3[01])(\.[0-9]{1,3}){2})\b' "${data[@]}" || true)"
report 'serial number (write <SERIAL>)' \
  "$(grep -noHE '\b0[0-9A-Z]{14}\b' "${data[@]}" | grep -vE ':(03SIM0000000000|030XXXXXXXXXXXX)$' || true)"
report 'access code (write <ACCESS_CODE>)' \
  "$(grep -niHE '(access.?code|passw(or)?d|bblp)[^0-9]{0,40}\b[0-9]{8}\b' "${data[@]}" | grep -v '\b00000000\b' || true)"

# Rule 5: the contract in 10-architecture section 5 is the code.
if ! contract="$(python3 scripts/extract-contract.py 2>&1)"; then
  report 'section 5 of 10-architecture.md differs from core/src (change both in one commit)' "${contract}"
fi

# Rule 6: a link to a file of the repository leads somewhere, and one to a heading finds it.
report 'link that leads nowhere' "$(python3 - "${docs[@]}" 2>&1 <<'PYTHON' || echo 'the check itself failed'
import os, re, sys

def anchors(path):
    text = re.sub(r"(?ms)^```.*?^```", "", open(path, encoding="utf-8").read())
    heads = re.findall(r"(?m)^#+ (.*)", text)
    return {re.sub(r"[^\w\- ]", "", head.strip().lower()).replace(" ", "-") for head in heads}

for doc in sys.argv[1:]:
    text = re.sub(r"(?ms)^```.*?^```|`[^`\n]*`", "", open(doc, encoding="utf-8").read())
    for link in re.findall(r"\]\(([^)\s]+)\)", text):
        if re.match(r"[a-z]+:", link):
            continue
        path, _, anchor = link.partition("#")
        target = os.path.normpath(os.path.join(os.path.dirname(doc), path)) if path else doc
        if not os.path.exists(target) or (anchor and target.endswith(".md") and anchor not in anchors(target)):
            print(f"{doc}: {link}")
PYTHON
)"

# Rule 7: every help text finds its place in the manual page, and roff understands it.
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT
if ! problem="$(scripts/build-man.py "${work}/bambu.1" 2>&1)"; then
  report 'the manual page cannot be made' "${problem}"
elif command -v groff >/dev/null; then
  report 'warnings of groff about the manual page' "$(groff -man -ww -z -Tutf8 -Kutf8 "${work}/bambu.1" 2>&1)"
fi

if [[ "${fail}" -eq 0 ]]; then
  echo "docs ok (${#docs[@]} documents, ${#scenarios[@]} scenarios, ${#paths[@]} command paths)"
fi
exit "${fail}"
