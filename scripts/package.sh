#!/usr/bin/env bash
# Builds one release tarball and its checksum in dist/, after trying out what goes into it.
# Usage: scripts/package.sh --jvm | --target linux-amd64|linux-arm64
# A native image can only be built on the kind of machine that it is for. `--jvm` needs Java 25 as `java`.
set -euo pipefail
cd "$(dirname "$0")/.."

usage() { echo "usage: scripts/package.sh --jvm | --target linux-amd64|linux-arm64" >&2; exit 2; }
die() { echo "package.sh: $*" >&2; exit 1; }

case "${1:-}:${2:-}:$#" in
  --jvm::1) target=jvm ;;
  --target:linux-amd64:2) target=linux-amd64 machine=x86_64 ;;
  --target:linux-arm64:2) target=linux-arm64 machine=aarch64 ;;
  *) usage ;;
esac
# The oldest glibc that a native binary may ask for: that of RHEL 9; Debian 12 and Ubuntu 22.04 have newer ones.
glibc_ceiling=2.34

version="$(sed -n 's/^ *val project *= *"\(.*\)"$/\1/p' build.mill)"
[[ -n "${version}" ]] || die "no Versions.project in build.mill"
name="bambu-a1-mini-ctl_${version}_${target}"
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT
stage="${work}/${name}"
mkdir -p "${stage}/completions" dist
if [[ "${target}" == jvm ]]; then scripts/check-licences.py --jvm; else scripts/check-licences.py --native; fi

if [[ "${target}" == jvm ]]; then
  ./mill --ticker false desktop.writeAssembly --dest "${work}/bambu.jar"
  install -m 644 "${work}/bambu.jar" "${stage}/bambu.jar"
  install -m 755 scripts/bambu "${stage}/bambu"
  scripts/smoke-cli.sh --jar "${stage}/bambu.jar" --loopback
else
  [[ "$(uname -sm)" == "Linux ${machine}" ]] || die "${target} cannot be built on $(uname -sm)"
  ref="$(./mill --ticker false show native.nativeImage)"
  ref="${ref%\"}"
  install -m 755 "/${ref#*:/}" "${stage}/bambu"
  objdump -T "${stage}/bambu" >"${work}/symbols"
  needs="$(grep -oE 'GLIBC_[0-9.]+' "${work}/symbols" | sed 's/GLIBC_//' | sort -uV | tail -n 1)"
  [[ -n "${needs}" ]] || die "no glibc symbols found, so nobody knows where the binary runs"
  echo "needs glibc ${needs}"
  [[ "$(printf '%s\n' "${needs}" "${glibc_ceiling}" | sort -V | tail -n 1)" == "${glibc_ceiling}" ]] ||
    die "the binary needs glibc ${needs}, more than ${glibc_ceiling}: $(grep -F "GLIBC_${needs}" "${work}/symbols")"
  scripts/smoke-cli.sh --bin "${stage}/bambu" --loopback
fi

tool() { # tool [argument...]: without the settings of whoever builds this
  env -i PATH="${PATH}" HOME="${work}/home" ${JAVA_HOME:+JAVA_HOME="${JAVA_HOME}"} "${stage}/bambu" "$@"
}
[[ "$(tool --version)" == "bambu ${version}"* ]] || die "it says that it is '$(tool --version)', not ${version}"
tool completion bash >"${stage}/completions/bambu.bash"
tool completion zsh >"${stage}/completions/_bambu"
bash -n "${stage}/completions/bambu.bash"
scripts/build-man.py "${stage}/bambu.1"
install -m 644 LICENSE README.md CHANGELOG.md config.example.conf "${stage}/"
cp -R THIRD-PARTY-LICENSES "${stage}/"

# the directory of the build names a person, as often as not
python3 - "${PWD}" "${stage}" <<'EOF' || die "it tells where it was built (see above)"
import pathlib, sys, zipfile
place, telling = sys.argv[1].encode(), []
for path in filter(pathlib.Path.is_file, pathlib.Path(sys.argv[2]).rglob("*")):
    if path.suffix == ".jar":
        with zipfile.ZipFile(path) as jar:
            telling += [f"{path.name}: {name}" for name in jar.namelist() if place in jar.read(name)]
    elif place in path.read_bytes():
        telling.append(path.name)
print("\n".join(telling[:10]), file=sys.stderr, end="\n" if telling else "")
sys.exit(bool(telling))
EOF

# the same sources give the same archive, if `out/` was empty: what was compiled in steps differs in some classes
tar --create --sort=name --owner=0 --group=0 --numeric-owner --mtime="@$(git log -1 --format=%ct)" \
  --mode='u=rwX,go=rX' --directory="${work}" "${name}" | gzip -n -9 >"${work}/${name}.tar.gz"
# those of another version would be uploaded with it
rm -f dist/bambu-a1-mini-ctl_*_"${target}".tar.gz{,.sha256}
mv "${work}/${name}.tar.gz" dist/
(cd dist && sha256sum "${name}.tar.gz" >"${name}.tar.gz.sha256" && cat "${name}.tar.gz.sha256")
