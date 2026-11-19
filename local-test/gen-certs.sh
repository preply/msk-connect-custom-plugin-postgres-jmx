#!/usr/bin/env bash
# Generates a throwaway self-signed cert for monitoring.us-east-1.amazonaws.com and a JVM truststore
# containing it. Test-only; output goes to local-test/certs (git-ignored).
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)/certs"
HOST="monitoring.us-east-1.amazonaws.com"
[ -f "$DIR/truststore.p12" ] && exit 0
mkdir -p "$DIR"
openssl req -x509 -newkey rsa:2048 -nodes -days 30 -keyout "$DIR/server.key" -out "$DIR/server.crt" \
  -subj "/CN=$HOST" -addext "subjectAltName=DNS:$HOST" 2>/dev/null
keytool -importcert -noprompt -alias cw -file "$DIR/server.crt" -keystore "$DIR/truststore.p12" \
  -storetype PKCS12 -storepass changeit >/dev/null
chmod 644 "$DIR"/*
echo "generated test certs in $DIR"
