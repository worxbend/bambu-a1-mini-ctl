#!/usr/bin/env bash
# Installs bambu for the current user, without sudo.
#
#   install.sh                          the latest release, as a native binary
#   install.sh --version 0.1.0          that release
#   install.sh --jvm                    the jar with its launcher; needs Java 25
#   install.sh --from <file.tar.gz>     a tarball on this computer; its checksum must lie beside it
#   install.sh --uninstall              removes what this script has installed, and nothing else
#
# --prefix <directory> (default ~/.local): the files go to <prefix>/lib/bambu-a1-mini-ctl, and links to them to
# <prefix>/bin and to where bash and zsh look for completions, and man for its pages. Settings and saved printers are never touched.
set -euo pipefail

app=bambu-a1-mini-ctl
releases="https://github.com/worxbend/${app}/releases"

die() { echo "install.sh: $*" >&2; exit 1; }
usage() { sed -n '2,/^set /s/^# \{0,1\}//p' "$0"; }

prefix="${HOME:?}/.local"
version="" kind="" from="" uninstall=false
while [[ $# -gt 0 ]]; do
  case "$1" in
    --prefix | --version | --from)
      [[ -n "${2:-}" ]] || die "$1 needs a value"
      printf -v "${1#--}" '%s' "$2"
      shift
      ;;
    --jvm) kind=jvm ;;
    --uninstall) uninstall=true ;;
    -h | --help) usage; exit 0 ;;
    *) die "unknown option '$1'; --help lists them" ;;
  esac
  shift
done
[[ "${prefix}" == /* ]] || prefix="${PWD}/${prefix}"
# our links are known by where they lead, so the place must have the same name every time
"${uninstall}" || mkdir -p "${prefix}"
if [[ -d "${prefix}" ]]; then prefix="$(cd "${prefix}" && pwd -P)"; fi
while [[ "${prefix}" == */ ]]; do prefix="${prefix%/}"; done

home="${prefix}/lib/${app}"
# tells our directory from one that somebody else has made
marker="${home}/.installed-by-${app}"
links=(
  "${prefix}/bin/bambu:bambu"
  "${prefix}/share/bash-completion/completions/bambu:completions/bambu.bash"
  "${prefix}/share/zsh/site-functions/_bambu:completions/_bambu"
  "${prefix}/share/man/man1/bambu.1:bambu.1"
)

is_there() { [[ -e "$1" || -L "$1" ]]; }
# a link into our directory is ours, anything else belongs to somebody
is_ours() { [[ -L "$1" && "$(readlink "$1")" == "${home}/"* ]]; }

if is_there "${home}" && [[ ! -f "${marker}" || -L "${home}" ]]; then
  die "${home} was not made by this script, so it stays as it is; --prefix installs elsewhere"
fi

if "${uninstall}"; then
  is_there "${home}" || die "nothing is installed in ${prefix}"
  for link in "${links[@]}"; do
    if is_ours "${link%:*}"; then rm "${link%:*}"; fi
  done
  rm -rf "${home:?}"
  echo "removed ${home} and the links to it; settings and saved printers are still there"
  exit 0
fi

if is_there "${prefix}/bin/bambu" && ! is_ours "${prefix}/bin/bambu"; then
  die "${prefix}/bin/bambu is another program, so it stays as it is; --prefix installs elsewhere"
fi

sha256() {
  if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d ' ' -f 1
}

work="$(mktemp -d)"
staged=""
trap 'rm -rf "${work}" ${staged:+"${staged}"}' EXIT

if [[ -n "${from}" ]]; then
  [[ -z "${version}${kind}" ]] || die "--from does not go with --version or --jvm: the file is what it is"
  [[ -f "${from}" ]] || die "no such file: ${from}"
  file="$(basename "${from}")"
  tarball="${from}"
  if [[ -f "${from}.sha256" ]]; then sums="${from}.sha256"; else sums="$(dirname "${from}")/checksums.txt"; fi
  [[ -f "${sums}" ]] || die "neither ${file}.sha256 nor checksums.txt lies beside ${from}, so it cannot be checked"
else
  if [[ -z "${kind}" ]]; then
    case "$(uname -sm)" in
      'Linux x86_64') kind=linux-amd64 ;;
      'Linux aarch64') kind=linux-arm64 ;;
      *) die "there is no native binary for $(uname -sm); --jvm installs the jar, which needs Java 25" ;;
    esac
  fi
  command -v curl >/dev/null || die "curl is needed for a download"
  fetch() { curl --proto '=https' --tlsv1.2 -fsSL "$@"; }
  if [[ -z "${version}" ]]; then
    latest="$(fetch -o /dev/null -w '%{url_effective}' "${releases}/latest")" || die "cannot find the latest release"
    [[ "${latest}" == */tag/v* ]] || die "there is no release yet; the README tells how to install from source"
    version="${latest##*/tag/v}"
  fi
  version="${version#v}"
  [[ "${version}" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "'${version}' is not a version"
  file="${app}_${version}_${kind}.tar.gz"
  tarball="${work}/${file}" sums="${work}/checksums.txt"
  fetch -o "${sums}" "${releases}/download/v${version}/checksums.txt" || die "release ${version} was not found"
  fetch -o "${tarball}" "${releases}/download/v${version}/${file}" || die "release ${version} has no ${file}"
fi

wanted="$(awk -v file="${file}" '$2 == file || $2 == "*" file || $2 == "./" file { print $1; exit }' "${sums}")"
[[ "${wanted}" =~ ^[0-9a-f]{64}$ ]] || die "$(basename "${sums}") has no checksum for ${file}"
[[ "$(sha256 "${tarball}")" == "${wanted}" ]] || die "the checksum of ${file} is wrong, so nothing is installed"

# beside its place, so that it gets there in one step; until then the old version works
mkdir -p "${prefix}/lib"
staged="$(mktemp -d "${prefix}/lib/.${app}.XXXXXX")"
mkdir "${staged}/new"
tar -xzf "${tarball}" --strip-components=1 --no-same-owner -C "${staged}/new"
[[ -x "${staged}/new/bambu" ]] || die "there is no bambu in ${file}"
says="$("${staged}/new/bambu" --version)" || die "it does not run on this computer (see above), so nothing is installed"
: >"${staged}/new/$(basename "${marker}")"
if is_there "${home}"; then
  mv "${home}" "${staged}/old"
  if ! mv "${staged}/new" "${home}"; then mv "${staged}/old" "${home}"; die "cannot write to ${home}"; fi
else
  mv "${staged}/new" "${home}"
fi

for link in "${links[@]}"; do
  at="${link%:*}"
  if is_there "${at}" && ! is_ours "${at}"; then
    echo "left as it is, because it is not ours: ${at}" >&2
    continue
  fi
  mkdir -p "$(dirname "${at}")"
  ln -sfn "${home}/${link##*:}" "${at}"
done

echo "installed ${says} as ${prefix}/bin/bambu"
case ":${PATH}:" in
  *":${prefix}/bin:"*) ;;
  *) echo "${prefix}/bin is not in your PATH; add it to the settings of your shell" ;;
esac
echo "zsh finds the completion if ${prefix}/share/zsh/site-functions is in your fpath"
echo "without a printer, try: bambu tui --demo"
