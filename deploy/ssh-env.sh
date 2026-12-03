#!/usr/bin/env bash
# Source from an Ubuntu runner step. Never print the SSH key or secret values.
set -Eeuo pipefail

: "${VPS_HOST:?Missing VPS_HOST}"
: "${VPS_PORT:?Missing VPS_PORT}"
: "${VPS_USER:?Missing VPS_USER}"
: "${VPS_SSH_KEY:?Missing VPS_SSH_KEY}"
: "${VPS_WORKDIR:?Missing VPS_WORKDIR}"
: "${VPS_SSH_HOST_FINGERPRINT:?Set the verified public SSH host fingerprint repository secret or variable}"

[[ "$VPS_HOST" =~ ^[A-Za-z0-9][A-Za-z0-9.:-]*$ || "$VPS_HOST" =~ ^:[0-9A-Fa-f:]+$ ]] || { echo "Invalid SSH host." >&2; exit 1; }
[[ "$VPS_PORT" =~ ^[0-9]{1,5}$ ]] && (( 10#$VPS_PORT >= 1 && 10#$VPS_PORT <= 65535 )) || { echo "Invalid SSH port." >&2; exit 1; }
VPS_PORT=$((10#$VPS_PORT))
[[ "$VPS_USER" =~ ^[A-Za-z_][A-Za-z0-9_.-]*$ ]] || { echo "Invalid SSH user." >&2; exit 1; }
[[ "$VPS_WORKDIR" =~ ^(/[A-Za-z0-9_.-]+)+$ && "$VPS_WORKDIR/" != *"/../"* && "$VPS_WORKDIR/" != *"/./"* ]] || { echo "VPS_WORKDIR must be an absolute dedicated directory without spaces or traversal." >&2; exit 1; }
# Accept a bare fingerprint or the complete output of ssh-keygen -lf.
# Never trust a scanned key unless it matches the independently supplied digest.
expected_fingerprint=$(python3 - <<'PY'
import os, re
raw = os.environ["VPS_SSH_HOST_FINGERPRINT"].strip()
matches = re.findall(r'(?<![A-Za-z0-9+/])SHA256:([A-Za-z0-9+/]{43})=?(?![A-Za-z0-9+/=])', raw)
if not matches and re.fullmatch(r'[A-Za-z0-9+/]{43}=?', raw):
    matches = [raw.rstrip("=")]
if len(matches) != 1:
    raise SystemExit("Invalid SSH host fingerprint. Provide the SHA256 digest from the VPS ED25519 host key.")
print("SHA256:" + matches[0])
PY
)

ssh_dir=$(mktemp -d)
trap 'rm -rf -- "$ssh_dir"' EXIT
umask 077
printf '%s\n' "$VPS_SSH_KEY" | tr -d '\r' > "$ssh_dir/key"
unset VPS_SSH_KEY
ssh-keyscan -T 15 -p "$VPS_PORT" -t ed25519 "$VPS_HOST" > "$ssh_dir/scanned" 2>/dev/null
while IFS= read -r key_line; do
    [[ "$key_line" == \#* || -z "$key_line" ]] && continue
    fingerprint=$(printf '%s\n' "$key_line" | ssh-keygen -l -E sha256 -f - | awk '{print $2}')
    if [[ "$fingerprint" == "$expected_fingerprint" ]]; then
        printf '%s\n' "$key_line" >> "$ssh_dir/known_hosts"
    fi
done < "$ssh_dir/scanned"
[[ -s "$ssh_dir/known_hosts" ]] || { echo "SSH host fingerprint mismatch; deployment refused." >&2; exit 1; }

SSH=(ssh -F /dev/null -i "$ssh_dir/key" -p "$VPS_PORT" -l "$VPS_USER"
     -o BatchMode=yes -o IdentitiesOnly=yes -o StrictHostKeyChecking=yes
     -o "UserKnownHostsFile=$ssh_dir/known_hosts" -o GlobalKnownHostsFile=/dev/null
     -o ConnectTimeout=20 -o ServerAliveInterval=15 -o ServerAliveCountMax=4
     "$VPS_HOST")

# Optional public HTTPS endpoint; otherwise use the SSH host on the default port.
# Return normalized, shell-safe hostname, port and base URL for the remote script.
mapfile -t endpoint < <(python3 - <<'PY'
import ipaddress, os, re
from urllib.parse import urlsplit

host = os.environ["VPS_HOST"]
default = f"https://[{host}]:8443" if ":" in host else f"https://{host}:8443"
url = urlsplit(os.environ.get("VPS_PUBLIC_URL") or default)
if url.scheme != "https" or not url.hostname or url.username or url.password or url.path not in ("", "/") or url.query or url.fragment:
    raise SystemExit("VPS_PUBLIC_URL must be a bare HTTPS origin.")
host = url.hostname
try:
    ip = ipaddress.ip_address(host)
    host = str(ip)
    authority = f"[{ip}]" if ip.version == 6 else str(ip)
except ValueError:
    if not re.fullmatch(r"[a-zA-Z0-9](?:[a-zA-Z0-9.-]*[a-zA-Z0-9])?", host):
        raise SystemExit("Invalid public hostname.")
    authority = host
port = url.port or 443
if not 1 <= port <= 65535:
    raise SystemExit("Invalid public port.")
print(host)
print(port)
print(f"https://{authority}:{port}")
PY
)
[[ "${#endpoint[@]}" == 3 ]] || { echo "Invalid public endpoint." >&2; exit 1; }
PUBLIC_HOST=${endpoint[0]}
PUBLIC_PORT=${endpoint[1]}
PUBLIC_URL=${endpoint[2]}
