#!/usr/bin/env bash
# Regenerates the certificates of the trust manager tests in protocol/test/resources/fixtures/tls. The private keys are
# thrown away: the tests check certificates and never act as a server with them.
set -euo pipefail
out="$(cd "$(dirname "$0")/.." && pwd)/protocol/test/resources/fixtures/tls"
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT
mkdir -p "${out}"
cd "${work}"

serial=03SIM0000000000
printf '[req]\ndistinguished_name = dn\n[dn]\n' >req.cnf
# as in scripts/sim-tls.sh: an authority without a keyUsage extension, a printer without a subjectAltName
printf 'basicConstraints = critical, CA:TRUE\n' >ca.ext
printf 'basicConstraints = CA:FALSE\n' >leaf.ext

key() { openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -quiet -out "$1.key"; }
sign() { # sign <name> <key> <subject> <extensions> <issuer|self> [option...]
  local name="$1" key="$2" subject="$3" ext="$4" issuer="$5"
  shift 5
  openssl req -new -config req.cnf -key "${key}.key" -subj "${subject}" -out "${name}.csr"
  if [[ "${issuer}" == self ]]; then set -- -signkey "${key}.key" "$@"
  else set -- -CA "${issuer}.pem" -CAkey "${issuer}.key" "$@"; fi
  openssl x509 -req -in "${name}.csr" -sha256 -days 36500 -extfile "${ext}" -out "${name}.pem" "$@"
}

for name in root printer other-device impostor; do key "${name}"; done
sign root root '/O=bambu-a1-mini-ctl tests/CN=TEST ROOT CA' ca.ext self
sign printer printer "/CN=${serial}" leaf.ext root
sign other-device other-device '/CN=03SIM9999999999' leaf.ext root
sign two-names printer "/CN=03SIM9999999999/CN=${serial}" leaf.ext root
sign expired printer "/CN=${serial}" leaf.ext root -not_before 20200101000000Z -not_after 20210101000000Z
# the key of the printer in a certificate that no authority has signed
sign self-signed printer "/CN=${serial}" leaf.ext self
# the name of the printer with the key of somebody else
sign impostor impostor "/CN=${serial}" leaf.ext self
# "issued" by another printer, which is no authority
sign issued-by-device impostor "/CN=${serial}" leaf.ext other-device

for name in root printer other-device two-names expired self-signed impostor issued-by-device; do
  cp "${name}.pem" "${out}/${name}.pem"
done
