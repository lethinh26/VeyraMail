#!/usr/bin/env bash
# Executed on the VPS from the incoming release bundle (Docker Compose v2).
set -Eeuo pipefail
umask 077
root=$1
sha=$2
public_host=$3
public_port=$4
public_url=$5
incoming="$root/.incoming-$sha"
[[ "$sha" =~ ^[a-f0-9]{40}$ ]] || exit 1
[[ "$root" =~ ^(/[A-Za-z0-9_.-]+)+$ && "$root/" != *"/../"* && "$root/" != *"/./"* ]] || exit 1
[[ "$public_host" =~ ^[A-Za-z0-9.:]+([A-Za-z0-9.:-]*[A-Za-z0-9])?$ && "$public_port" =~ ^[0-9]+$ ]] || exit 1
[[ "$public_url" == "https://$public_host:$public_port" || "$public_url" == "https://[$public_host]:$public_port" ]] || exit 1

exec 9>"$root/.deploy.lock"
flock -w 600 9
trap 'rm -rf -- "$incoming"' EXIT
command -v openssl >/dev/null
docker info --format '{{.OSType}}/{{.Architecture}}'
docker compose version
if [[ ! -e "$root/.env" ]]; then
    # Do not silently regenerate encryption keys for an existing database.
    for volume in mysql_data server_certs mail_audit_receipts; do
        if docker volume inspect "veyramail_$volume" >/dev/null 2>&1; then
            echo "Existing persistent volumes but .env is missing; restore the original .env." >&2
            exit 1
        fi
    done
    # Generate secrets on the VPS, never in workflow output or Git.
    env_tmp=$(mktemp "$root/.env.XXXXXX")
    {
        printf 'MYSQL_DATABASE=mailapp_db\nMYSQL_USER=mailapp\n'
        printf 'MYSQL_ROOT_PASSWORD=%s\n' "$(openssl rand -hex 32)"
        printf 'DB_PASSWORD=%s\n' "$(openssl rand -hex 32)"
        printf 'JWT_SECRET=%s\n' "$(openssl rand -hex 48)"
        printf 'AES_KEY=%s\n' "$(openssl rand -base64 32)"
        printf 'KEYSTORE_PASSWORD=%s\n' "$(openssl rand -hex 24)"
        printf 'ADMIN_INITIAL_PASSWORD=A1%s\n' "$(openssl rand -hex 16)"
        printf 'SERVER_PORT=%s\n' "$public_port"
        printf 'GOOGLE_REDIRECT_URI=%s/api/oauth2/callback\n' "$public_url"
        printf 'GOOGLE_CLIENT_ID=\nGOOGLE_CLIENT_SECRET=\n'
    } > "$env_tmp"
    mv "$env_tmp" "$root/.env"
    echo "Created persistent .env on VPS."
fi
chmod 600 "$root/.env"
export TLS_PUBLIC_HOST="$public_host"
export SERVER_IMAGE="veyramail-server:$sha"
compose=(docker compose --project-name veyramail --env-file "$root/.env")
candidate=("${compose[@]}" -f "$incoming/compose.yml")
"${candidate[@]}" config --quiet
docker load -i "$incoming/server.tar.gz"
docker image inspect "$SERVER_IMAGE" >/dev/null
if [[ "$(docker image inspect --format '{{.Architecture}}' "$SERVER_IMAGE")" != "$(docker version --format '{{.Server.Arch}}')" ]]; then
    echo "VPS architecture does not match the server image." >&2
    exit 1
fi

previous_image=""
if [[ -s "$root/current-image" && -s "$root/compose.yml" ]]; then
    read -r previous_image < "$root/current-image"
fi

rollback() {
    echo "Deployment failed; inspect containers on the VPS." >&2
    "${candidate[@]}" ps || true
    if [[ "$previous_image" =~ ^veyramail-server:[a-f0-9]{40}$ ]] && docker image inspect "$previous_image" >/dev/null 2>&1; then
        echo "Attempting rollback to the previous healthy image (database schema is not reverted)." >&2
        SERVER_IMAGE="$previous_image" "${compose[@]}" -f "$root/compose.yml" up -d --wait --wait-timeout 300 --no-build --pull missing mysql mail-server || \
            echo "Rollback did not become healthy; manual recovery required." >&2
    fi
}

if ! "${candidate[@]}" up -d --wait --wait-timeout 300 --no-build --pull missing mysql mail-server; then
    rollback
    exit 1
fi
if ! "${candidate[@]}" exec -T mail-server cat /app/certs/mailapp.cer > "$incoming/mailapp.cer"; then
    rollback
    exit 1
fi
if [[ "$public_host" == *:* || "$public_host" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    identity=(-verify_ip "$public_host")
else
    identity=(-verify_hostname "$public_host")
fi
if ! openssl verify -CAfile "$incoming/mailapp.cer" "${identity[@]}" "$incoming/mailapp.cer"; then
    echo "TLS certificate does not cover the configured public host or has expired." >&2
    rollback
    exit 1
fi

# Save only after health and certificate checks. The certificate is public;
# the PKCS12 private key never leaves its Docker volume.
mkdir -p "$root/public"
cp "$incoming/mailapp.cer" "$root/public/mailapp.cer.tmp"
mv "$root/public/mailapp.cer.tmp" "$root/public/mailapp.cer"
printf '%s\n' "$public_url" > "$root/public/server-url.txt.tmp"
mv "$root/public/server-url.txt.tmp" "$root/public/server-url.txt"
cp "$incoming/compose.yml" "$root/compose.yml.tmp"
mv "$root/compose.yml.tmp" "$root/compose.yml"
printf '%s\n' "$SERVER_IMAGE" > "$root/current-image.tmp"
mv "$root/current-image.tmp" "$root/current-image"
printf 'SERVER_IMAGE=%s\nTLS_PUBLIC_HOST=%s\n' "$SERVER_IMAGE" "$TLS_PUBLIC_HOST" > "$root/deployment.env.tmp"
mv "$root/deployment.env.tmp" "$root/deployment.env"
"${candidate[@]}" ps
echo "Deployment healthy."
