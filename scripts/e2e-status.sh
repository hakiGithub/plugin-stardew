#!/usr/bin/env bash
#
# e2e-status.sh —— 三层健康检查，人类可读输出
#
# 三层判定来自 docs/adr/0007-gamecode-and-health-check.md：
#   ① 进程：容器在跑
#   ② 服务：JunimoServer /health 返回 ok
#   ③ 世界：/status 的 farmName 与 timeOfDay 非空（存档已加载；否则就是「假绿」）
#
# 用法见 --help。

set -euo pipefail

# shellcheck source=lib/e2e-common.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib/e2e-common.sh"

JSON_OUT=0
QUIET=0

usage() {
    cat <<'EOF'
e2e-status.sh —— 星露谷 E2E 沙箱三层健康检查

用法：
  scripts/e2e-status.sh [选项]

选项：
  --json      以 JSON 输出（给 CI/别的脚本用），人类可读信息仍走 stderr
  -q, --quiet 只输出最终结论行
  -h, --help  显示本帮助

三层判定（ADR-0007）：
  ① 容器   容器在跑且（有 healthcheck 时）不是 unhealthy
  ② 服务   GET /health 返回 200 且 status=ok
  ③ 世界   GET /status 的 isOnline=true、farmName 非空、timeOfDay 非 0
           ②过了但③没过 = LOADED_NO_WORLD（近似「假绿」），这是要人介入的状态

退出码：
  0  三层全过（GREEN）
  3  LOADED_NO_WORLD（容器/API 正常，世界未加载）
  4  STARTING（容器在，API 还没就绪）
  5  DOWN（容器不在跑）
EOF
    print_safety_note
}

while [ $# -gt 0 ]; do
    case "$1" in
        --json) JSON_OUT=1 ;;
        -q | --quiet) QUIET=1 ;;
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

# 状态检查不应被「配置渲染」挡住：渲染失败就退回默认项目名，尽量给出有用信息。
RENDER_OK=1
if ! render_compose 2>/dev/null; then
    RENDER_OK=0
    log_warn "配置渲染失败，按默认项目名与默认端口检查。"
fi

E2E_PROJECT="$(sed -n -E 's/^name:[[:space:]]*([^ ]*)$/\1/p' "$(rendered_compose_file)" 2>/dev/null | head -n 1)"
E2E_PROJECT="${E2E_PROJECT:-$E2E_PROJECT_DEFAULT}"
resolve_api_port

E2E_API_KEY="$(env_get E2E_API_KEY)"
if [ -z "$E2E_API_KEY" ]; then
    E2E_API_KEY="e2e-local-placeholder-key-not-a-secret"
fi

SERVER_NAME="${E2E_PROJECT}-server"
STEAM_NAME="${E2E_PROJECT}-steam-auth"

# ---------------------------------------------------------------------------
# ① 容器
# ---------------------------------------------------------------------------

# 容器不存在时 docker inspect 会往 stderr 打一行 "Error: No such object"，
# 若用 `|| echo missing` 两者都会被命令替换捕获；所以 stderr 靠重定向丢掉，
# 空值在调用处解释为 missing（并把"容器不存在"和"容器存在但状态未知"分开处理）。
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

SERVER_STATE="$(container_state "$SERVER_NAME")"
SERVER_HEALTH="$(container_health "$SERVER_NAME")"
STEAM_STATE="$(container_state "$STEAM_NAME")"
STEAM_HEALTH="$(container_health "$STEAM_NAME")"

L1_OK=0
if [ "$SERVER_STATE" = "running" ] && [ "$STEAM_STATE" = "running" ] &&
    [ "$SERVER_HEALTH" != "unhealthy" ] && [ "$STEAM_HEALTH" != "unhealthy" ]; then
    L1_OK=1
fi

# ---------------------------------------------------------------------------
# ② 服务（/health）
# ---------------------------------------------------------------------------

L2_OK=0
HEALTH_STATUS=""
HEALTH_DETAIL=""
if [ "$L1_OK" -eq 1 ]; then
    if api_probe /health; then
        if [ "$API_HTTP_CODE" = "200" ]; then
            HEALTH_STATUS="$(printf '%s' "$API_BODY" | jq -r '.status // ""' 2>/dev/null || echo "")"
            if [ "$HEALTH_STATUS" = "ok" ]; then
                L2_OK=1
            fi
            HEALTH_DETAIL="$(printf '%s' "$API_BODY" | jq -c '{status,isFrozen,lastTickMs,pendingActions,gameAvailable}' 2>/dev/null || echo '')"
        else
            HEALTH_DETAIL="HTTP ${API_HTTP_CODE}"
        fi
    else
        HEALTH_DETAIL="${API_CURL_ERR:-连接失败}"
    fi
else
    HEALTH_DETAIL="容器未运行，跳过"
fi

# ---------------------------------------------------------------------------
# ③ 世界（/status）
# ---------------------------------------------------------------------------

L3_OK=0
FARM_NAME=""
TIME_OF_DAY=""
SEASON=""
DAY=""
YEAR=""
IS_ONLINE="false"
IS_READY="false"
PHASE=""
PLAYER_COUNT=""
MAX_PLAYERS=""
TPS=""
GAME_VERSION=""
SERVER_VERSION=""
INVITE=""
CONN_CODE=""
STATUS_DETAIL=""

if [ "$L1_OK" -eq 1 ]; then
    if api_probe /status; then
        if [ "$API_HTTP_CODE" = "200" ]; then
            FARM_NAME="$(printf '%s' "$API_BODY" | jq -r '.farmName // ""' 2>/dev/null || echo "")"
            TIME_OF_DAY="$(printf '%s' "$API_BODY" | jq -r '.timeOfDay // 0' 2>/dev/null || echo 0)"
            SEASON="$(printf '%s' "$API_BODY" | jq -r '.season // ""' 2>/dev/null || echo "")"
            DAY="$(printf '%s' "$API_BODY" | jq -r '.day // 0' 2>/dev/null || echo 0)"
            YEAR="$(printf '%s' "$API_BODY" | jq -r '.year // 0' 2>/dev/null || echo 0)"
            IS_ONLINE="$(printf '%s' "$API_BODY" | jq -r '.isOnline // false' 2>/dev/null || echo false)"
            IS_READY="$(printf '%s' "$API_BODY" | jq -r '.isReady // false' 2>/dev/null || echo false)"
            PHASE="$(printf '%s' "$API_BODY" | jq -r '.phase // ""' 2>/dev/null || echo "")"
            PLAYER_COUNT="$(printf '%s' "$API_BODY" | jq -r '.playerCount // 0' 2>/dev/null || echo 0)"
            MAX_PLAYERS="$(printf '%s' "$API_BODY" | jq -r '.maxPlayers // 0' 2>/dev/null || echo 0)"
            TPS="$(printf '%s' "$API_BODY" | jq -r '.tps // 0' 2>/dev/null || echo 0)"
            GAME_VERSION="$(printf '%s' "$API_BODY" | jq -r '.gameVersion // ""' 2>/dev/null || echo "")"
            SERVER_VERSION="$(printf '%s' "$API_BODY" | jq -r '.serverVersion // ""' 2>/dev/null || echo "")"
            INVITE="$(printf '%s' "$API_BODY" | jq -r '.inviteCode // ""' 2>/dev/null || echo "")"
            CONN_CODE="$(printf '%s' "$API_BODY" | jq -r '.connectionStatusCode // ""' 2>/dev/null || echo "")"

            if [ "$IS_ONLINE" = "true" ] && [ -n "$FARM_NAME" ] && [ "$TIME_OF_DAY" != "0" ]; then
                L3_OK=1
            fi
        else
            STATUS_DETAIL="HTTP ${API_HTTP_CODE}"
        fi
    else
        STATUS_DETAIL="${API_CURL_ERR:-连接失败}"
    fi
else
    STATUS_DETAIL="容器未运行，跳过"
fi

# ---------------------------------------------------------------------------
# 汇总状态
# ---------------------------------------------------------------------------

if [ "$L1_OK" -ne 1 ]; then
    VERDICT="DOWN"
    RC=5
elif [ "$L2_OK" -ne 1 ]; then
    VERDICT="STARTING"
    RC=4
elif [ "$L3_OK" -ne 1 ]; then
    # 容器活着、API 活着，但世界没加载 —— 正是 ADR-0007 要显式暴露的「假绿」。
    VERDICT="LOADED_NO_WORLD"
    RC=3
else
    VERDICT="GREEN"
    RC=0
fi

verdict_label() {
    case "$1" in
        GREEN) printf '%s' "${C_GREEN}GREEN · 世界已加载${C_RESET}" ;;
        LOADED_NO_WORLD) printf '%s' "${C_YELLOW}LOADED_NO_WORLD · 容器与 API 正常，但世界未加载（近似「假绿」）${C_RESET}" ;;
        STARTING) printf '%s' "${C_YELLOW}STARTING · 容器在跑，API 还没就绪${C_RESET}" ;;
        DOWN) printf '%s' "${C_RED}DOWN · 容器不在跑${C_RESET}" ;;
        *) printf '%s' "$1" ;;
    esac
}

mark() { if [ "$1" -eq 1 ]; then printf '%s' "${C_GREEN}✔${C_RESET}"; else printf '%s' "${C_RED}✘${C_RESET}"; fi; }

fmt_time() {
    # 1400 → 14:00
    if [ -z "$1" ] || [ "$1" = "0" ]; then
        printf ''
        return
    fi
    local t="$1"
    local h=$((t / 100))
    local m=$((t % 100))
    printf '%02d:%02d' "$h" "$m"
}

if [ "$JSON_OUT" -eq 1 ]; then
    jq -n \
        --arg verdict "$VERDICT" \
        --argjson l1 "$L1_OK" --argjson l2 "$L2_OK" --argjson l3 "$L3_OK" \
        --arg project "$E2E_PROJECT" --arg api "http://127.0.0.1:${E2E_API_PORT}" \
        --arg server_state "$SERVER_STATE" --arg server_health "$SERVER_HEALTH" \
        --arg steam_state "$STEAM_STATE" --arg steam_health "$STEAM_HEALTH" \
        --arg health_status "$HEALTH_STATUS" --arg health_detail "$HEALTH_DETAIL" \
        --arg farm "$FARM_NAME" --arg time "$TIME_OF_DAY" --arg season "$SEASON" \
        --arg day "$DAY" --arg year "$YEAR" --arg online "$IS_ONLINE" --arg ready "$IS_READY" \
        --arg phase "$PHASE" --arg players "$PLAYER_COUNT" --arg max_players "$MAX_PLAYERS" \
        --arg tps "$TPS" --arg game_version "$GAME_VERSION" --arg server_version "$SERVER_VERSION" \
        --arg invite "$INVITE" --arg conn "$CONN_CODE" --arg status_detail "$STATUS_DETAIL" \
        '{
            verdict: $verdict,
            layers: {container: ($l1 == 1), service: ($l2 == 1), world: ($l3 == 1)},
            project: $project,
            api: $api,
            containers: {
                server: {state: $server_state, health: $server_health},
                steam_auth: {state: $steam_state, health: $steam_health}
            },
            health: {status: $health_status, detail: $health_detail},
            world: {
                online: ($online == "true"), ready: ($ready == "true"),
                farm_name: $farm, time_of_day: ($time | tonumber?),
                season: $season, day: ($day | tonumber?), year: ($year | tonumber?),
                phase: $phase, players: ($players | tonumber?), max_players: ($max_players | tonumber?),
                tps: ($tps | tonumber?), game_version: $game_version, server_version: $server_version,
                invite_code: $invite, connection_status: $conn, detail: $status_detail
            }
        }' | jq .
    exit "$RC"
fi

if [ "$QUIET" -eq 1 ]; then
    printf '%s\n' "$(verdict_label "$VERDICT")"
    exit "$RC"
fi

echo >&2
printf '%s\n' "${C_BOLD}星露谷 E2E 沙箱状态${C_RESET}" >&2
printf '  项目      %s\n' "$E2E_PROJECT" >&2
printf '  API       http://127.0.0.1:%s\n' "$E2E_API_PORT" >&2
if [ "$RENDER_OK" -eq 0 ]; then
    printf '  %s注意：.env.e2e 渲染失败，以上为默认值%s\n' "$C_YELLOW" "$C_RESET" >&2
fi
echo >&2

# 鉴权探测：没有 Docker 时的「相位联调」场景（例如配合 e2e-fake-api.sh），
# 容器层会判定 DOWN；此时若 REST 可用，额外给一行提示，避免误读为脚本坏了。
REACHED_API=0
if [ "$L1_OK" -ne 1 ] && api_probe /health; then
    REACHED_API=1
fi

# ① 容器
printf '  %s ① 容器\n' "$(mark "$L1_OK")" >&2
printf '       server        %-10s health=%s\n' "$SERVER_STATE" "$SERVER_HEALTH" >&2
printf '       steam-auth    %-10s health=%s\n' "$STEAM_STATE" "$STEAM_HEALTH" >&2
if [ "$REACHED_API" -eq 1 ]; then
    printf '       %s注意：容器不存在，但 %s 有 HTTP 响应。%s\n' "$C_YELLOW" "$(e2e_api_base)" "$C_RESET" >&2
    printf '       %s这通常意味着端口指向了别的服务（例如 e2e-fake-api.sh 的相位联调）。%s\n' "$C_YELLOW" "$C_RESET" >&2
fi

# ② 服务
printf '  %s ② 服务  GET /health → 200 且 status=ok\n' "$(mark "$L2_OK")" >&2
if [ -n "$HEALTH_DETAIL" ]; then
    printf '       %s\n' "$HEALTH_DETAIL" >&2
fi

# ③ 世界
printf '  %s ③ 世界  GET /status → 存档已加载\n' "$(mark "$L3_OK")" >&2
if [ -n "$STATUS_DETAIL" ]; then
    printf '       %s\n' "$STATUS_DETAIL" >&2
fi
if [ "$L1_OK" -eq 1 ] && [ -z "$STATUS_DETAIL" ]; then
    if [ "$L3_OK" -eq 1 ]; then
        printf '       农场      %s\n' "$FARM_NAME" >&2
        printf '       游戏内    %s年 %s季 %s日 %s\n' "$YEAR" "$SEASON" "$DAY" "$(fmt_time "$TIME_OF_DAY")" >&2
        printf '       玩家      %s/%s   TPS %s   ready=%s\n' "$PLAYER_COUNT" "$MAX_PLAYERS" "$TPS" "$IS_READY" >&2
        if [ -n "$INVITE" ]; then
            printf '       邀请码    %s（%s）\n' "$INVITE" "$CONN_CODE" >&2
        fi
        if [ -n "$SERVER_VERSION" ]; then
            printf '       版本      服务端 %s / 游戏 %s\n' "$SERVER_VERSION" "$GAME_VERSION" >&2
        fi
    else
        printf '       isOnline=%s  farmName=%s  timeOfDay=%s' "$IS_ONLINE" "${FARM_NAME:-<空>}" "$TIME_OF_DAY" >&2
        [ -n "$PHASE" ] && printf '  phase=%s' "$PHASE" >&2
        printf '\n' >&2
    fi
fi

echo >&2
printf '  结论：%s\n' "$(verdict_label "$VERDICT")" >&2

# 针对结论给下一步
case "$VERDICT" in
    DOWN)
        hint "容器不在跑。下一步：" \
            "scripts/e2e-up.sh               拉起（存档会保留）" \
            "docker ps -a --filter name=^${E2E_PROJECT}-   看是否有残留容器"
        ;;
    STARTING)
        hint "容器在跑但 API 没就绪。可能原因：" \
            "· 正在下载游戏文件（首次约 1.5 GB）：docker compose -p ${E2E_PROJECT} logs -f steam-auth" \
            "· 游戏在启动/加载存档：docker compose -p ${E2E_PROJECT} logs -f server" \
            "· 端口 8080 被改过但脚本读到的还是旧值：检查是否设了 E2E_API_PORT"
        ;;
    LOADED_NO_WORLD)
        hint "这是「假绿」态：进程活着、/health 正常，但没有存档在跑。" \
            "处理方式（对应 ADR-0007 的「重新加载存档」）：" \
            "· 等首次存档生成：docker compose -p ${E2E_PROJECT} logs --tail 80 server | grep -iE 'save|farm|load'" \
            "· 确认 steam-auth 已登录且游戏文件完整：docker compose -p ${E2E_PROJECT} exec steam-auth dotnet SteamService.dll healthcheck" \
            "· 仍不行：scripts/e2e-down.sh && scripts/e2e-up.sh（默认保留存档）"
        ;;
    GREEN)
        hint "沙箱可用了。下一步：" \
            "scripts/e2e-smoke.sh             跑冒烟测试" \
            "插件指向 http://127.0.0.1:${E2E_API_PORT}（API_KEY 取 .env.e2e 的 E2E_API_KEY）"
        ;;
esac

exit "$RC"
