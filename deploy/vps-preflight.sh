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

# Show only this stack's container state and recognizable startup errors.
# Do not dump environment variables, database contents or arbitrary application logs.
echo "VeyraMail container state:"
docker ps -a --filter label=com.docker.compose.project=veyramail \
    --format '{{.Names}} {{.Image}} {{.Status}}'
while IFS= read -r container; do
    [[ -n "$container" ]] || continue
    docker inspect --format '{{.Name}} exit={{.State.ExitCode}} oom={{.State.OOMKilled}} status={{.State.Status}}' "$container"
    docker logs --tail 100 "$container" 2>&1 |
        grep -Ei 'CPU does not support|fatal glibc|error while loading shared libraries|exec format error|no space left on device|permission denied|cannot execute|cannot open shared object|command not found' |
        tail -n 12 || true
done < <(docker ps -aq --filter label=com.docker.compose.project=veyramail --filter label=com.docker.compose.service=mysql)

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
