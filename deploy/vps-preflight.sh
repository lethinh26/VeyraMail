#!/usr/bin/env bash
# Read-only checks: do not prune shared Docker state or disclose .env values.
set -Eeuo pipefail
workdir=$1
for cmd in bash flock tar openssl docker df; do
    command -v "$cmd" >/dev/null || { echo "Missing VPS command: $cmd" >&2; exit 1; }
done
docker compose version
docker_root=$(docker info --format '{{.DockerRootDir}}')
work_fs=$workdir
while [[ ! -d "$work_fs" ]]; do
    work_fs=$(dirname -- "$work_fs")
done

echo "VPS filesystem capacity (read-only):"
paths=("$work_fs" "$docker_root")
if [[ -d /var/lib/containerd ]]; then
    paths+=(/var/lib/containerd)
fi
df -h -- "${paths[@]}"
df -i -- "${paths[@]}"
echo "Docker storage totals (read-only):"
docker system df

# Leave headroom for a compressed bundle, unpacked layers and initial MySQL data.
insufficient=0
for path in "${paths[@]}"; do
    available=$(df -Pk -- "$path" | awk 'NR == 2 {print $4}')
    if [[ ! "$available" =~ ^[0-9]+$ ]] || (( available < 2097152 )); then
        echo "Insufficient deployment disk headroom (need at least 2 GiB free)." >&2
        insufficient=1
    fi
done
if (( insufficient )); then
    echo "Free or expand storage on the affected filesystem; shared Docker state was not pruned." >&2
    exit 1
fi
echo "VPS disk preflight passed."
