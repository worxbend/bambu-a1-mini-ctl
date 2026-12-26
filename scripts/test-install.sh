#!/usr/bin/env bash
# Tries scripts/install.sh in a temporary HOME, with tarballs made here and a curl that serves them. Uses no network.
# Usage: scripts/test-install.sh [<tarball of scripts/package.sh>...]: installs those as well.
set -euo pipefail
packages=()
for package in "$@"; do packages+=("$(realpath "${package}")"); done
cd "$(dirname "$0")/.."
install="${PWD}/scripts/install.sh"
launcher="${PWD}/scripts/bambu"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT
unset "${!BAMBU_@}"
export HOME="${work}/home" DBUS_SESSION_BUS_ADDRESS=
export XDG_CONFIG_HOME="${HOME}/.config" XDG_STATE_HOME="${HOME}/.local/state"
export XDG_DATA_HOME="${HOME}/.local/share" XDG_CACHE_HOME="${HOME}/.cache"
app=bambu-a1-mini-ctl
site="${work}/site"
stubs="${work}/stubs"
mkdir -p "${site}" "${stubs}"
prefix="${HOME}/.local"
home="${prefix}/lib/${app}"

fail() { echo "FAIL $*" >&2; [[ ! -f "${work}/out" ]] || sed 's/^/     /' "${work}/out" >&2; exit 1; }
fresh() { rm -rf "${HOME}"; mkdir -p "${HOME}"; }
run() { # run <expected exit code> <expected text> <argument...>
  local want="$1" text="$2" code=0
  shift 2
  PATH="${stubs}:${PATH}" bash "${install}" "$@" >"${work}/out" 2>&1 || code=$?
  [[ "${code}" -eq "${want}" ]] || fail "install.sh $* exited ${code}, expected ${want}"
  grep -qF -- "${text}" "${work}/out" || fail "install.sh $* did not say '${text}'"
  [[ -z "$(find "${HOME}" -name ".${app}.*")" ]] || fail "install.sh $* left something behind"
}
installed() { # installed <version>
  [[ "$("${prefix}/bin/bambu" --version)" == "bambu $1"* ]] || fail "it is not version $1"
}
make() { # make <version> <kind> <script>: a tarball that holds <script> as bambu
  local name="${app}_$1_$2"
  mkdir -p "${work}/make/${name}/completions" "${site}/v$1"
  printf '#!/bin/sh\n%s\n' "$3" >"${work}/make/${name}/bambu"
  chmod +x "${work}/make/${name}/bambu"
  touch "${work}/make/${name}/completions/"{bambu.bash,_bambu} "${work}/make/${name}/bambu.1"
  tar -czf "${site}/v$1/${name}.tar.gz" -C "${work}/make" "${name}"
  (cd "${site}/v$1" && sha256sum -- *.tar.gz >checksums.txt)
}
ok() { echo "ok   $*"; }

case "$(uname -m)" in x86_64) kind=linux-amd64 ;; aarch64) kind=linux-arm64 ;; *) kind=none ;; esac
# shellcheck disable=SC2016  # for the stub
printf '%s\n' '#!/usr/bin/env bash' 'out="" url="${*: -1}"' \
  'while [[ $# -gt 0 ]]; do if [[ "$1" == -o ]]; then out="$2"; shift; fi; shift; done' \
  "releases=https://github.com/worxbend/${app}/releases site='${site}'" \
  'case "${url}" in' \
  '  "${releases}/latest") cat "${site}/latest" ;;' \
  '  "${releases}/download/"*) cp "${site}/${url#"${releases}/download/"}" "${out}" 2>/dev/null || exit 22 ;;' \
  '  *) echo "unexpected ${url}" >&2; exit 1 ;;' \
  'esac' >"${stubs}/curl"
printf '#!/bin/sh\necho "sudo was called" >&2\nexit 99\n' >"${stubs}/sudo"
chmod +x "${stubs}"/*
make 1.0.0 "${kind}" 'echo "bambu 1.0.0"'
make 1.1.0 "${kind}" 'echo "bambu 1.1.0"'
make 1.1.0 jvm 'echo "bambu 1.1.0 for Java"'
make 1.2.0 "${kind}" 'echo "cannot run here" >&2; exit 1'
old="${site}/v1.0.0/${app}_1.0.0_${kind}.tar.gz"
new="${site}/v1.1.0/${app}_1.1.0_${kind}.tar.gz"
broken="${site}/v1.2.0/${app}_1.2.0_${kind}.tar.gz"

fresh
run 0 'installed bambu 1.0.0' --from "${old}"
installed 1.0.0
[[ -e "${prefix}/share/bash-completion/completions/bambu" ]] || fail "no completion for bash"
[[ -e "${prefix}/share/zsh/site-functions/_bambu" ]] || fail "no completion for zsh"
[[ -e "${prefix}/share/man/man1/bambu.1" ]] || fail "no manual page"
run 0 'installed bambu 1.1.0' --from "${new}"
installed 1.1.0
ok "a local tarball, and a newer one over it"

run 1 'does not run on this computer' --from "${broken}"
installed 1.1.0
cp "${old}" "${work}/"
run 1 'cannot be checked' --from "${work}/$(basename "${old}")"
echo "$(printf '0%.0s' {1..64})  $(basename "${old}")" >"${work}/$(basename "${old}").sha256"
run 1 'checksum' --from "${work}/$(basename "${old}")"
echo "$(printf '0%.0s' {1..64})  other.tar.gz" >"${work}/$(basename "${old}").sha256"
run 1 'has no checksum' --from "${work}/$(basename "${old}")"
installed 1.1.0
ok "what is broken, changed or unknown is refused, and the installed version stays"

mkdir -p "${XDG_CONFIG_HOME}/${app}" "${XDG_DATA_HOME}/${app}"
touch "${XDG_CONFIG_HOME}/${app}/config.conf" "${XDG_DATA_HOME}/${app}/history.jsonl"
run 0 'removed' --uninstall
[[ -z "$(find "${prefix}" ! -type d ! -name history.jsonl)" && ! -e "${home}" ]] || fail "it left $(find "${prefix}")"
[[ -f "${XDG_CONFIG_HOME}/${app}/config.conf" && -f "${XDG_DATA_HOME}/${app}/history.jsonl" ]] ||
  fail "files of the user are gone"
run 1 'nothing is installed' --uninstall
ok "uninstall takes back what was installed, and nothing else"

for foreign in file link directory; do
  fresh
  mkdir -p "${prefix}/bin"
  case "${foreign}" in
    file) echo mine >"${prefix}/bin/bambu" ;;
    link) ln -s /somewhere/else "${prefix}/bin/bambu" ;;
    directory) mkdir "${prefix}/bin/bambu" ;;
  esac
  before="$(ls -l "${prefix}/bin")"
  run 1 'is another program' --from "${old}"
  [[ "$(ls -l "${prefix}/bin")" == "${before}" && ! -e "${home}" ]] || fail "it touched the ${foreign} of somebody else"
done
fresh
mkdir -p "${home}"
echo mine >"${home}/bambu"
run 1 'was not made by this script' --from "${old}"
run 1 'was not made by this script' --uninstall
[[ "$(cat "${home}/bambu")" == mine ]] || fail "it touched the directory of somebody else"
fresh
mkdir -p "${prefix}/share/bash-completion/completions"
echo mine >"${prefix}/share/bash-completion/completions/bambu"
run 0 'left as it is' --from "${old}"
run 0 'removed' --uninstall
[[ "$(cat "${prefix}/share/bash-completion/completions/bambu")" == mine ]] || fail "it touched another completion"
ok "nothing that belongs to somebody else is touched"

fresh
echo "https://github.com/worxbend/${app}/releases" >"${site}/latest"
run 1 'no release yet'
echo "https://github.com/worxbend/${app}/releases/tag/v1.1.0" >"${site}/latest"
if [[ "${kind}" != none ]]; then
  run 0 'installed bambu 1.1.0'
  installed 1.1.0
  run 0 'installed bambu 1.0.0' --version 1.0.0
fi
run 0 'for Java' --jvm
run 1 'was not found' --version 9.9.9
run 1 'has no' --version 1.0.0 --jvm
run 1 'is not a version' --version ../1.0.0
run 0 'installed bambu 1.0.0' --from "${old}" --prefix "${work}/a prefix/"
[[ "$("${work}/a prefix/bin/bambu" --version)" == "bambu 1.0.0" ]] || fail "--prefix does not work"
run 0 'removed' --uninstall --prefix "${work}/a prefix"
ok "releases are found, and downloads are checked"

fresh
mkdir "${work}/real" "${work}/other"
ln -s "${work}/real" "${work}/link"
run 0 'installed bambu 1.0.0' --from "${old}" --prefix "${work}/link/new"
run 0 'installed bambu 1.1.0' --from "${new}" --prefix "${work}/other/../real/new"
run 0 'removed' --uninstall --prefix "${work}/real/new"
[[ -z "$(find "${work}/real" ! -type d)" ]] || fail "it left $(find "${work}/real" ! -type d)"
ok "a directory may have several names"

mkdir -p "${work}/java/bin"
printf '#!/bin/sh\necho "java was started"\n' >"${work}/java/bin/java"
chmod +x "${work}/java/bin/java"
for major in 21 25; do
  echo "JAVA_VERSION=\"${major}.0.1\"" >"${work}/java/release"
  code=0
  JAVA_HOME="${work}/java" "${launcher}" --version >"${work}/out" 2>&1 || code=$?
  case "${major}:${code}" in
    21:127) grep -q 'is Java 21' "${work}/out" || fail "nothing about Java 21" ;;
    25:0) grep -q 'java was started' "${work}/out" || fail "Java 25 was not started" ;;
    *) fail "the launcher exited ${code} with Java ${major}" ;;
  esac
done
code=0
env -u JAVA_HOME PATH="${stubs}/none:/nowhere" "$(command -v sh)" "${launcher}" >"${work}/out" 2>&1 || code=$?
[[ "${code}" -eq 127 ]] || fail "the launcher exited ${code} without tools"
ok "the launcher says which Java it needs"

for package in "${packages[@]}"; do
  fresh
  run 0 'installed bambu' --from "${package}"
  "${prefix}/bin/bambu" status --demo=idle --field state >"${work}/out" 2>&1 || fail "$(basename "${package}") does not work"
  grep -qx IDLE "${work}/out" || fail "$(basename "${package}") does not know the demo printer"
  # shellcheck disable=SC1090,SC1091
  (source "${prefix}/share/bash-completion/completions/bambu" && complete -p bambu >/dev/null) || fail "no completion"
  grep -q '^\.TH BAMBU 1' "${prefix}/share/man/man1/bambu.1" || fail "no manual page"
  diff -r THIRD-PARTY-LICENSES "${home}/THIRD-PARTY-LICENSES" >"${work}/out" 2>&1 || fail "the licences are not all there"
  run 0 'removed' --uninstall
  [[ ! -e "${home}" ]] || fail "it left ${home}"
  ok "$(basename "${package}")"
done
