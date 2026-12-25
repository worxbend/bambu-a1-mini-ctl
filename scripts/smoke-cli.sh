#!/usr/bin/env bash
# Runs the packaged tool the way a user does and asserts exit codes and output.
# Usage: scripts/smoke-cli.sh --jar <bambu.jar> | --bin <bambu>
set -euo pipefail

case "${1:-}:${2:+set}" in
  --jar:set) run=(java --enable-native-access=ALL-UNNAMED -jar "$(realpath "$2")") ;;
  --bin:set) run=("$(realpath "$2")") ;;
  *) echo "usage: scripts/smoke-cli.sh --jar <bambu.jar> | --bin <bambu>" >&2; exit 2 ;;
esac
[[ -f "$2" ]] || { echo "no such file: $2" >&2; exit 2; }

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT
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

exit "${failed}"
