#!/usr/bin/env bash
# Runs the packaged tool the way a user does and asserts exit codes and output.
# Usage: scripts/smoke-cli.sh --jar <bambu.jar> | --bin <bambu> [--loopback]
# With --loopback also against 'bambu sim serve', over TLS on 127.0.0.1.
set -euo pipefail

usage() {
  echo "usage: scripts/smoke-cli.sh --jar <bambu.jar> | --bin <bambu> [--loopback]" >&2
  exit 2
}
case "${1:-}:${2:+set}" in
  --jar:set) run=(java -jar "$(realpath "$2")") ;;
  --bin:set) run=("$(realpath "$2")") ;;
  *) usage ;;
esac
case "${3:-}" in
  '') loopback=false ;;
  --loopback) loopback=true ;;
  *) usage ;;
esac
[[ -f "$2" ]] || { echo "no such file: $2" >&2; exit 2; }

work="$(mktemp -d)"
server=""
finish() {
  if [[ -n "${server}" ]]; then
    kill "${server}" 2>/dev/null || true
    wait "${server}" 2>/dev/null || true
  fi
  rm -rf "${work}"
}
trap finish EXIT
# never the user's own settings, keyring or printer
unset "${!BAMBU_@}"
cd "${work}"
export DBUS_SESSION_BUS_ADDRESS=
export XDG_CONFIG_HOME="${work}/config" XDG_STATE_HOME="${work}/state"
export XDG_DATA_HOME="${work}/data" XDG_CACHE_HOME="${work}/cache"
failed=0

check() { # check <expected exit code> <stream: out|err> <expected text> [argument...]
  local want="$1" stream="$2" text="$3" code=0
  shift 3
  timeout 60 "${run[@]}" "$@" </dev/null >"${work}/out" 2>"${work}/err" || code=$?
  if [[ "${code}" -ne "${want}" ]]; then
    echo "FAIL bambu $* exited ${code}, expected ${want}"
  elif ! grep -qF -- "${text}" "${work}/${stream}"; then
    echo "FAIL bambu $* did not print '${text}' on std${stream}"
  else
    echo "ok   bambu $*"
    return
  fi
  sed 's/^/     /' "${work}/out" "${work}/err"
  failed=1
}

check 0 out 'bambu 0.' --version
check 0 out 'tui' --help
check 0 out 'glyphora' version
check 0 out '22' status --demo --field job.percent
if [[ -s "${work}/err" ]]; then
  echo "FAIL Java or the tool has printed more than the answer:"
  sed 's/^/     /' "${work}/err"
  failed=1
fi

# a result that nobody gets is a failure, a reader that has seen enough is none
if [[ -c /dev/full ]]; then
  code=0
  "${run[@]}" status --demo=idle --json </dev/null >/dev/full 2>"${work}/err" || code=$?
  if [[ "${code}" -ne 6 ]] || ! grep -q 'cannot be written' "${work}/err"; then
    echo "FAIL a full disk ends with ${code}, expected 6 and the reason"
    failed=1
  fi
fi
"${run[@]}" help options </dev/null 2>"${work}/err" | true
if [[ "${PIPESTATUS[0]}" -ne 0 || -s "${work}/err" ]]; then
  echo 'FAIL a closed pipe is no failure'
  failed=1
fi

check 0 out 'Usage: bambu tui' tui --help
check 2 err 'bogus-flag' --bogus-flag
check 2 err 'no command given'
check 2 err 'needs a terminal' tui
check 3 err 'no printer configured' status
check 0 out '○ IDLE' status --demo=idle
check 0 out '"kind":"Status"' status --demo=idle --json
check 0 out 'RUNNING' status --demo --field state

# the demo printers: what runs at once, what wants consent, what is refused
check 0 out 'pause acknowledged' pause --demo=benchy
check 0 out 'resume acknowledged' resume --demo=runout --yes
check 7 err "'stop' needs confirmation" stop --demo=benchy
check 0 out '"state":"FAILED"' stop --demo=benchy --yes --json
check 0 out '"command":"stop"' stop --demo=benchy --yes --dry-run
check 6 err 'cannot stop' stop --demo=idle --yes
check 9 err 'Developer Mode' pause --demo=monitor-only
check 0 out '✔ light o' light toggle --demo=monitor-only
check 0 out '"command":"ledctrl"' light off --demo=idle --dry-run
check 0 out '"command":"ledctrl"' light off --demo=idle --dry-run --offline
check 0 out 'speed sport (124 %)' speed sport --demo=benchy
check 0 out 'Nozzle' temp --demo=idle
check 0 out 'nozzle target 220 °C · bed target 60 °C' temp set --nozzle 220 --bed 60 --demo=idle
check 6 err '300' temp set --nozzle 301 --demo=idle --yes
check 124 err 'error' status --watch --demo=idle --timeout 1s
check 0 out 'complete -F _complete_bambu' completion bash
check 0 out '#compdef bambu' completion zsh
check 0 out 'not-confirmed' help exit-codes
check 0 out 'temp set' help safety
check 0 out '"kind":"Tiers"' __tiers --json
check 0 out 'Bambu Lab A1 mini, firmware' doctor --demo=idle
check 9 out 'off: the printer can be watched' doctor --demo=monitor-only
check 0 out '"sn":"<SERIAL>"' mqtt dump --demo=idle -o raw
check 0 out 'recorded to' mqtt dump --demo=idle --record "${work}/all.jsonl" --duration 1s
check 0 out 'IDLE' status --replay "${work}/all.jsonl" --field state
check 0 out 'full report with' mqtt pushall --demo=idle

# the settings are read with a library and a resource of their own
check 0 out '/config/bambu-a1-mini-ctl/config.conf' config path
check 0 out '# at most 60s' config view --defaults
mkdir -p "${XDG_CONFIG_HOME}/bambu-a1-mini-ctl"
printf 'ui.theme = frost\ndefaults.timeout = 1m\n' >"${XDG_CONFIG_HOME}/bambu-a1-mini-ctl/config.conf"
check 0 out 'config.conf:1' config view --origin
check 0 out 'the settings are valid' config validate
printf 'ui.theme = frost\nui.thme = frost\n' >"${XDG_CONFIG_HOME}/bambu-a1-mini-ctl/config.conf"
check 3 err 'config.conf:2' config validate
check 3 err 'unknown key' status --demo
rm "${XDG_CONFIG_HOME}/bambu-a1-mini-ctl/config.conf"

check 2 err '--host is missing' profile add mini
check 0 out "profile 'mini' saved" profile add mini --host printer.example --serial 03SIM0000000000 --use --no-verify
check 0 out '* mini' profile
check 0 out 'printer.example' profile show
check 7 err 'needs confirmation' profile remove mini
check 0 out "profile 'mini' removed" profile remove mini --yes

# the stage and fault tables are resources, which a native image has only if its metadata names them
printf '%s\n' '{"print":{"msg":0,"gcode_state":"PAUSE","stg_cur":6,"hms":[{"attr":50331904,"code":65543}]}}' \
  >"${work}/report.json"
check 0 out 'paused: filament runout' __project "${work}/report.json"
check 0 out 'The heatbed temperature is abnormal' __project "${work}/report.json"

# XML, ZIP and PNG readers of the JDK and of Glyphora
python3 - "${work}/clip.gcode.3mf" <<'PYTHON'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "w", zipfile.ZIP_DEFLATED) as archive:
    archive.writestr("Metadata/plate_3.gcode", "; HEADER_BLOCK_START\n; total layer number: 80\n; HEADER_BLOCK_END\n")
    archive.writestr("Metadata/slice_info.config", """<config><plate><metadata key="index" value="3"/>
      <metadata key="printer_model_id" value="N1"/><metadata key="nozzle_diameters" value="0.4"/>
      <filament id="1" tray_info_idx="GFA00" type="PLA" color="#FF6A13" used_g="6.0"/></plate></config>""")
with zipfile.ZipFile(sys.argv[1] + ".bad", "w") as archive:
    archive.writestr("Metadata/plate_1.gcode", "")
    archive.writestr("Metadata/slice_info.config", '<!DOCTYPE a [<!ENTITY b SYSTEM "file:///etc/hostname">]><a>&b;</a>')
PYTHON
check 0 out '#1 PLA #FF6A13 6.00 g' inspect "${work}/clip.gcode.3mf"
check 0 out 'sliced for this printer' inspect "${work}/clip.gcode.3mf" --printer-check --demo=idle
check 0 out 'benchy.gcode.3mf' files ls --demo=idle
check 0 out 'size verified' files download /benchy.gcode.3mf --to "${work}/benchy.gcode.3mf" --demo=idle
check 0 out '#3 PLA #FFFFFF' inspect "${work}/benchy.gcode.3mf"
check 0 out 'size verified' files upload "${work}/clip.gcode.3mf" --demo=idle
check 0 out '"use_ams":true,"ams_mapping":[0]' print "${work}/clip.gcode.3mf" --dry-run --demo=idle
check 0 out 'print started' print "${work}/clip.gcode.3mf" -y --demo=idle
check 7 err 'needs confirmation' print "${work}/clip.gcode.3mf" --no-input --demo=idle
check 6 err 'belongs to the running job' files rm /benchy.gcode.3mf -y --demo=benchy
check 6 err 'it declares or uses entities' inspect "${work}/clip.gcode.3mf.bad"

if "${loopback}"; then
  "${run[@]}" sim serve --scenario benchy --port-file "${work}/ports" -v >"${work}/sim.conf" 2>"${work}/sim.log" &
  server=$!
  for _ in $(seq 300); do
    [[ -f "${work}/ports" ]] && break
    kill -0 "${server}" 2>/dev/null || break
    sleep 0.1
  done
  [[ -f "${work}/ports" ]] || { echo "FAIL the simulator did not start" >&2; cat "${work}/sim.log" >&2; exit 1; }
  mkdir -p "${XDG_CONFIG_HOME}/bambu-a1-mini-ctl/profiles.d"
  cp "${work}/sim.conf" "${XDG_CONFIG_HOME}/bambu-a1-mini-ctl/profiles.d/sim.conf"

  check 0 out 'simulator, benchy' profile show sim
  check 0 out 'RUNNING' status --field state
  check 0 out '"kind":"Status"' status --json
  check 0 out 'pause acknowledged' pause
  check 0 out 'PAUSE' status --field state
  check 0 out 'resume acknowledged' resume --yes
  check 0 out '✔ light o' light toggle
  check 0 out 'bed target 50 °C' temp set --bed 50 --yes
  check 0 out '"command":"stop"' stop --yes --dry-run
  check 7 err "'stop' needs confirmation" stop
  check 0 out '"state":"FAILED"' stop --yes --json
  # the job has ended, so the card may be written to
  check 0 out 'benchy.gcode.3mf' files ls
  check 0 out 'size verified' files upload "${work}/clip.gcode.3mf"
  check 0 out 'size verified' files download /clip.gcode.3mf --to "${work}/back.gcode.3mf"
  cmp -s "${work}/clip.gcode.3mf" "${work}/back.gcode.3mf" && echo "ok   the file has come back unchanged" ||
    { echo "FAIL the file has come back changed"; failed=1; }
  check 0 out 'deleted' files rm /clip.gcode.3mf --yes
  check 0 out 'the printer takes commands' doctor
  check 0 out 'sessionResumed  true' doctor --ftp -v
  check 0 out 'was stored, checked and deleted' doctor --ftp --write-test --yes
  check 0 out '<SERIAL>' mqtt dump
  check 0 out 'print started' print "${work}/clip.gcode.3mf" --yes
  # whom the tool does not trust, and who does not trust the tool
  check 11 err 'key sha256:' status --tls ca
  check 11 err 'certificate changed' status --tls-pin "sha256:$(printf 'ab%.0s' {1..32})"
  check 0 err 'is not verified' status --tls insecure
  BAMBU_ACCESS_CODE=99999999 check 5 err 'access code rejected' status

  if grep -q 'connect accepted' "${work}/sim.log" && ! grep -q 'handshake TLSv1\.[013] ' "${work}/sim.log"; then
    echo "ok   every connection used TLS 1.2"
  else
    echo "FAIL the simulator has seen something else:"; cat "${work}/sim.log"; failed=1
  fi
fi

exit "${failed}"
