#!/usr/bin/env bash
#
# e2e-down.sh —— 停止并清理 E2E 沙箱
#
# 默认**保留存档卷**：存档是玩家的共同财产，清掉就没了。
# 只有显式 --purge 才会删除存档，并且要求再确认一次。
#
# 用法见 --help。

set -euo pipefail

# shellcheck source=lib/e2e-common.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib/e2e-common.sh"

PURGE=0
ASSUME_YES=0
KEEP_VOLUMES=0
REMOVE_RUN_DIR=0

usage() {
    cat <<'EOF'
e2e-down.sh —— 停止星露谷 E2E 沙箱

用法：
  scripts/e2e-down.sh [选项]

选项：
  --purge            连同**存档卷**一起删除（不可恢复）。默认保留存档。
  --yes              跳过 --purge 的交互确认（CI 用）。仅配合 --purge 生效。
  --keep-volumes     保留全部卷（与默认相同；显式写出便于脚本自解释）
  --rm-run-dir       顺带删除 .local-e2e/（渲染出的 compose 文件与 settings/diagnostics）
  -h, --help         显示本帮助

默认行为：
  · 停止并删除容器与网络
  · **保留**存档卷 <项目名>_saves、游戏文件卷 <项目名>_game-data、登录态卷 <项目名>_steam-session
  · 下次 scripts/e2e-up.sh 直接从已有状态继续（不必重新下载游戏、不必重过 Steam Guard）

--purge 会删除的卷：
  · <项目名>_saves         存档（不可恢复！）
  · <项目名>_game-data     游戏文件（约 1.5 GB，下次要重新下载）
  · <项目名>_steam-session Steam 登录态（下次要重新登录 + Steam Guard）
EOF
    print_safety_note
}

while [ $# -gt 0 ]; do
    case "$1" in
        --purge) PURGE=1 ;;
        --yes | -y) ASSUME_YES=1 ;;
        --keep-volumes) KEEP_VOLUMES=1 ;;
        --rm-run-dir) REMOVE_RUN_DIR=1 ;;
        -h | --help)
            usage
            exit 0
            ;;
        *)
            log_error "未知参数：$1"
            usage
            exit 2
            ;;
    esac
    shift
done

require_prereqs
require_repo_root
require_env_file

# 配置可能已损坏（例如端口写错），但「停止」不该被配置错误挡住：
# 渲染失败时退回默认项目名继续清理，保证总能把容器收掉。
if ! render_compose 2>/dev/null; then
    log_warn "配置渲染失败，按默认项目名 ${E2E_PROJECT_DEFAULT} 继续清理。"
    E2E_PROJECT="$E2E_PROJECT_DEFAULT"
    if [ ! -f "$(rendered_compose_file)" ]; then
        # compose 需要一个可用的文件；用模板渲染一份最小可用的。
        ensure_run_dir
        sed "s/PLACEHOLDER_PROJECT/${E2E_PROJECT_DEFAULT}/g" "$E2E_COMPOSE_FILE" > "$(rendered_compose_file)" || true
    fi
else
    E2E_PROJECT="$(sed -n -E 's/^name:[[:space:]]*(.*)$/\1/p' "$(rendered_compose_file)" | head -n 1)"
    E2E_PROJECT="${E2E_PROJECT:-$E2E_PROJECT_DEFAULT}"
fi

log_step "停止沙箱（项目 ${E2E_PROJECT}）"

containers="$(docker ps -a --filter "label=com.docker.compose.project=${E2E_PROJECT}" --format '{{.Name}}' 2>/dev/null || true)"
if [ -z "$containers" ]; then
    log_info "没有发现本项目的容器（可能已经停过）。"
else
    printf '         待停止：%s\n' $(printf '%s' "$containers" | tr '\n' ' ') >&2
fi

if [ "$PURGE" -eq 1 ]; then
    log_warn "--purge：将删除容器、网络，以及下面这些卷（含存档）："
    for v in "${E2E_PROJECT}_saves" "${E2E_PROJECT}_game-data" "${E2E_PROJECT}_steam-session" "${E2E_PROJECT}_discord-bot-data" "${E2E_PROJECT}_proxy-data"; do
        exists=""
        if docker volume inspect "$v" >/dev/null 2>&1; then exists="（存在）"; fi
        printf '         · %s%s\n' "$v" "$exists" >&2
    done

    if [ "$ASSUME_YES" -ne 1 ]; then
        if [ -t 0 ]; then
            printf '%s\n' "        ${C_BOLD}存档将被永久删除。确认请输入项目名（${E2E_PROJECT}）：${C_RESET}" >&2
            read -r answer
            if [ "$answer" != "$E2E_PROJECT" ]; then
                fail "输入不匹配，已取消（没有删除任何东西）。"
            fi
        else
            fail "非交互环境删存档必须显式加 --yes。" \
                "确认后重跑：scripts/e2e-down.sh --purge --yes"
        fi
    fi
fi

set +e
if [ "$PURGE" -eq 1 ]; then
    compose down --volumes --remove-orphans 2>&1 | sed 's/^/         /' >&2
    DOWN_RC=${PIPESTATUS[0]}
else
    compose down --remove-orphans 2>&1 | sed 's/^/         /' >&2
    DOWN_RC=${PIPESTATUS[0]}
fi
set -e

if [ "$DOWN_RC" -ne 0 ]; then
    log_warn "compose down 返回非 0（${DOWN_RC}），尝试按容器前缀兜底清理。"
    leftover="$(docker ps -aq --filter "name=^${E2E_PROJECT}-" 2>/dev/null || true)"
    if [ -n "$leftover" ]; then
        # shellcheck disable=SC2086
        docker rm -f $leftover >/dev/null 2>&1 || true
    fi
    docker network rm "${E2E_PROJECT}_default" >/dev/null 2>&1 || true
fi

# 兜底：项目标签下漏网的容器
leftover="$(docker ps -aq --filter "label=com.docker.compose.project=${E2E_PROJECT}" 2>/dev/null || true)"
if [ -n "$leftover" ]; then
    log_warn "仍有残留容器，强制删除。"
    # shellcheck disable=SC2086
    docker rm -f $leftover >/dev/null 2>&1 || true
fi

log_ok "容器与网络已清理。"

# ---------------------------------------------------------------------------
# 卷
# ---------------------------------------------------------------------------

saves_vol="${E2E_PROJECT}_saves"
game_vol="${E2E_PROJECT}_game-data"
session_vol="${E2E_PROJECT}_steam-session"

vol_exists() { docker volume inspect "$1" >/dev/null 2>&1; }

if [ "$PURGE" -eq 1 ]; then
    for v in "$saves_vol" "$game_vol" "$session_vol" "${E2E_PROJECT}_discord-bot-data" "${E2E_PROJECT}_proxy-data"; do
        if vol_exists "$v"; then
            if docker volume rm "$v" >/dev/null 2>&1; then
                log_ok "已删除卷 ${v}"
            else
                log_warn "删除卷 ${v} 失败（可能仍被别的容器挂着）。"
            fi
        fi
    done
    log_warn "存档已删除，无法恢复。"
else
    log_ok "已保留卷（存档安全）："
    if vol_exists "$saves_vol"; then
        log_dim "  · ${saves_vol}         存档"
    else
        log_dim "  · ${saves_vol}         尚未创建（本次还没跑过完整启动）"
    fi
    vol_exists "$game_vol" && log_dim "  · ${game_vol}      游戏文件（保留可免去 1.5 GB 重下载）"
    vol_exists "$session_vol" && log_dim "  · ${session_vol}   Steam 登录态（保留可免去重新登录）"
    hint "要彻底丢弃这套沙箱（含存档）：" "scripts/e2e-down.sh --purge"
fi

if [ "$REMOVE_RUN_DIR" -eq 1 ]; then
    if [ -d "$E2E_RUN_DIR" ]; then
        rm -rf -- "$E2E_RUN_DIR"
        log_ok "已删除 ${E2E_RUN_DIR#"${E2E_REPO_ROOT}/"}（渲染产物与 settings/diagnostics）"
    fi
fi

log_step "完成"
hint "下一步：" "scripts/e2e-up.sh              重新拉起（存档仍在）"
exit 0
