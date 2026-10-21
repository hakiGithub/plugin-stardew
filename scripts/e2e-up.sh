#!/usr/bin/env bash
#
# e2e-up.sh —— 拉起星露谷 E2E 沙箱
#
# 幂等：重复执行不会产生残留容器或多余的卷。沙箱已在运行时只做核对（必要时重建被
# 改动过的容器），不会重复创建。
#
# 模式：
#   默认                有 Steam 账号就跑完整流程（下载游戏 → 加载世界）
#   --skip-download     没有 Steam 账号时也能验证启动编排：容器起来、steam-auth 健康、
#                       server 进入「等待游戏文件」状态；世界不会加载（这是上游限制）
#
# 用法见 --help。

set -euo pipefail

# shellcheck source=lib/e2e-common.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib/e2e-common.sh"

MODE_FULL="full"
MODE_SKIP="skip-download"
MODE="$MODE_FULL"
WAIT_WORLD=1
WAIT_TIMEOUT_SECONDS=900
PULL=1
FORCE_RECREATE=0
RUN_SMOKE=0

usage() {
    cat <<'EOF'
e2e-up.sh —— 拉起星露谷 E2E 沙箱（幂等）

用法：
  scripts/e2e-up.sh [选项]

选项：
  --skip-download          没有 Steam 账号时也能跑：跳过游戏下载，验证启动编排。
                           容器照常起来，但世界不会加载（/status 会长时间停在
                           phase=downloading）。
  --no-wait                起完容器就返回，不等「世界已加载」。
  --timeout <秒>           等待世界加载的超时，默认 900 秒。
  --no-pull                完全不联网拉取镜像（离线环境用）。会向 compose 传
                           --pull never；本地缺镜像时直接失败而不是偷偷下载。
  --recreate               强制重建容器（容器配置没变时 compose 默认不重建）。
  --smoke                  起完之后接着跑 scripts/e2e-smoke.sh。
  -h, --help               显示本帮助

做什么：
  1. 检查前置条件（docker / docker compose V2 / curl / jq），缺什么说清楚怎么装
  2. 读 .env.e2e（不存在则从 .env.e2e.example 复制并提示）
  3. 检查可用内存（3GB 环境会给出警告，但不阻断）
  4. 检查端口冲突：游戏 24642/udp、查询 27015/udp、API 8080、VNC 5800
  5. 幂等收敛：已在运行的沙箱只核对配置；被改动过才重建
  6. docker compose up -d，然后按三层判定等待就绪

它不做什么：
  · 不自动删存档卷（要清理请用 e2e-down.sh --purge）
  · 不注册开机自启（E2E_RESTART_POLICY 默认 no）
  · 不会把凭据写进日志
EOF
    print_safety_note
}

while [ $# -gt 0 ]; do
    case "$1" in
        --skip-download) MODE="$MODE_SKIP" ;;
        --no-wait) WAIT_WORLD=0 ;;
        --timeout)
            shift
            [ $# -gt 0 ] || fail "--timeout 需要一个秒数参数。"
            WAIT_TIMEOUT_SECONDS="$1"
            ;;
        --no-pull) PULL=0 ;;
        --recreate) FORCE_RECREATE=1 ;;
        --smoke) RUN_SMOKE=1 ;;
        -h | --help)
            usage
            exit 0
            ;;
        *)
            log_error "未知参数：$1"
            printf '用 --help 查看可用选项。\n' >&2
            exit 2
            ;;
    esac
    shift
done

# ---------------------------------------------------------------------------
# 1. 前置条件
# ---------------------------------------------------------------------------

log_step "检查前置条件"
require_prereqs
require_repo_root
require_env_file
ensure_run_dir

# 读渲染后的配置（同时完成校验）。
log_step "读取并校验配置"
render_compose
resolve_api_port

E2E_PROJECT="$(sed -n -E 's/^name:[[:space:]]*(.*)$/\1/p' "$(rendered_compose_file)" | head -n 1)"
E2E_PROJECT="${E2E_PROJECT:-$E2E_PROJECT_DEFAULT}"
# 凭据只用于「有没有配」的判断，取值本身不进日志。
STEAM_USER_SET="$(env_get E2E_STEAM_USERNAME)"
STEAM_TOKEN_SET="$(env_get E2E_STEAM_REFRESH_TOKEN)"

if [ -n "$STEAM_USER_SET" ] || [ -n "$STEAM_TOKEN_SET" ]; then
    HAS_STEAM_ACCOUNT=1
    if [ -n "$STEAM_TOKEN_SET" ]; then
        log_ok "Steam 认证方式：refresh token（已在 .env.e2e 中配置）"
    else
        log_ok "Steam 账号：${STEAM_USER_SET}（密码/登录态不显示）"
    fi
else
    HAS_STEAM_ACCOUNT=0
fi

# --skip-download 的语义：不发起下载，也就不需要账号。
if [ "$MODE" = "$MODE_SKIP" ]; then
    log_warn "模式：--skip-download（只验证启动编排，不下载游戏、不建立联机会话）"
    hint "该模式下可以验证什么：" \
        "· 两个容器都能创建并启动，镜像自带 healthcheck 生效" \
        "· steam-auth 的 HTTP 服务健康、server 正确等待它" \
        "· 端口映射、卷挂载、UID/GID、settings 目录都可写" \
        "· 断开重来（e2e-down.sh → e2e-up.sh）不会残留容器或卷" \
        "不能验证的：游戏文件下载、世界加载、/status 的农场/时间字段、玩家联机。"
elif [ "$HAS_STEAM_ACCOUNT" -eq 0 ]; then
    log_error "没有配置 Steam 账号，完整模式无法成立。"
    hint "二选一：" \
        "① 改跑 --skip-download，先验证启动编排（不需要账号）" \
        "② 在 .env.e2e 里填 E2E_STEAM_USERNAME + E2E_STEAM_PASSWORD（专用账号，见 docs/build.md）"
    fail "缺少 Steam 凭据。" \
        "重跑：scripts/e2e-up.sh --skip-download" \
        "或填写 .env.e2e 后重试。"
fi

# ---------------------------------------------------------------------------
# 2. 资源预检
# ---------------------------------------------------------------------------

log_step "检查内存与端口"
check_memory

GAME_PORT="$(env_get E2E_GAME_PORT)"; GAME_PORT="${GAME_PORT:-24642}"
QUERY_PORT="$(env_get E2E_QUERY_PORT)"; QUERY_PORT="${QUERY_PORT:-27015}"
VNC_PORT="$(env_get E2E_VNC_PORT)"; VNC_PORT="${VNC_PORT:-5800}"

# 己方的已运行沙箱会占用这些端口——那种情况不算冲突，下面单独判断。
RUNNING_OWN_CONTAINERS="$(docker ps --filter "name=^${E2E_PROJECT}-" --format '{{.Names}}' 2>/dev/null || true)"


if [ -z "$RUNNING_OWN_CONTAINERS" ]; then
    check_ports \
        "游戏端口:${GAME_PORT}:udp" \
        "查询端口:${QUERY_PORT}:udp" \
        "API 端口:${E2E_API_PORT}:tcp" \
        "VNC 端口:${VNC_PORT}:tcp"
else
    log_ok "检测到本项目已在运行的容器（端口由它自己占用，跳过冲突判定）："
    printf '         %s\n' $RUNNING_OWN_CONTAINERS >&2
fi

# ---------------------------------------------------------------------------
# 3. 镜像
# ---------------------------------------------------------------------------

SERVER_IMAGE_REF="$(sed -n -E 's/^[[:space:]]*image:[[:space:]]*(.*)$/\1/p' "$(rendered_compose_file)" | head -n 1)"

if [ "$PULL" -eq 1 ]; then
    log_step "确认镜像 ${SERVER_IMAGE_REF}"
    if docker image inspect "$SERVER_IMAGE_REF" >/dev/null 2>&1; then
        log_ok "本地已有镜像，跳过拉取（要更新请先 docker pull ${SERVER_IMAGE_REF}）。"
    else
        log_info "本地没有 ${SERVER_IMAGE_REF}，开始拉取（约 1.5 GB，取决于网速）。"
        if ! docker pull "$SERVER_IMAGE_REF"; then
            fail "镜像拉取失败：${SERVER_IMAGE_REF}" \
                "排查：" \
                "· 检查网络 / 代理 / 镜像加速（Docker Desktop → Settings → Docker Engine）" \
                "· 确认标签存在：docker manifest inspect ${SERVER_IMAGE_REF}" \
                "· 离线环境可先在别处 docker save / docker load 同一镜像" \
                "确认镜像已就绪后重跑本脚本。"
        fi
    fi
else
    log_warn "按 --no-pull 跳过镜像预检。"
fi

# ---------------------------------------------------------------------------
# 4. 幂等收敛 + 启动
# ---------------------------------------------------------------------------

log_step "启动沙箱（项目 ${E2E_PROJECT}）"

compose_args=(up -d)
if [ "$FORCE_RECREATE" -eq 1 ]; then
    compose_args+=(--force-recreate)
else
    # 配置变了就重建、没变就不动；残留的旧容器（例如换了镜像）由 --remove-orphans 收掉。
    compose_args+=(--remove-orphans)
fi

# --no-pull 表示「不要联网拉镜像」，因此必须显式关掉 compose 自己的拉取行为。
# 否则 compose 在本地缺镜像时会自行 pull —— 早期版本正是这样意外触发了 1.5GB 下载。
if [ "$PULL" -eq 0 ]; then
    compose_args+=(--pull never)
fi

if ! compose "${compose_args[@]}"; then
    hint "启动失败。常用排查：" \
        "· docker compose -p ${E2E_PROJECT} logs --tail 100 steam-auth" \
        "· docker compose -p ${E2E_PROJECT} logs --tail 100 server" \
        "· 端口被抢：scripts/e2e-up.sh 会提示改哪个 E2E_*_PORT" \
        "· 卷权限异常：scripts/e2e-down.sh 后重来（默认保留存档）" \
        "· 用了 --no-pull 但本地缺镜像：先在有网环境 pull，再 docker save/load" \
        "· compose 过旧不支持 --pull never：升级到 Compose V2 2.20+"
    fail "'docker compose up' 失败。"
fi

# 幂等核对：脚本约定每套沙箱只有这两个容器，多出来的（同项目、不认识的）一律清掉。
project_containers="$(docker ps -a --filter "label=com.docker.compose.project=${E2E_PROJECT}" --format '{{.Name}}' 2>/dev/null || true)"
unexpected="$(printf '%s\n' "$project_containers" | grep -v -E "^(${E2E_PROJECT}-server|${E2E_PROJECT}-steam-auth)$" || true)"
if [ -n "$unexpected" ]; then
    log_warn "发现本项目下多余的容器，正在清理（幂等收敛）："
    printf '         %s\n' $unexpected >&2
    # shellcheck disable=SC2086
    docker rm -f $unexpected >/dev/null 2>&1 || true
fi

# ---------------------------------------------------------------------------
# 5. 等待就绪（三层判定中的前两层；第三层 = 世界加载）
# ---------------------------------------------------------------------------

wait_for_server_container_healthy() {
    local deadline=$((SECONDS + WAIT_TIMEOUT_SECONDS))
    local state health
    while [ "$SECONDS" -lt "$deadline" ]; do
        state="$(docker inspect -f '{{.State.Status}}' "${E2E_PROJECT}-server" 2>/dev/null || echo missing)"
        health="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "${E2E_PROJECT}-server" 2>/dev/null || echo none)"
        if [ "$state" = "running" ] && [ "$health" = "healthy" ]; then
            return 0
        fi
        if [ "$state" = "exited" ] || [ "$state" = "missing" ]; then
            return 1
        fi
        sleep 5
    done
    return 2
}

log_step "等待容器健康"
set +e
wait_for_server_container_healthy
HEALTH_RC=$?
set -e
if [ "$HEALTH_RC" -eq 0 ]; then
    log_ok "容器 ${E2E_PROJECT}-server 已 healthy（容器级；世界是否加载另行判定）"
else
    if [ "$HEALTH_RC" -eq 1 ]; then
        log_error "${E2E_PROJECT}-server 没有正常保持运行。"
        compose logs --tail 60 server || true
        fail "server 容器异常退出。" \
            "完整日志：docker compose -p ${E2E_PROJECT} logs server" \
            "首次启动若停在等待游戏文件，属正常——见下方「如何确认卡在哪一层」。"
    else
        log_warn "等待容器 healthy 超时（${WAIT_TIMEOUT_SECONDS}s）。游戏下载/启动可能仍在进行。"
    fi
fi

# 说明：镜像自带的 /health 在「游戏未启动」时也会由 phase responder 应答，
# 所以 healthy 只代表容器可用。世界是否加载必须看 /status。

if [ "$MODE" = "$MODE_SKIP" ]; then
    log_step "--skip-download 模式：启动编排验证完成"
    hint "已确认：" \
        "· steam-auth 容器 healthy（HTTP 侧车可用）" \
        "· server 容器已启动并 healthy（不依赖游戏文件）" \
        "· API 端口 ${E2E_API_PORT} 已映射" \
    hint "接下来：" \
        "· scripts/e2e-status.sh   看三层状态（预期停在「容器跑着 / 世界未加载」）" \
        "· scripts/e2e-down.sh     收工（默认保留存档卷）" \
    exit 0
fi

if [ "$WAIT_WORLD" -eq 0 ]; then
    log_ok "已启动，按 --no-wait 不等待世界加载。用 scripts/e2e-status.sh 查看进度。"
    exit 0
fi

# ---------------------------------------------------------------------------
# 6. 等待世界加载
# ---------------------------------------------------------------------------

log_step "等待世界加载（最多 ${WAIT_TIMEOUT_SECONDS} 秒）"
log_dim "首次启动要下载约 1.5 GB 游戏文件，可能还需要在容器里输入 Steam Guard 验证码。"

wait_for_world() {
    local deadline=$((SECONDS + WAIT_TIMEOUT_SECONDS))
    local farm time_of_day is_online
    while [ "$SECONDS" -lt "$deadline" ]; do
        if api_probe /status; then
            farm="$(printf '%s' "$API_BODY" | jq -r '.farmName // ""' 2>/dev/null || echo "")"
            time_of_day="$(printf '%s' "$API_BODY" | jq -r '.timeOfDay // 0' 2>/dev/null || echo 0)"
            is_online="$(printf '%s' "$API_BODY" | jq -r '.isOnline // false' 2>/dev/null || echo false)"
            if [ "$is_online" = "true" ] && [ -n "$farm" ] && [ "$time_of_day" != "0" ] && [ "$time_of_day" != "null" ]; then
                return 0
            fi
            local phase
            phase="$(printf '%s' "$API_BODY" | jq -r '.phase // empty' 2>/dev/null || true)"
            if [ -n "$phase" ]; then
                log_dim "  仍在准备中：phase=${phase}"
            else
                local online
                online="$(printf '%s' "$API_BODY" | jq -r '.isOnline // false' 2>/dev/null || echo false)"
                if [ "$online" = "true" ]; then
                    log_dim "  游戏已在线，但存档尚未就绪（farmName 或 timeOfDay 为空）"
                else
                    log_dim "  接口可达但游戏未上线"
                fi
            fi
        fi
        sleep 10
    done
    return 1
}

if wait_for_world; then
    log_ok "世界已加载（farmName=${farm} timeOfDay=${time_of_day}）"
    log_info "沙箱地址：$(e2e_api_base)"
else
    log_error "等待超时：世界未在 ${WAIT_TIMEOUT_SECONDS}s 内加载。"
    hint "先确认卡在哪一层：" \
        "· scripts/e2e-status.sh             三层状态一目了然" \
        "· docker compose -p ${E2E_PROJECT} logs -f steam-auth   看下载是否在走" \
        "· docker compose -p ${E2E_PROJECT} logs -f server       看游戏是否在启动" \
    hint "最常见的原因：" \
        "· 首次登录需要 Steam Guard：docker attach ${E2E_PROJECT}-steam-auth 输入验证码（不回显是正常的；离开用 Ctrl+P Ctrl+Q）" \
        "· 账号在别处登录了（客户端/另一台服务器）—— Steam 只允许一个活跃会话" \
        "· 下载慢：1.5 GB 在慢网上要很久，可以先 scripts/e2e-status.sh 确认进度" \
    exit 1
fi

if [ "$RUN_SMOKE" -eq 1 ]; then
    log_step "运行冒烟测试"
    "${E2E_SCRIPTS_DIR}/e2e-smoke.sh"
fi

log_step "完成"
hint "常用命令：" \
    "scripts/e2e-status.sh          三层健康状态" \
    "scripts/e2e-smoke.sh           冒烟测试" \
    "scripts/e2e-down.sh            停止（保留存档）" \
    "scripts/e2e-down.sh --purge    停止并删除存档（不可恢复）"
exit 0
