#!/usr/bin/env bash
# Initialisation de la PKI agents du Control Center (L26, CC-ADR-036) :
# CA dédiée, certificat serveur mTLS, keystore/truststore PKCS12. La clé privée
# de la CA ne quitte jamais ce répertoire protégé et n'est jamais stockée en base.
#
# Usage : tools/pki/cc-pki-init.sh [--out DIR] [--mtls-port PORT] [--days N]
# Sortie : ca.crt, ca.key (0600), server.crt, server.key (0600),
#          mtls-keystore.p12, mtls-truststore.p12, mtls.env (0600).
# Aucun mot de passe n'est affiché : il est écrit uniquement dans mtls.env.
set -euo pipefail

# Git Bash convertit les chemins « /O=… » des sujets X.509 ; OPENSSL_CONF peut
# pointer vers un fichier absent (pilotes PostgreSQL Windows).
export MSYS2_ARG_CONV_EXCL='*'
unset OPENSSL_CONF || true

umask 077

OUT=""
MTLS_PORT="8444"
DAYS="3650"
while [ $# -gt 0 ]; do
  case "$1" in
    --out) OUT="$2"; shift 2 ;;
    --mtls-port) MTLS_PORT="$2"; shift 2 ;;
    --days) DAYS="$2"; shift 2 ;;
    *) echo "Option inconnue : $1" >&2; exit 2 ;;
  esac
done

if ! command -v openssl >/dev/null 2>&1; then
  echo "openssl est requis" >&2
  exit 2
fi
if [ -z "$OUT" ]; then
  echo "--out DIR est requis (répertoire hors dépôt, permissions 0700)" >&2
  exit 2
fi
if [ -e "$OUT/ca.key" ]; then
  echo "Refus : $OUT contient déjà une CA ; utiliser un répertoire vierge" >&2
  exit 2
fi

mkdir -p "$OUT"
chmod 700 "$OUT"
# Travail en chemins relatifs : openssl natif Windows ne résout pas les chemins MSYS (/tmp, /c).
cd "$OUT"

random_password() {
  openssl rand -base64 24 | tr -d '\r\n'
}

KEYSTORE_PASSWORD="${CC_PKI_KEYSTORE_PASSWORD:-$(random_password)}"
TRUSTSTORE_PASSWORD="${CC_PKI_TRUSTSTORE_PASSWORD:-$(random_password)}"
export CC_PKI_KEYSTORE_PASSWORD="$KEYSTORE_PASSWORD"
export CC_PKI_TRUSTSTORE_PASSWORD="$TRUSTSTORE_PASSWORD"

openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:prime256v1 -out ca.key 2>/dev/null
openssl req -x509 -new -key ca.key -sha256 -days "$DAYS" \
  -subj "/O=Authority Control Center/CN=Authority Control Center Agent CA" \
  -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
  -addext "keyUsage=critical,keyCertSign,cRLSign" \
  -addext "subjectKeyIdentifier=hash" \
  -out ca.crt 2>/dev/null

openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:prime256v1 -out server.key 2>/dev/null
openssl req -new -key server.key \
  -subj "/O=Authority Control Center/CN=control-center-mtls" \
  -out server.csr 2>/dev/null
cat > server.ext <<'EOF'
basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
subjectAltName=DNS:localhost,IP:127.0.0.1
EOF
openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key \
  -CAcreateserial -days "$DAYS" -sha256 -extfile server.ext \
  -out server.crt 2>/dev/null

openssl pkcs12 -export -name cc-agent-mtls -inkey server.key -in server.crt \
  -certfile ca.crt -out mtls-keystore.p12 \
  -passout env:CC_PKI_KEYSTORE_PASSWORD 2>/dev/null
# Truststore PKCS12 : l'export OpenSSL « -nokeys » n'est pas relu par le
# KeyStore de Java (ancre de confiance invisible), donc keytool importe la CA
# (mot de passe passé par l'environnement, jamais en argument).
if ! command -v keytool >/dev/null 2>&1; then
  echo "keytool est requis pour le truststore PKCS12 (JDK/JRE 21 : renseigner JAVA_HOME ou PATH)" >&2
  exit 2
fi
keytool -importcert -noprompt -alias cc-agent-ca -file ca.crt \
  -keystore mtls-truststore.p12 -storetype PKCS12 \
  -storepass:env CC_PKI_TRUSTSTORE_PASSWORD >/dev/null

rm -f server.csr server.ext ca.srl

if command -v cygpath >/dev/null 2>&1; then
  ABS_OUT="$(cygpath -w "$(pwd)")"
else
  ABS_OUT="$(pwd)"
fi
ABS_OUT="${ABS_OUT//\\//}"

cat > mtls.env <<EOF
# Généré par tools/pki/cc-pki-init.sh — ne pas versionner, permissions 0600.
CC_AGENT_PKI_ENABLED=true
CC_AGENT_PKI_CA_CERT_FILE=$ABS_OUT/ca.crt
CC_AGENT_PKI_CA_KEY_FILE=$ABS_OUT/ca.key
CC_AGENT_PKI_MTLS_PORT=$MTLS_PORT
CC_AGENT_PKI_MTLS_KEYSTORE=$ABS_OUT/mtls-keystore.p12
CC_AGENT_PKI_MTLS_KEYSTORE_PASSWORD='$KEYSTORE_PASSWORD'
CC_AGENT_PKI_MTLS_TRUSTSTORE=$ABS_OUT/mtls-truststore.p12
CC_AGENT_PKI_MTLS_TRUSTSTORE_PASSWORD='$TRUSTSTORE_PASSWORD'
EOF
chmod 600 mtls.env ca.key server.key 2>/dev/null || true

echo "PKI agents initialisée dans $ABS_OUT"
echo "CA : $(openssl x509 -in ca.crt -noout -fingerprint -sha256 | cut -d= -f2)"
echo "Port mTLS : $MTLS_PORT — variables dans mtls.env (secrets non affichés)"
