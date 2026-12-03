#!/bin/bash
set -e

# Nếu KEYSTORE_PASSWORD chưa có, sinh ngẫu nhiên an toàn cho container
if [ -z "$KEYSTORE_PASSWORD" ]; then
    export KEYSTORE_PASSWORD=$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')
fi

mkdir -p /app/certs

# Tự động sinh keystore SSL PKCS12 tự ký nếu chưa có (ưu tiên keystore gắn từ ./certs trên host)
if [ ! -f /app/certs/keystore.p12 ]; then
    umask 077
    san="dns:localhost,ip:127.0.0.1,dns:mailapp-server"
    if [ -n "${TLS_PUBLIC_HOST:-}" ]; then
        if [[ "$TLS_PUBLIC_HOST" == *:* || "$TLS_PUBLIC_HOST" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
            san="$san,ip:$TLS_PUBLIC_HOST"
        else
            san="$san,dns:$TLS_PUBLIC_HOST"
        fi
    fi
    echo "[INFO] Đang tự động sinh keystore SSL PKCS12 tự ký tại /app/certs/keystore.p12..."
    keytool -genkeypair -alias mailapp -keyalg RSA -keysize 2048 -storetype PKCS12 \
        -keystore /app/certs/keystore.p12 -validity 365 \
        -storepass:env KEYSTORE_PASSWORD -keypass:env KEYSTORE_PASSWORD \
        -dname "CN=MailApp Server, OU=PTIT, O=FinalProject, L=Hanoi, C=VN" \
        -ext "SAN=$san"
fi
if [ ! -f /app/certs/mailapp.cer ]; then
    keytool -exportcert -alias mailapp -keystore /app/certs/keystore.p12 \
        -storetype PKCS12 -storepass:env KEYSTORE_PASSWORD -rfc -file /app/certs/mailapp.cer
fi

exec java -Djava.security.egd=file:/dev/./urandom \
    -Dserver.ssl.key-store=file:/app/certs/keystore.p12 \
    -Dserver.ssl.key-store-password="$KEYSTORE_PASSWORD" \
    -jar app.jar "$@"

