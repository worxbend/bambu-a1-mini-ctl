#!/usr/bin/env bash
# Runs a network probe in the native binary against a loopback server started from the jar.
# Usage: scripts/spike-native.sh mqtt|ftps
set -euo pipefail
cd "$(dirname "$0")/.."

probe="${1:-}"
case "${probe}" in
  mqtt | ftps) ;;
  *) echo "usage: scripts/spike-native.sh mqtt|ftps" >&2; exit 2 ;;
esac

target() { # target <mill task>: builds it and prints the path of its result
  local ref
  ref="$(./mill --ticker false show "$1")"
  ref="${ref%\"}"
  echo "/${ref#*:/}"
}

bin="$(target native.nativeImage)"
jar="$(target app.assembly)"
if ! LC_ALL=C grep -q $'^\x7fELF' <(head -c 4 "${bin}"); then
  echo "FAIL ${bin} is not a native executable" >&2; exit 1
fi

work="$(mktemp -d)"
server=""
stop_server() {
  if [[ -n "${server}" ]]; then
    kill "${server}" 2>/dev/null || true
    wait "${server}" 2>/dev/null || true
    server=""
  fi
}
trap 'stop_server; rm -rf "${work}"' EXIT

port=""
start_server() { # start_server <probe> [java option...]
  local name="$1"; shift
  : >"${work}/server.log"
  java --enable-native-access=ALL-UNNAMED "$@" -jar "${jar}" __probe "serve-${name}" >"${work}/server.log" 2>&1 &
  server=$!
  port=""
  for _ in $(seq 100); do
    port="$(sed -n 's/^port //p' "${work}/server.log")"
    [[ -n "${port}" ]] && return 0
    kill -0 "${server}" 2>/dev/null || break
    sleep 0.1
  done
  echo "FAIL the ${name} server did not start" >&2; cat "${work}/server.log" >&2; exit 1
}

run_probe() { # run_probe <probe>
  local code=0
  BAMBU_PROBE_PORT="${port}" timeout 30 "${bin}" __probe "$1" || code=$?
  echo "--- server log"
  cat "${work}/server.log"
  if [[ "${code}" -ne 0 ]]; then echo "FAIL ${bin} __probe $1 exited ${code}" >&2; exit 1; fi
}

expect_log() { # expect_log <pattern> <description>
  grep -Eq "$1" "${work}/server.log" || { echo "FAIL the server never saw: $2" >&2; exit 1; }
}

only_tls12() {
  expect_log 'handshake TLSv1\.2 ' 'a TLS 1.2 handshake'
  if grep 'handshake ' "${work}/server.log" | grep -v 'handshake TLSv1\.2 '; then
    echo "FAIL a handshake used another protocol than TLS 1.2" >&2; exit 1
  fi
}

"${bin}" --version

case "${probe}" in
  mqtt)
    start_server mqtt
    run_probe mqtt
    only_tls12
    expect_log 'mqtt: ping' 'a keep-alive ping'
    ;;
  ftps)
    # Servers resume by ticket or by session id, and old TLS stacks lack Extended Master Secret (EMS). Which of these
    # the printer does is unknown, so the client has to work with all four.
    for tickets in true false; do
      for ems in true false; do
        echo "=== server with tickets=${tickets} ems=${ems}"
        start_server ftps "-Djdk.tls.server.enableSessionTicketExtension=${tickets}" \
          "-Djdk.tls.useExtendedMasterSecret=${ems}"
        run_probe ftps
        only_tls12
        expect_log 'ftps: data TLSv1\.2 resumed session' 'a resumed data connection'
        expect_log 'ftps: data TLSv1\.2 new session' 'a data connection without reuse'
        expect_log 'ftps: < 522 ' 'its refusal'
        stop_server
      done
    done
    ;;
esac
echo "PASS ${probe}"
