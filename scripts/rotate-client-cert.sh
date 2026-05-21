#!/usr/bin/env bash
#
# Generate a fresh client identity P12 signed by the test CA from
# target/pki/. Writes it to target/pki/client-identity.p12 atomically.
#
# Usage:
#   ./scripts/rotate-client-cert.sh [ttl-minutes]
#
# Default TTL: 5 minutes.
#
# Each rotation produces:
#   - a fresh ECDSA P-256 keypair
#   - a unique serial number (current unix timestamp)
#   - a short-lived client certificate
#   - a PKCS12 identity bundle consumable by the demo app
#
# Improvements:
#   - explicit error reporting
#   - no hidden stderr
#   - dependency checks
#   - verbose execution logging
#   - safer diagnostics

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
require_cmd mktemp
require_cmd date

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(dirname "${SCRIPT_DIR}")"
PKI_DIR="${PROJECT_DIR}/target/pki"

PASSWORD="testtest42"
ALIAS="ayza-demo-client"

TTL_MINUTES="${1:-5}"

WORK_DIR="$(mktemp -d)"

cleanup() {
  rm -rf "${WORK_DIR}"
}

trap cleanup EXIT

# Convert MSYS/Git-Bash Unix-style paths to Windows-native paths so that the
# native OpenSSL binary can resolve them inside config files (it never sees
# MSYS path translation for strings embedded in files).
if command -v cygpath >/dev/null 2>&1; then
  PKI_DIR_NATIVE="$(cygpath -m "${PKI_DIR}")"
  WORK_DIR_NATIVE="$(cygpath -m "${WORK_DIR}")"
else
  PKI_DIR_NATIVE="${PKI_DIR}"
  WORK_DIR_NATIVE="${WORK_DIR}"
fi

log "Using PKI directory: ${PKI_DIR}"

if [[ ! -f "${PKI_DIR}/ca.crt" ]]; then
  echo "[ERROR] Missing CA certificate:"
  echo "  ${PKI_DIR}/ca.crt"
  echo ""
  echo "Run:"
  echo "  ./scripts/bootstrap-pki.sh"
  exit 1
fi

if [[ ! -f "${PKI_DIR}/ca.key" ]]; then
  echo "[ERROR] Missing CA private key:"
  echo "  ${PKI_DIR}/ca.key"
  exit 1
fi

# -----------------------------------------------------------------------------
# Cross-platform date arithmetic (GNU vs BSD/macOS)
# -----------------------------------------------------------------------------

log "Calculating certificate validity window"

if date -u -d "+${TTL_MINUTES} minutes" >/dev/null 2>&1; then
  START_DATE=$(date -u +'%Y%m%d%H%M%SZ')
  END_DATE=$(date -u -d "+${TTL_MINUTES} minutes" +'%Y%m%d%H%M%SZ')
else
  START_DATE=$(date -u +'%Y%m%d%H%M%SZ')
  END_DATE=$(date -u -v+${TTL_MINUTES}M +'%Y%m%d%H%M%SZ')
fi

echo "  Start: ${START_DATE}"
echo "  End:   ${END_DATE}"

# -----------------------------------------------------------------------------
# Generate serial
# -----------------------------------------------------------------------------

SERIAL_DEC=$(date +%s)
SERIAL_HEX=$(printf '%X' "${SERIAL_DEC}")

# openssl ca requires an even number of hex digits
if (( ${#SERIAL_HEX} % 2 )); then
  SERIAL_HEX="0${SERIAL_HEX}"
fi

echo "  Serial (dec): ${SERIAL_DEC}"
echo "  Serial (hex): ${SERIAL_HEX}"

# -----------------------------------------------------------------------------
# Minimal CA database scaffolding for openssl ca
# -----------------------------------------------------------------------------

log "Preparing temporary OpenSSL CA database"

mkdir -p "${WORK_DIR}/ca-db"

touch "${WORK_DIR}/ca-db/index.txt"

echo "${SERIAL_HEX}" > "${WORK_DIR}/ca-db/serial"

cat > "${WORK_DIR}/openssl.cnf" <<EOF
[ca]
default_ca = CA_default

[CA_default]
new_certs_dir  = ${WORK_DIR_NATIVE}/ca-db
database       = ${WORK_DIR_NATIVE}/ca-db/index.txt
serial         = ${WORK_DIR_NATIVE}/ca-db/serial
certificate    = ${PKI_DIR_NATIVE}/ca.crt
private_key    = ${PKI_DIR_NATIVE}/ca.key
default_md     = sha256
policy         = policy_loose
preserve       = no
unique_subject = no
email_in_dn    = no
copy_extensions = none
rand_serial    = no

[policy_loose]
commonName       = supplied
organizationName = optional
serialNumber     = optional

[v3_client]
basicConstraints = CA:false
extendedKeyUsage = clientAuth
keyUsage         = digitalSignature, keyEncipherment
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid,issuer

[req]
distinguished_name = req_distinguished_name
prompt = no

[req_distinguished_name]
CN = ayza-demo-client
O = Test
serialNumber = ${SERIAL_DEC}
EOF

# -----------------------------------------------------------------------------
# Generate fresh EC client keypair
# -----------------------------------------------------------------------------

log "Generating fresh ECDSA P-256 client keypair"

openssl ecparam \
  -name prime256v1 \
  -genkey \
  -noout \
  -out "${WORK_DIR}/client.key"

# -----------------------------------------------------------------------------
# Generate CSR
# -----------------------------------------------------------------------------

log "Generating client CSR"

openssl req \
  -new \
  -key "${WORK_DIR}/client.key" \
  -config "${WORK_DIR}/openssl.cnf" \
  -out "${WORK_DIR}/client.csr"

# -----------------------------------------------------------------------------
# Sign certificate
# -----------------------------------------------------------------------------

log "Signing client certificate with test CA"

openssl ca \
  -batch \
  -config "${WORK_DIR}/openssl.cnf" \
  -extensions v3_client \
  -startdate "${START_DATE}" \
  -enddate "${END_DATE}" \
  -in "${WORK_DIR}/client.csr" \
  -out "${WORK_DIR}/client.crt"

# -----------------------------------------------------------------------------
# Export PKCS12 bundle
# -----------------------------------------------------------------------------

log "Building client PKCS12 identity bundle"

openssl pkcs12 -export \
  -inkey "${WORK_DIR}/client.key" \
  -in "${WORK_DIR}/client.crt" \
  -certfile "${PKI_DIR}/ca.crt" \
  -name "${ALIAS}" \
  -out "${WORK_DIR}/client-identity.p12.tmp" \
  -passout "pass:${PASSWORD}"

# -----------------------------------------------------------------------------
# Atomically replace the active identity
# -----------------------------------------------------------------------------

log "Installing rotated client identity"

mv "${WORK_DIR}/client-identity.p12.tmp" \
   "${PKI_DIR}/client-identity.p12"

# -----------------------------------------------------------------------------
# Final summary
# -----------------------------------------------------------------------------

SUBJECT=$(openssl x509 \
  -in "${WORK_DIR}/client.crt" \
  -noout \
  -subject | sed 's/^subject=//')

SERIAL=$(openssl x509 \
  -in "${WORK_DIR}/client.crt" \
  -noout \
  -serial | sed 's/^serial=//')

echo ""
echo "Rotation complete:"
echo ""
echo "  Identity: ${PKI_DIR}/client-identity.p12"
echo "  Subject:  ${SUBJECT}"
echo "  Serial:   ${SERIAL}"
echo "  Alias:    ${ALIAS}"
echo "  TTL:      ${TTL_MINUTES} minutes"
echo "  Expires:  ${END_DATE}"
echo ""