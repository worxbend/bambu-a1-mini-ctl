#!/usr/bin/env bash
# Regenerates sim-printer.p12, the throwaway identity of the simulated printer. Its private key is public by design.
#
# Root and issuing CA carry basicConstraints but deliberately no keyUsage extension, like Bambu's own CA
# (docs/research/03-protocol-mqtt.md section 1.1). The leaf has CN = serial and no subjectAltName, like a printer's.
set -euo pipefail
out="$(cd "$(dirname "$0")/.." && pwd)/sim/resources/io/worxbend/bambu/sim/tls/sim-printer.p12"
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT
cd "${work}"

printf '[req]\ndistinguished_name = dn\n[dn]\n' >req.cnf
printf 'basicConstraints = critical, CA:TRUE\n' >ca.ext
printf 'basicConstraints = CA:FALSE\n' >leaf.ext

key() { openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -quiet -out "$1.key"; }
csr() { openssl req -new -config req.cnf -key "$1.key" -subj "$2" -out "$1.csr"; }

key root
csr root '/O=bambu-a1-mini-ctl simulator/CN=SIM ROOT CA'
openssl x509 -req -in root.csr -signkey root.key -days 36500 -sha256 -extfile ca.ext -out root.crt
key issuer
csr issuer '/O=bambu-a1-mini-ctl simulator/CN=SIM DEVICE CA'
openssl x509 -req -in issuer.csr -CA root.crt -CAkey root.key -days 36500 -sha256 -extfile ca.ext -out issuer.crt
key leaf
csr leaf '/CN=03SIM0000000000'
openssl x509 -req -in leaf.csr -CA issuer.crt -CAkey issuer.key -days 36500 -sha256 -extfile leaf.ext -out leaf.crt

cat issuer.crt root.crt >chain.crt
openssl pkcs12 -export -name sim-printer -inkey leaf.key -in leaf.crt -certfile chain.crt \
  -passout pass:simulator -out "${out}"
