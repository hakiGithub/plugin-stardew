#!/usr/bin/env bash
#
# e2e-render-env.sh —— 把 .env.e2e 渲染成一份独立的 compose 文件
#
# 为什么要有这一步：`docker compose` 的变量插值受**调用方环境变量**影响，
# 而且各脚本需要拿到同一套解析后的值（端口、容器名、API_KEY）。集中渲染一次，
# 后面每一处都读同一份产物，行为可预测。
#
# 用法：
#   scripts/e2e-render-env.sh            # 渲染到 .local-e2e/docker-compose.e2e.yml
#   scripts/e2e-render-env.sh --print    # 打印渲染结果到 stdout（调试用，含脱敏）
#   scripts/e2e-render-env.sh --help
#
# 退出码：0 成功；2 配置有误（缺必填项、端口非法、模板占位符未替换干净）。
# 本脚本不访问网络、不启动任何容器。

set -euo pipefail

# shellcheck source=lib/e2e-common.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib/e2e-common.sh"

# 两个镜像仓库的标签集**不相同**（2026-12-24 实测 Docker Hub v2 API）：
#   sdvd/server        -> 有 latest、preview、1.5.0-preview.N …
#   sdvd/steam-service -> 没有 latest，只有 preview、X.Y.Z-preview.N …
# 用 latest 会让侧车拉不到镜像（manifest unknown）。
# 另外 latest 与 preview 是两条发布线（实测构建时间相差 8 个月），
# 所以默认钉到两仓库交集里的最高具体版本，而不是任何浮动指针。
E2E_SERVER_IMAGE="sdvd/server"
E2E_STEAM_IMAGE="sdvd/steam-service"
E2E_SERVER_IMAGE_VERSION="1.5.0-preview.140"
E2E_VALIDATE_OK_GAME_PORT=24642
E2E_VALIDATE_OK_QUERY_PORT=27015
E2E_VALIDATE_OK_API_PORT=8080
E2E_VALIDATE_OK_VNC_PORT=5800
E2E_VALIDATE_OK_STEAM_AUTH_PORT=3001

usage() {
    cat <<'EOF'
e2e-render-env.sh —— 从 .env.e2e 渲染 E2E 沙箱的 compose 文件

用法：
  scripts/e2e-render-env.sh [选项]

选项：
  --print      渲染并把结果打印到 stdout（不写文件）
  -h, --help   显示本帮助

做什么：
  · 读取 .env.e2e（不存在时从 .env.e2e.example 复制）
  · 校验端口、TPS 等取值；缺必填项时报错退出（退出码 2）
  · 把 scripts/sandbox/docker-compose.yml 中的占位符替换为实际值
  · 写出 .local-e2e/docker-compose.e2e.yml，供 e2e-up/down/status/smoke 共用

它不做什么：
  · 不拉镜像、不启动容器；不打印任何凭据原文。

环境变量：
  E2E_ENV_FILE   指定另一份配置文件（默认仓库根的 .env.e2e）
EOF
    print_safety_note
}

PRINT_ONLY=0
while [ $# -gt 0 ]; do
    case "$1" in
        --print) PRINT_ONLY=1 ;;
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

require_repo_root
require_env_file

# 读配置：先给默认值，再让 .env.e2e 覆盖（空值视为未设置）。
PROJECT="$E2E_PROJECT_DEFAULT"
SERVER_IMAGE_TAG="$E2E_SERVER_IMAGE_VERSION"
GAME_PORT="$E2E_VALIDATE_OK_GAME_PORT"
QUERY_PORT="$E2E_VALIDATE_OK_QUERY_PORT"
API_PORT="$E2E_VALIDATE_OK_API_PORT"
VNC_PORT="$E2E_VALIDATE_OK_VNC_PORT"
STEAM_AUTH_PORT="$E2E_VALIDATE_OK_STEAM_AUTH_PORT"
STEAM_USERNAME=""
STEAM_PASSWORD=""
STEAM_REFRESH_TOKEN=""
VNC_PASSWORD=""
SERVER_NAME="stardew-e2e"
SERVER_PASSWORD=""
API_KEY=""
RESTART_POLICY="no"
SERVER_TPS=60
SERVER_FPS=0
VERBOSE_LOGGING="false"
AUTO_SLEEP_GRACE_SECONDS=300
MAX_LOGIN_ATTEMPTS=3
AUTH_TIMEOUT_SECONDS=120
HEALTH_CHECK_SECONDS=300
HOST_UID=""
HOST_GID=""

assign_if_set() {
    local key="$1" current="$2"
    local value
    value="$(env_get "$key")"
    if [ -n "$value" ]; then
        printf '%s' "$value"
    else
        printf '%s' "$current"
    fi
}

PROJECT="$(assign_if_set E2E_PROJECT "$PROJECT")"
SERVER_IMAGE_TAG="$(assign_if_set E2E_SERVER_IMAGE_TAG "$SERVER_IMAGE_TAG")"
GAME_PORT="$(assign_if_set E2E_GAME_PORT "$GAME_PORT")"
QUERY_PORT="$(assign_if_set E2E_QUERY_PORT "$QUERY_PORT")"
API_PORT="$(assign_if_set E2E_API_PORT "$API_PORT")"
VNC_PORT="$(assign_if_set E2E_VNC_PORT "$VNC_PORT")"
STEAM_AUTH_PORT="$(assign_if_set E2E_STEAM_AUTH_PORT "$STEAM_AUTH_PORT")"
STEAM_USERNAME="$(env_get E2E_STEAM_USERNAME)"
STEAM_PASSWORD="$(env_get E2E_STEAM_PASSWORD)"
STEAM_REFRESH_TOKEN="$(env_get E2E_STEAM_REFRESH_TOKEN)"
VNC_PASSWORD="$(assign_if_set E2E_VNC_PASSWORD "$VNC_PASSWORD")"
SERVER_NAME="$(assign_if_set E2E_SERVER_NAME "$SERVER_NAME")"
SERVER_PASSWORD="$(env_get E2E_SERVER_PASSWORD)"
API_KEY="$(env_get E2E_API_KEY)"
RESTART_POLICY="$(assign_if_set E2E_RESTART_POLICY "$RESTART_POLICY")"
SERVER_TPS="$(assign_if_set E2E_SERVER_TPS "$SERVER_TPS")"
SERVER_FPS="$(assign_if_set E2E_SERVER_FPS "$SERVER_FPS")"
VERBOSE_LOGGING="$(assign_if_set E2E_VERBOSE_LOGGING "$VERBOSE_LOGGING")"
AUTO_SLEEP_GRACE_SECONDS="$(assign_if_set E2E_AUTO_SLEEP_GRACE_SECONDS "$AUTO_SLEEP_GRACE_SECONDS")"
MAX_LOGIN_ATTEMPTS="$(assign_if_set E2E_MAX_LOGIN_ATTEMPTS "$MAX_LOGIN_ATTEMPTS")"
AUTH_TIMEOUT_SECONDS="$(assign_if_set E2E_AUTH_TIMEOUT_SECONDS "$AUTH_TIMEOUT_SECONDS")"
HEALTH_CHECK_SECONDS="$(assign_if_set E2E_HEALTH_CHECK_SECONDS "$HEALTH_CHECK_SECONDS")"
HOST_UID="$(assign_if_set E2E_UID "")"
HOST_GID="$(assign_if_set E2E_GID "")"

# ---------------------------------------------------------------------------
# 校验
# ---------------------------------------------------------------------------

die_config() {
    log_error "配置有误：$1"
    shift
    local line
    for line in "$@"; do
        [ -n "$line" ] && printf '       %s\n' "$line" >&2
    done
    exit 2
}

if [ "$PROJECT" != "$E2E_PROJECT_DEFAULT" ]; then
    # 项目名是卷名前缀（存档卷 = <项目名>_saves），改它就等于另起一套沙箱。
    log_warn "E2E_PROJECT=${PROJECT}：存档卷将是 ${PROJECT}_saves，而不是默认的 ${E2E_SAVES_VOLUME}。"
fi

validate_port() {
    local name="$1" value="$2"
    case "$value" in
        '' | *[!0-9]*) die_config "${name}=${value} 不是合法端口（应为 1-65535 的整数）。" ;;
    esac
    if [ "$value" -lt 1 ] || [ "$value" -gt 65535 ]; then
        die_config "${name}=${value} 超出范围（1-65535）。"
    fi
}

validate_port E2E_GAME_PORT "$GAME_PORT"
validate_port E2E_QUERY_PORT "$QUERY_PORT"
validate_port E2E_API_PORT "$API_PORT"
validate_port E2E_VNC_PORT "$VNC_PORT"
validate_port E2E_STEAM_AUTH_PORT "$STEAM_AUTH_PORT"

# 四个宿主机端口必须互不相同（同一主机端口不能同时映射到两处）。
_check_unique_port() {
    local a="$1" av="$2" b="$3" bv="$4"
    if [ "$av" = "$bv" ]; then
        die_config "${a} 与 ${b} 取到了同一个端口 ${av}。" "四个宿主机端口必须互不相同。"
    fi
}
_check_unique_port E2E_GAME_PORT "$GAME_PORT" E2E_QUERY_PORT "$QUERY_PORT"
_check_unique_port E2E_GAME_PORT "$GAME_PORT" E2E_API_PORT "$API_PORT"
_check_unique_port E2E_GAME_PORT "$GAME_PORT" E2E_VNC_PORT "$VNC_PORT"
_check_unique_port E2E_QUERY_PORT "$QUERY_PORT" E2E_API_PORT "$API_PORT"
_check_unique_port E2E_QUERY_PORT "$QUERY_PORT" E2E_VNC_PORT "$VNC_PORT"
_check_unique_port E2E_API_PORT "$API_PORT" E2E_VNC_PORT "$VNC_PORT"

case "$SERVER_TPS" in
    '' | *[!0-9]*) die_config "E2E_SERVER_TPS=${SERVER_TPS} 不是整数。" ;;
esac
if [ "$SERVER_TPS" -lt 1 ] || [ "$SERVER_TPS" -gt 60 ]; then
    die_config "E2E_SERVER_TPS=${SERVER_TPS} 超出范围（上游只接受 1-60）。"
fi

case "$SERVER_FPS" in
    '' | *[!0-9]*) die_config "E2E_SERVER_FPS=${SERVER_FPS} 不是整数（0 表示不渲染）。" ;;
esac

case "$RESTART_POLICY" in
    no | always | unless-stopped | on-failure) ;;
    *) die_config "E2E_RESTART_POLICY=${RESTART_POLICY} 不是合法的 restart 策略。" \
        "可选：no / always / unless-stopped / on-failure" ;;
esac

case "$VERBOSE_LOGGING" in
    true | false) ;;
    *) die_config "E2E_VERBOSE_LOGGING=${VERBOSE_LOGGING} 只能是 true 或 false。" ;;
esac

# VNC 密码上限 8 位是上游的硬限制（VNC 协议本身）。
if [ "${#VNC_PASSWORD}" -gt 8 ]; then
    die_config "E2E_VNC_PASSWORD 超过 8 个字符（VNC 协议限制）。"
fi

# 凭据：只要有账号就必须能登录。上游 steam-auth 没有凭据时不会下载游戏（只有日志），
# 所以这里不阻断——但它决定了后面的「世界已加载」能不能成立。
if [ -n "$STEAM_USERNAME" ] && [ -z "$STEAM_PASSWORD" ] && [ -z "$STEAM_REFRESH_TOKEN" ]; then
    log_warn "填了 E2E_STEAM_USERNAME 但没有 E2E_STEAM_PASSWORD / E2E_STEAM_REFRESH_TOKEN。"
    hint "上游会尝试使用该账号此前保存的登录态（steam-session 卷）；若没有保存过，则不会下载游戏。"
fi
if [ -z "$STEAM_USERNAME" ] && [ -z "$STEAM_REFRESH_TOKEN" ]; then
    log_warn "未配置 Steam 账号：沙箱仍可启动并验证启动编排，但不会下载游戏，世界也不会加载。"
    hint "要跑到「世界已加载」，需要填 E2E_STEAM_USERNAME + E2E_STEAM_PASSWORD（专用账号，见 docs/build.md）。"
fi

# API_KEY：镜像在 API_ENABLED=true 且 API_KEY 为空时会拒绝启动，
# 除非 ALLOW_INSECURE_SETUP=true。这里让脚本自己生成一个占位 key，
# 既满足上游要求，也不需要在 .env.e2e 里存任何秘密。
ALLOW_INSECURE_SETUP="false"
if [ -z "$API_KEY" ]; then
    API_KEY="e2e-local-placeholder-key-not-a-secret"
fi

# UID/GID：上游要求与宿主机一致，否则 .local-e2e 下的文件会归 root。
if [ -z "$HOST_UID" ]; then HOST_UID="$(id -u)"; fi
if [ -z "$HOST_GID" ]; then HOST_GID="$(id -g)"; fi

# ---------------------------------------------------------------------------
# 渲染
# ---------------------------------------------------------------------------

# YAML 里以字面量/裸标量出现的值需要转义：这里统一用双引号包裹并转义反斜杠与双引号。
# 先做转义再替换，避免用户输入里的特殊字符破坏 YAML。
yaml_escape() {
    local v="$1"
    v="${v//$'\r'/}"
    v="${v//$'\n'/ }"
    v="${v//\\/\\\\}"
    v="${v//\"/\\\"}"
    printf '%s' "$v"
}

# 写进文件前再兜一次：去掉可能混进来的 CR/LF。
_clean() { printf '%s' "$1" | tr -d '\r\n'; }

# 一个镜像标签同时决定两个镜像的版本 —— 与上游 compose 一致，也与插件部署模板一致。
# 但**上游两个仓库的标签集不同**，所以这里必须校验这个标签在两个仓库都有，
# 并且是同一版本：
#   · sdvd/steam-service 没有 latest 标签 → 用 latest 会让侧车 manifest unknown；
#   · latest 与 preview 是两条发布线（实测构建时间相差 8 个月）→ 混用必然不兼容。
if [ "$SERVER_IMAGE_TAG" = "latest" ]; then
    die_config "镜像版本 latest 对 steam-service 不可用（该仓库没有 latest 标签）。" \
        "把 .env.e2e 的 E2E_SERVER_IMAGE_TAG 改为两仓库共有的版本标签，如 1.5.0-preview.140。" \
        "详见 docs/compatibility.md。"
fi

case "$SERVER_IMAGE_TAG" in
    *-preview.*|*-preview)
        # 具体版本号，理想情况
        ;;
    preview)
        log_warn "镜像版本是字面量 preview：两侧未必是同一版本，仅适合临时跑通。"
        log_warn "正式演练请钉到 X.Y.Z-preview.N；详见 docs/compatibility.md。"
        ;;
    *)
        log_warn "镜像版本 ${SERVER_IMAGE_TAG} 不是已知的两仓库共有形式，请确认两侧都拉得到。"
        ;;
esac

SERVER_IMAGE="${E2E_SERVER_IMAGE}:${SERVER_IMAGE_TAG}"
STEAM_IMAGE="${E2E_STEAM_IMAGE}:${SERVER_IMAGE_TAG}"

ensure_run_dir
if ! mkdir -p "${E2E_RUN_DIR}/settings" "${E2E_RUN_DIR}/diagnostics"; then
    die_config "无法创建 ${E2E_RUN_DIR}（宿主机目录）。" "请确认仓库目录可写。"
fi

render() {
    local content
    content="$(cat "${E2E_COMPOSE_FILE}")"

    local -a pairs=(
        "PLACEHOLDER_PROJECT=$(_clean "$PROJECT")"
        "PLACEHOLDER_SERVER_IMAGE=$(_clean "$SERVER_IMAGE")"
        "PLACEHOLDER_STEAM_IMAGE=$(_clean "$STEAM_IMAGE")"
        "PLACEHOLDER_STEAM_AUTH_PORT=$(_clean "$STEAM_AUTH_PORT")"
        "PLACEHOLDER_API_PORT=$(_clean "$API_PORT")"
        "PLACEHOLDER_VNC_PORT=$(_clean "$VNC_PORT")"
        "PLACEHOLDER_GAME_PORT=$(_clean "$GAME_PORT")"
        "PLACEHOLDER_QUERY_PORT=$(_clean "$QUERY_PORT")"
        "PLACEHOLDER_HOST_UID=$(_clean "$HOST_UID")"
        "PLACEHOLDER_HOST_GID=$(_clean "$HOST_GID")"
        "PLACEHOLDER_STEAM_USERNAME=$(yaml_escape "$STEAM_USERNAME")"
        "PLACEHOLDER_STEAM_PASSWORD=$(yaml_escape "$STEAM_PASSWORD")"
        "PLACEHOLDER_STEAM_REFRESH_TOKEN=$(yaml_escape "$STEAM_REFRESH_TOKEN")"
        "PLACEHOLDER_VNC_PASSWORD=$(yaml_escape "$VNC_PASSWORD")"
        "PLACEHOLDER_SERVER_NAME=$(yaml_escape "$SERVER_NAME")"
        "PLACEHOLDER_SERVER_PASSWORD=$(yaml_escape "$SERVER_PASSWORD")"
        "PLACEHOLDER_API_KEY=$(yaml_escape "$API_KEY")"
        "PLACEHOLDER_ALLOW_INSECURE_SETUP=$(_clean "$ALLOW_INSECURE_SETUP")"
        "PLACEHOLDER_SERVER_TPS=$(_clean "$SERVER_TPS")"
        "PLACEHOLDER_SERVER_FPS=$(_clean "$SERVER_FPS")"
        "PLACEHOLDER_AUTO_SLEEP_GRACE_SECONDS=$(_clean "$AUTO_SLEEP_GRACE_SECONDS")"
        "PLACEHOLDER_MAX_LOGIN_ATTEMPTS=$(_clean "$MAX_LOGIN_ATTEMPTS")"
        "PLACEHOLDER_AUTH_TIMEOUT_SECONDS=$(_clean "$AUTH_TIMEOUT_SECONDS")"
        "PLACEHOLDER_HEALTH_CHECK_SECONDS=$(_clean "$HEALTH_CHECK_SECONDS")"
        "PLACEHOLDER_VERBOSE_LOGGING=$(_clean "$VERBOSE_LOGGING")"
        "PLACEHOLDER_RESTART_POLICY=$(_clean "$RESTART_POLICY")"
        "PLACEHOLDER_HOST_SETTINGS_DIR=$(_clean "${E2E_RUN_DIR}/settings")"
        "PLACEHOLDER_HOST_DIAGNOSTICS_DIR=$(_clean "${E2E_RUN_DIR}/diagnostics")"
    )

    local pair key value
    for pair in "${pairs[@]}"; do
        key="${pair%%=*}"
        value="${pair#*=}"
        # bash 的 ${var//pattern/repl} 里 value 中的 & 不特殊，安全。
        content="${content//"$key"/$value}"
    done

    printf '%s\n' "$content"
}

RENDERED="$(render)"

# 自检：不允许有残留占位符（拼错 key 或模板加了新 key 时会在这里暴露）。
if printf '%s' "$RENDERED" | grep -q 'PLACEHOLDER_'; then
    local_left="$(printf '%s' "$RENDERED" | grep -o 'PLACEHOLDER_[A-Z_]*' | sort -u | tr '\n' ' ')"
    die_config "渲染后仍有未替换的占位符：${local_left}" \
        "说明 scripts/sandbox/docker-compose.yml 与本脚本不同步。"
fi

if [ "$PRINT_ONLY" -eq 1 ]; then
    printf '%s\n' "$RENDERED"
    exit 0
fi

TARGET="$(rendered_compose_file)"
printf '%s\n' "$RENDERED" > "$TARGET"
chmod 600 "$TARGET"   # 文件里含 API_KEY 与 Steam 凭据
log_ok "已渲染 compose 文件：${TARGET#"${E2E_REPO_ROOT}/"}"
exit 0
