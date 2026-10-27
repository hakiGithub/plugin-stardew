#!/usr/bin/env bash
# 诊断本机 Docker 网络：哪些加速源可用、哪些镜像拉得到。
#
# 为什么需要：这台开发机的 WSL DNS 把 hub.docker.com 与 registry-1.docker.io
# 都解析成 127.0.0.1（链路上有 DNS 劫持，公共 DNS 也返回伪造地址），
# 所以 docker pull 直连必然失败，必须走加速源。
#
# 用法：
#   bash scripts/diagnose-docker-net.sh            # 全部检查
#   bash scripts/diagnose-docker-net.sh --quick    # 只查加速源
set -uo pipefail

MIRRORS=(
    "docker.1panel.live"
    "docker.m.daocloud.io"
    "dockerproxy.com"
    "hub-mirror.c.163.com"
)

# 探测用的镜像：一个公共镜像 + 本项目要用的两个
PROBES=(
    "library/alpine:latest"
    "sdvd/server:latest"
    "sdvd/steam-service:latest"
)

quick=0
[ "${1:-}" = "--quick" ] && quick=1

echo "==================== DNS 状态 ===================="
for d in registry-1.docker.io hub.docker.com; do
    ip=$(getent hosts "$d" 2>/dev/null | awk '{print $1}' | head -1)
    if [ "$ip" = "127.0.0.1" ]; then
        printf '  %-24s -> 127.0.0.1  ✗ 被污染，直连不可用\n' "$d"
    elif [ -n "$ip" ]; then
        printf '  %-24s -> %s  ✓\n' "$d" "$ip"
    else
        printf '  %-24s -> 解析失败\n' "$d"
    fi
done

[ "$quick" -eq 1 ] && { echo ""; echo "(--quick 模式，跳过镜像探测)"; exit 0; }

echo ""
echo "==================== 加速源连通性 ===================="
usable=()
for m in "${MIRRORS[@]}"; do
    # registry v2 返回 200/401 都算在线
    code=$(timeout 12 curl -s -o /dev/null -w "%{http_code}" "https://${m}/v2/" 2>/dev/null)
    case "$code" in
        200|401) printf '  %-28s ✓ 在线\n' "$m"; usable+=("$m") ;;
        000|"")  printf '  %-28s ✗ 不可达\n' "$m" ;;
        *)       printf '  %-28s ? HTTP %s\n' "$m" "$code" ;;
    esac
done

if [ ${#usable[@]} -eq 0 ]; then
    echo ""
    echo "没有可用的加速源，无法继续镜像检查。"
    exit 1
fi

echo ""
echo "==================== 镜像可达性 ===================="
echo "（注意：本地已缓存的镜像不参与判断，避免缓存掩盖「远程不存在」）"
echo ""
printf '  %-24s' "镜像"
for m in "${usable[@]}"; do printf '%-22s' "$(echo "$m" | cut -c1-20)"; done
echo ""

for ref in "${PROBES[@]}"; do
    printf '  %-24s' "$ref"
    for m in "${usable[@]}"; do
        if docker image inspect "${m}/${ref}" >/dev/null 2>&1; then
            printf '%-22s' "已缓存"
        elif timeout 45 docker manifest inspect "${m}/${ref}" >/dev/null 2>&1; then
            printf '%-22s' "✓ 可拉"
        else
            printf '%-22s' "✗"
        fi
    done
    echo ""
done

echo ""
echo "提示：某镜像在所有源上都 ✗，可能只是加速源未覆盖该仓库，"
echo "      不代表镜像不存在。可换更多源或稍后重试。"