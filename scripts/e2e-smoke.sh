#!/usr/bin/env bash
#
# e2e-smoke.sh —— 星露谷 E2E 沙箱冒烟测试
#
# 依次验证四步，全过才算通过：
#   1. 容器健康
#   2. GET /health 返回 200 且 status=ok
#   3. GET /status 世界已加载（isOnline + farmName + timeOfDay）
#   4. GET /players 可读（结构合法）
#
# 每一步失败都打印：现象、判定依据、具体排查命令。不满足于「FAILED」两个字。
#
# 用法见 --help。

set -euo pipefail

# shellcheck source=lib/e2e-common.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib/e2e-common.sh"

WAIT_SECONDS=0
SKIP_WORLD=0
JSON_OUT=0

usage() {
    cat <<'EOF'
e2e-smoke.sh —— 星露谷 E2E 沙箱冒烟测试

用法：
  scripts/e2e-smoke.sh [选项]

选项：
  --wait <秒>     在第 3 步（世界加载）上最多等这么多秒，默认 0（只测一次）
  --skip-world    不要求世界已加载（配合 e2e-up.sh --skip-download 演示启动编排时用）
  --json          输出机器可读结果（每步一行 JSON）
  -h, --help      显示本帮助

检查项：
  1 容器健康    server 与 steam-auth 均为 running，且若有 healthcheck 不是 unhealthy
  2 /health     200 且 status=ok（status=degraded 表示游戏主线程卡住）
  3 /status     isOnline=true、farmName 非空、timeOfDay 非 0 → 世界已加载
  4 /players    200 且 players 是数组

退出码：0 全过；1 有失败项（失败明细见输出）。

示例：
  scripts/e2e-up.sh --smoke
  scripts/e2e-smoke.sh --wait 600
  scripts/e2e-up.sh --skip-download && scripts/e2e-smoke.sh --skip-world
EOF
    print_safety_note
}

while [ $# -gt 0 ]; do
    case "$1" in
        --wait)
            shift
            [ $# -gt 0 ] || fail "--wait 需要一个秒数参数。"
            WAIT_SECONDS="$1"
            case "$WAIT_SECONDS" in
                '' | *[!0-9]*) fail "--wait 的取值必须是整数秒：${WAIT_SECONDS}" ;;
            esac
            ;;
        --skip-world) SKIP_WORLD=1 ;;
        --json) JSON_OUT=1 ;;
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

require_prereqs
require_repo_root
require_env_file
render_compose

E2E_PROJECT="$(sed -n -E 's/^name:[[:space:]]*([^ ]*)$/\1/p' "$(rendered_compose_file)" | head -n 1)"
E2E_PROJECT="${E2E_PROJECT:-$E2E_PROJECT_DEFAULT}"
resolve_api_port

E2E_API_KEY="$(env_get E2E_API_KEY)"
if [ -z "$E2E_API_KEY" ]; then
    E2E_API_KEY="e2e-local-placeholder-key-not-a-secret"
fi

SERVER_NAME="${E2E_PROJECT}-server"
STEAM_NAME="${E2E_PROJECT}-steam-auth"

FAILED=0
RESULTS=()

# json_escape <字符串>：只做最小转义，输出适合塞进 JSON 字符串的内容。
json_escape() {
    printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g' | tr '\n\r\t' '   '
}

# json_result <步骤号> <名称> <pass|fail|skip> <说明>：累积一条机器可读结果。
# 只做字符串拼接，不经 printf 格式串，避免转义问题。
json_result() {
    RESULTS+=('{"step":'"$1"',"name":"'"$(json_escape "$2")"'","status":"'"$3"'","message":"'"$(json_escape "$4")"'"}')
}

# 共 4 步；需要跳过的步骤也要先赋值，避免 set -u 报未定义。
STEP_NO=0
STEP_NAME=""

step_header() {
    printf '\n%s\n' "${C_BOLD}[$1/$2] $3${C_RESET}" >&2
}

step_pass() {
    log_ok "$1"
    json_result "$STEP_NO" "$STEP_NAME" "pass" "$1"
}

step_fail() {
    local message="$1"
    shift
    FAILED=$((FAILED + 1))
    log_error "$message"
    local line details=("$@")
    for line in "${details[@]}"; do
        [ -n "$line" ] && printf '         %s\n' "$line" >&2
    done
    json_result "$STEP_NO" "$STEP_NAME" "fail" "$message"
}

# ===========================================================================
# 第 1 步：容器健康
# ===========================================================================
STEP_NO=1
STEP_NAME="容器健康"
step_header 1 4 "容器健康"

# 注意：docker inspect 找不到对象时会往 **stderr** 打 "error: no such object"，
# 用 `|| echo missing` 会把两段一起塞进变量。stderr 一律丢弃，空值解释为 missing。
container_state() {
    local s
    s="$(docker inspect -f '{{.State.Status}}' "$1" 2>/dev/null || true)"
    s="${s//[[:space:]]/}"
    printf '%s' "${s:-missing}"
}
container_health() {
    local s
    s="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$1" 2>/dev/null || true)"
    s="${s//[[:space:]]/}"
    printf '%s' "${s:-missing}"
}

c1_state="$(container_state "$SERVER_NAME")"; c1_health="$(container_health "$SERVER_NAME")"
c2_state="$(container_state "$STEAM_NAME")"; c2_health="$(container_health "$STEAM_NAME")"
log_dim "  ${SERVER_NAME}: state=${c1_state} health=${c1_health}"
log_dim "  ${STEAM_NAME}: state=${c2_state} health=${c2_health}"

if [ "$c1_state" = "missing" ] && [ "$c2_state" = "missing" ]; then
    step_fail "两个容器都不存在（沙箱没起）或项目名不匹配。" \
        "先拉起：scripts/e2e-up.sh" \
        "若刚改过 E2E_PROJECT，旧容器不会被新项目名识别；用 docker ps -a 查看实际容器名。" \
        "沙箱名应为 ${SERVER_NAME} / ${STEAM_NAME}。"
elif [ "$c1_state" != "running" ]; then
    step_fail "server 容器状态是 '${c1_state}'，不是 running。" \
        "最近日志：docker logs --tail 60 ${SERVER_NAME}" \
        "常见原因：Steam 登录失败、卷权限错误、API_KEY 缺失（上游会拒绝启动）。" \
        "排查后重试：scripts/e2e-up.sh" \
        "注意：全新沙箱首次启动会长时间停在「等待游戏文件」，此时容器仍是 running，不是本步失败。"
elif [ "$c1_health" = "unhealthy" ]; then
    step_fail "server 容器被标记为 unhealthy（镜像内的 /health 探测连续失败）。" \
        "这是容器级探测，不代表世界状态；先看日志确认游戏线程是否卡死：" \
        "  docker logs --tail 100 ${SERVER_NAME}" \
        "  curl -s http://127.0.0.1:${E2E_API_PORT}/health | jq ." \
        "若能连通但 status=degraded，见第 2 步的说明。"
elif [ "$c2_state" != "running" ]; then
    step_fail "steam-auth 容器状态是 '${c2_state}'（server 依赖它，通常也会跟着起不来）。" \
        "最近日志：docker logs --tail 60 ${STEAM_NAME}" \
        "常见原因：STEAM_ACCOUNTS/REFESH_TOKEN 格式错误、游戏数据卷权限错误。"
elif [ "$c2_health" = "unhealthy" ]; then
    step_fail "steam-auth 被标记为 unhealthy（它的 HTTP /health 探不通）。" \
        "容器内自检：docker exec ${STEAM_NAME} dotnet SteamService.dll healthcheck; echo \$?" \
        "日志：docker logs --tail 80 ${STEAM_NAME}"
else
    step_pass "容器健康：server=${c1_state}/${c1_health}，steam-auth=${c2_state}/${c2_health}"
fi

# ===========================================================================
# 第 2 步：/health
# ===========================================================================
STEP_NO=2
STEP_NAME="/health 返回 ok"
step_header 2 4 "/health 返回 ok"

if ! api_probe /health; then
    step_fail "连不上 http://127.0.0.1:${E2E_API_PORT}/health（${API_CURL_ERR}）。" \
        "可能原因与建议：" \
        "· 容器还没把端口暴露出来：docker port ${SERVER_NAME}" \
        "· 游戏还在下载（phase responder 未启动）：docker logs --tail 30 ${SERVER_NAME}" \
        "· 端口被改过：确认 .env.e2e 的 E2E_API_PORT 与 docker port 输出一致" \
        "手动验证：curl -v http://127.0.0.1:${E2E_API_PORT}/health"
elif [ "$API_HTTP_CODE" != "200" ]; then
    step_fail "/health 返回 HTTP ${API_HTTP_CODE}（期望 200）。" \
        "响应摘要：$(printf '%s' "$API_BODY" | head -c 300)" \
        "503 通常表示端口已被占位服务接管但模组 API 还未就绪（正在启动）。" \
        "401 表示 API_KEY 不匹配：检查 .env.e2e 的 E2E_API_KEY 是否被改过。" \
        "等待并重试：scripts/e2e-smoke.sh --wait 300"
else
    health_status="$(printf '%s' "$API_BODY" | jq -r '.status // ""' 2>/dev/null || echo "")"
    if [ -z "$health_status" ]; then
        step_fail "/health 返回 200 但响应体不是预期的 JSON（拿不到 status 字段）。" \
            "原始响应（前 300 字节）：|$(printf '%s' "$API_BODY" | head -c 300)" \
            "这通常意味着响应来自端口占位服务（游戏尚未启动），而不是模组本身。" \
            "确认容器内 API 已接管：docker logs --tail 50 ${SERVER_NAME} | grep -i 'api'"
    elif [ "$health_status" != "ok" ]; then
        is_frozen="$(printf '%s' "$API_BODY" | jq -r '.isFrozen // false' 2>/dev/null || echo false)"
        last_tick="$(printf '%s' "$API_BODY" | jq -r '.lastTickMs // "null"' 2>/dev/null || echo null)"
        step_fail "/health 的 status=${health_status}（期望 ok）。isFrozen=${is_frozen} lastTickMs=${last_tick}" \
            "degraded + isFrozen=true 表示游戏主线程 5 秒以上没有 tick —— 存档加载、日切、或真的卡死。" \
            "排查建议：" \
            "· 若刚启动，等 1-2 分钟再试：scripts/e2e-smoke.sh --wait 120" \
            "· 看是否卡在存档加载：docker logs --tail 100 ${SERVER_NAME} | grep -iE 'load|save|day'" \
            "· 上游有专门的诊断端点（需 API_KEY）：curl -s -H 'Authorization: Bearer <key>' http://127.0.0.1:${E2E_API_PORT}/diagnostics/state | jq ." \
            "· 极端情况（festival 等不可跳过的强制事件）需要人工进 VNC 处理。"
    else
        step_pass "/health 返回 200 且 status=ok"
    fi
fi

# ===========================================================================
# 第 3 步：/status 世界已加载
# ===========================================================================
STEP_NO=3
STEP_NAME="/status 世界已加载"
step_header 3 4 "/status 世界已加载"

world_ok() {
    # 返回 0 表示世界已加载；结果写入全局 W_* 变量
    api_probe /status || return 1
    [ "$API_HTTP_CODE" = "200" ] || return 1
    W_ONLINE="$(printf '%s' "$API_BODY" | jq -r '.isOnline // false' 2>/dev/null || echo false)"
    W_FARM="$(printf '%s' "$API_BODY" | jq -r '.farmName // ""' 2>/dev/null || echo "")"
    W_TIME="$(printf '%s' "$API_BODY" | jq -r '.timeOfDay // 0' 2>/dev/null || echo 0)"
    W_PHASE="$(printf '%s' "$API_BODY" | jq -r '.phase // ""' 2>/dev/null || echo "")"
    W_READY="$(printf '%s' "$API_BODY" | jq -r '.isReady // false' 2>/dev/null || echo false)"
    W_DAY="$(printf '%s' "$API_BODY" | jq -r '.day // 0' 2>/dev/null || echo 0)"
    W_SEASON="$(printf '%s' "$API_BODY" | jq -r '.season // ""' 2>/dev/null || echo "")"
    W_YEAR="$(printf '%s' "$API_BODY" | jq -r '.year // 0' 2>/dev/null || echo 0)"
    [ "$W_ONLINE" = "true" ] && [ -n "$W_FARM" ] && [ "$W_TIME" != "0" ]
}

if [ "$SKIP_WORLD" -eq 1 ]; then
    log_warn "按 --skip-world 跳过「世界已加载」判定（只验证启动编排）。"
    json_result 3 "$STEP_NAME" "skip" "按 --skip-world 跳过"
else
    deadline=$((SECONDS + WAIT_SECONDS))
    worked=0
    last_note=""
    while :; do
        if world_ok; then
            worked=1
            break
        fi
        api_probe /status >/dev/null 2>&1 || true
        if [ -n "${API_CURL_ERR:-}" ]; then
            last_note="GET /status 连不上：${API_CURL_ERR}"
        elif [ "${API_HTTP_CODE:-}" != "200" ]; then
            last_note="GET /status 返回 HTTP ${API_HTTP_CODE}"
        elif [ -n "${W_PHASE:-}" ]; then
            last_note="phase=${W_PHASE}（游戏尚未启动，可能仍在下载/校验/启动）"
        else
            last_note="isOnline=${W_ONLINE:-false} farmName='${W_FARM:-}' timeOfDay=${W_TIME:-0}"
        fi
        if [ "$SECONDS" -ge "$deadline" ]; then
            break
        fi
        [ "$WAIT_SECONDS" -gt 0 ] && log_dim "  等待中… ${last_note}"
        sleep 5
    done

    if [ "$worked" -eq 1 ]; then
        step_pass "世界已加载：${W_YEAR}年${W_SEASON}${W_DAY}日 |$(printf '%02d:%02d' $((W_TIME / 100)) $((W_TIME % 100)))，农场「${W_FARM}」，ready=${W_READY}"
    else
        if [ -z "${API_CURL_ERR:-}" ] && [ "${API_HTTP_CODE:-}" = "200" ] && [ -n "${W_PHASE:-}" ]; then
            # 有 phase 字段 = 上游的占位服务在应答，游戏进程还没起来：属于 STARTING，
            # 不是「假绿」（假绿是游戏在跑、却没有世界）。
            step_fail "服务仍在启动阶段（phase=${W_PHASE}），世界尚未加载：${last_note}" \
                "phase 取值含义（上游 docs/developers/api 的约定）：" \
                "· downloading  正在下载/校验游戏文件（首次约 1.5 GB）" \
                "· starting     游戏进程已拉起，正在加载存档" \
                "排查建议：" \
                "· 看下载进度：docker logs -f ${STEAM_NAME}" \
                "· 看游戏启动日志：docker logs -f ${SERVER_NAME}" \
                "· 给足时间再测：scripts/e2e-smoke.sh --wait 1800"
        elif [ -z "${API_CURL_ERR:-}" ] && [ "${API_HTTP_CODE:-}" = "200" ]; then
            step_fail "接口正常但世界未加载（LOADED_NO_WORLD / 近似「假绿」）：${last_note}" \
                "这是 ADR-0007 明确定义的状态：进程和 API 都活着，但没有存档在跑。" \
                "排查建议：" \
                "· 全新沙箱需要一个存档：上游会在首启时生成/加载默认世界，观察日志：" \
                "    docker logs --tail 120 ${SERVER_NAME} | grep -iE 'save|farm|new game|load'" \
                "· 确认游戏文件已下载完整：docker exec ${STEAM_NAME} dotnet SteamService.dll healthcheck" \
                "· 用 --wait 给足时间（首启含下载可能 10-30 分钟）：scripts/e2e-smoke.sh --wait 1800"
        else
            step_fail "GET /status 未通过：${last_note}" \
                "排查建议：" \
                "· 下载期间 /status 由占位服务应答，只带 phase 字段；等到 phase 消失才说明游戏起来了" \
                "  docker logs -f ${STEAM_NAME}     看下载进度" \
                "· 手动看：curl -s http://127.0.0.1:${E2E_API_PORT}/status | jq ." \
                "· 上了年龄的 3GB 环境下载时内存吃紧，可先看 docker stats"
        fi
    fi
fi

# ===========================================================================
# 第 4 步：/players 可读
# ===========================================================================
STEP_NO=4
STEP_NAME="/players 可读"
step_header 4 4 "/players 可读"

if ! api_probe /players; then
    step_fail "连不上 http://127.0.0.1:${E2E_API_PORT}/players（${API_CURL_ERR}）。" \
        "若 /health 是通的而这里不通，通常是 API 端口在切换（模组刚接管端口）。" \
        "等 10 秒重试：scripts/e2e-smoke.sh" \
        "或手动：curl -v http://127.0.0.1:${E2E_API_PORT}/players"
elif [ "$API_HTTP_CODE" = "401" ] || [ "$API_HTTP_CODE" = "403" ]; then
    step_fail "/players 返回 HTTP ${API_HTTP_CODE}（鉴权失败）。" \
        "上游的写接口需要 API_KEY；读接口在设置了 API_KEY 后也会校验 Authorization 头。" \
        "检查 .env.e2e 的 E2E_API_KEY 与容器内实际值是否一致：" \
        "  docker exec ${SERVER_NAME} printenv API_KEY | head -c 6" \
        "改完 key 后需要重建容器：scripts/e2e-up.sh --recreate"
elif [ "$API_HTTP_CODE" != "200" ]; then
    step_fail "/players 返回 HTTP ${API_HTTP_CODE}（期望 200）。" \
        "响应摘要：$(printf '%s' "$API_BODY" | head -c 300)" \
        "若为 503，通常是游戏尚未启动或端口由占位服务接管。"
else
    if ! printf '%s' "$API_BODY" | jq -e '.players | type == "array"' >/dev/null 2>&1; then
        step_fail "/players 响应缺少 players 数组（上游结构可能已变化）。" \
            "原始响应（前 300 字节）：|$(printf '%s' "$API_BODY" | head -c 300)" \
            "对照 docs/research/2026-10-21-junimoserver-rest-coverage.md 确认契约是否变了。" \
            "可能需要同步更新插件里的 JunimoRestClient。" \
            "检查版本：curl -s http://127.0.0.1:${E2E_API_PORT}/status | jq -r .serverVersion"
    else
        players_json="$(printf '%s' "$API_BODY" | jq -c '[.players[]? | {name, isOnline, location}]' 2>/dev/null || echo '[]')"
        players_count="$(printf '%s' "$API_BODY" | jq -r '.players | length' 2>/dev/null || echo 0)"
        names="$(printf '%s' "$API_BODY" | jq -r '[.players[]?.name] | join(", ")' 2>/dev/null || echo "")"
        if [ "$players_count" = "0" ]; then
            step_pass "/players 可读：0 人在线（空列表是合法结果，不代表失败）"
        else
            step_pass "/players 可读：${players_count} 人在线（${names}）"
        fi
        log_dim "  明细：${players_json}"
    fi
fi

# ===========================================================================
# 汇总
# ===========================================================================
echo >&2
if [ "$JSON_OUT" -eq 1 ]; then
    # 手工拼数组：RESULTS 每一项在 json_result 里已是合法 JSON 对象，
    # 不依赖 jq 减少一个运行时依赖点。
    printf '[\n'
    first=1
    for item in "${RESULTS[@]}"; do
        if [ "$first" -eq 1 ]; then
            first=0
        else
            printf ',\n'
        fi
        printf '  %s' "$item"
    done
    printf '\n]\n'
fi

if [ "$FAILED" -eq 0 ]; then
    printf '%s\n' "${C_GREEN}${C_BOLD}冒烟测试通过${C_RESET}（${#RESULTS[@]} 项，含跳过项）" >&2
    exit 0
fi

printf '%s\n' "${C_RED}${C_BOLD}冒烟测试失败：${FAILED} 项未通过${C_RESET}" >&2
hint "下一步：" \
    "scripts/e2e-status.sh                 三层状态一眼看清" \
    "docker compose -p ${E2E_PROJECT} logs --tail 100 server" \
    "docs/build.md「沙箱环境」一节有更完整的故障排查表"
exit 1
