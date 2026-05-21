#!/usr/bin/env bash
#
# Bootstrap the test PKI used by the Arquillian test and the manual rotation
# test.
#
# Generates a long-lived (10 year) test CA and signs:
#
#   - server-identity.p12         (server cert for WireMock, SAN=localhost)
#   - server-truststore.p12       (contains the CA cert)
#   - client-truststore.p12       (contains the CA cert)
#
# The client identity is NOT generated here — that's rotate-client-cert.sh's
# job (so that you can rotate it as often as you want without touching the
# stable trust anchors).
#
# Outputs everything into target/pki/.
#
# Idempotent:
#   - refuses to overwrite an existing PKI unless run with --force
#
# Improvements:
#   - explicit error reporting
#   - no hidden stderr
#   - proper CA extensions
#   - command dependency checks

set -Eeuo pipefail

trap 'echo ""; echo "[ERROR] Command failed at line $LINENO:"; echo "  $BASH_COMMAND"; echo ""; exit 1' ERR

log() {
  echo ""
  echo ">>> $*"
}

require_cmd() {
  command -v "$1" >/dev/null 2>&1 || {
    echo "[ERROR] Missing required command: $1"
    exit 1
  }
}

require_cmd openssl
require_cmd keytool

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(dirname "${SCRIPT_DIR}")"
PKI_DIR="${PROJECT_DIR}/target/pki"
PASSWORD="testtest42"

FORCE=0
if [[ "${1:-}" == "--force" ]]; then
  FORCE=1
fi

if [[ -f "${PKI_DIR}/ca.crt" && "${FORCE}" -eq 0 ]]; then
  echo "PKI already exists at ${PKI_DIR}"
  echo "Pass --force to regenerate (this invalidates rotated client certs)."
  exit 0
fi

if [[ "${FORCE}" -eq 1 ]]; then
  log "Removing existing PKI directory"
  rm -rf "${PKI_DIR}"
fi

mkdir -p "${PKI_DIR}"
cd "${PKI_DIR}"

# -----------------------------------------------------------------------------
# Generate CA
# -----------------------------------------------------------------------------

log "Generating test CA private key (RSA 4096)"
openssl genrsa -out ca.key 4096

cat > ca-req.cnf <<EOF
[ req ]
distinguished_name = req_distinguished_name
x509_extensions = v3_ca
prompt = no

[ req_distinguished_name ]
CN = Ayza Demo Test CA
O = Test

[ v3_ca ]
basicConstraints = critical, CA:true
keyUsage = critical, keyCertSign, cRLSign
subjectKeyIdentifier = hash
EOF

log "Generating self-signed test CA certificate (10 years)"
openssl req -x509 -new -nodes \
  -key ca.key \
  -sha256 \
  -days 3650 \
  -out ca.crt \
  -config ca-req.cnf

# -----------------------------------------------------------------------------
# Generate server certificate
# -----------------------------------------------------------------------------

log "Generating server private key"
openssl genrsa -out server.key 2048

cat > server-req.cnf <<EOF
[ req ]
distinguished_name = req_distinguished_name
req_extensions = v3_server
prompt = no

[ req_distinguished_name ]
CN = localhost
O = Test

[ v3_server ]
subjectAltName = DNS:localhost,IP:127.0.0.1
extendedKeyUsage = serverAuth
EOF

log "Generating server CSR"
openssl req -new \
  -key server.key \
  -out server.csr \
  -config server-req.cnf

log "Signing server certificate with test CA"
openssl x509 -req \
  -in server.csr \
  -CA ca.crt \
  -CAkey ca.key \
  -CAcreateserial \
  -out server.crt \
  -days 3650 \
  -sha256 \
  -extfile server-req.cnf \
  -extensions v3_server

# -----------------------------------------------------------------------------
# Build server identity PKCS12
# -----------------------------------------------------------------------------

log "Building server identity PKCS12"
openssl pkcs12 -export \
  -inkey server.key \
  -in server.crt \
  -certfile ca.crt \
  -name server \
  -out server-identity.p12 \
  -passout "pass:${PASSWORD}"

# -----------------------------------------------------------------------------
# Build truststores
# -----------------------------------------------------------------------------

log "Building server truststore (trusts the test CA)"
rm -f server-truststore.p12

keytool -importcert \
  -file ca.crt \
  -alias test-ca \
  -keystore server-truststore.p12 \
  -storetype PKCS12 \
  -storepass "${PASSWORD}" \
  -noprompt

log "Building client truststore (trusts the test CA)"
rm -f client-truststore.p12

keytool -importcert \
  -file ca.crt \
  -alias test-ca \
  -keystore client-truststore.p12 \
  -storetype PKCS12 \
  -storepass "${PASSWORD}" \
  -noprompt

# -----------------------------------------------------------------------------
# Cleanup temporary/intermediate files
# -----------------------------------------------------------------------------

log "Cleaning intermediate files"
rm -f \
  server.csr \
  server.crt \
  server.key \
  server-req.cnf \
  ca.srl \
  ca-req.cnf

# -----------------------------------------------------------------------------
# Final summary
# -----------------------------------------------------------------------------

echo ""
echo "PKI bootstrap complete:"
echo ""

ls -la "${PKI_DIR}"

echo ""
echo "Next step:"
echo "  ./scripts/rotate-client-cert.sh 60"
echo ""
echo "rotate-client-cert.sh defaults to a 5-minute TTL."
echo "Pass a custom minute count to override."