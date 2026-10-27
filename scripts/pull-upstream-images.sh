#!/usr/bin/env bash
# 通过镜像加速源拉取上游镜像，并重打成本地标准名。
#
# 为什么需要这个：本机直连 registry-1.docker.io 不通（返回 000），
# 但 daocloud / 1panel 等加速源可用。拉下来后打回 sdvd/* 标签，
# 沙箱脚本就能按原本的镜像名工作，不需要改动。
set -euo pipefail

MIRROR="${MIRROR:-docker.1panel.live}"

pull_via_mirror() {
    local repo="$1" tag="$2"
    local mirrored="${MIRROR}/${repo}:${tag}"

    if docker image inspect "${repo}:${tag}" >/dev/null 2>&1; then
        echo "✓ 本地已有 ${repo}:${tag}，跳过"
        return 0
    fi

    echo "→ 拉取 ${mirrored}"
    if ! docker pull "$mirrored"; then
        echo "✗ 通过 ${MIRROR} 拉取失败"
        return 1
    fi
    docker tag "$mirrored" "${repo}:${tag}"
    echo "✓ 已标记为 ${repo}:${tag}"
}

echo "== 使用镜像源：${MIRROR} =="
echo ""

fail=0
pull_via_mirror sdvd/server        "${TAG:-latest}" || fail=1
pull_via_mirror sdvd/steam-service "${TAG:-latest}" || fail=1

echo ""
if [ "$fail" -eq 0 ]; then
    echo "✅ 上游镜像已就绪："
    docker images --format '  {{.Repository}}:{{.Tag}}  {{.Size}}' | grep sdvd || true
else
    echo "❌ 有镜像未能拉取。可用 MIRROR=<其他加速源> 重试。"
    echo "   先跑 scripts/diagnose-docker-net.sh 看哪些源在线。"
fi
exit "$fail"