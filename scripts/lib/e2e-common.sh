#!/usr/bin/env bash
# shellcheck shell=bash
#
# E2E 沙箱公共库。各脚本只 source 这一个文件，不要在这里执行主流程。
#
# 内容：输出与颜色降级、前置条件检查、.env.e2e 读取、compose 调用封装、端口/内存
# 预检、以及 REST 探测（/health、/status、/players）。
#
# 依赖的所有命令：bash 4+、docker（含 docker compose V2）、curl、jq。
# 本文件只在被 source 时生效，不单独运行。

# shellcheck disable=SC2034  # 变量给 source 它的脚本使用

# ---------------------------------------------------------------------------
# 路径
# ---------------------------------------------------------------------------

# 本文件所在目录（scripts/lib）；往上两级是仓库根。
E2E_LIB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
E2E_REPO_ROOT="$(cd "${E2E_LIB_DIR}/../.." && pwd)"

E2E_SCRIPTS_DIR="${E2E_REPO_ROOT}/scripts"
E2E_SANDBOX_DIR="${E2E_SCRIPTS_DIR}/sandbox"
E2E_COMPOSE_FILE="${E2E_SANDBOX_DIR}/docker-compose.yml"
E2E_ENV_FILE="${E2E_ENV_FILE:-${E2E_REPO_ROOT}/.env.e2e}"
E2E_ENV_EXAMPLE="${E2E_REPO_ROOT}/.env.e2e.example"
E2E_RENDER_SCRIPT="${E2E_SCRIPTS_DIR}/e2e-render-env.sh"

# 沙箱的 compose 项目名。它是卷名前缀，改它等于换一套全新沙箱（存档也会另起一份）。
E2E_PROJECT_DEFAULT="stardew-e2e"
E2E_SAVES_VOLUME="${E2E_PROJECT_DEFAULT}_saves"

# 运行时目录（渲染出的 compose 文件放这里；后者不提交）
E2E_RUN_DIR="${E2E_REPO_ROOT}/.local-e2e"

# ---------------------------------------------------------------------------
# 输出：颜色 + 无 TTY 自动降级
# ---------------------------------------------------------------------------

_e2e_tty() {
    [ -t 1 ] && [ -z "${NO_COLOR:-}" ] && [ "${TERM:-dumb}" != "dumb" ]
}

if _e2e_tty; then
    C_RESET=$'\033[0m'
    C_BOLD=$'\033[1m'
    C_DIM=$'\033[2m'
    C_RED=$'\033[31m'
    C_GREEN=$'\033[32m'
    C_YELLOW=$'\033[33m'
    C_BLUE=$'\033[34m'
    C_MAGENTA=$'\033[35m'
    C_CYAN=$'\033[36m'
else
    C_RESET=""
    C_BOLD=""
    C_DIM=""
    C_RED=""
    C_GREEN=""
    C_YELLOW=""
    C_BLUE=""
    C_MAGENTA=""
    C_CYAN=""
fi

# 日志一律走 stderr：stdout 只留给命令自身的数据输出。
log_info() { printf '%s\n' "${C_BLUE}[信息]${C_RESET} $*" >&2; }
log_ok() { printf '%s\n' "${C_GREEN}[成功]${C_RESET} $*" >&2; }
log_warn() { printf '%s\n' "${C_YELLOW}[警告]${C_RESET} $*" >&2; }
log_error() { printf '%s\n' "${C_RED}[错误]${C_RESET} $*" >&2; }
log_step() { printf '\n%s\n' "${C_BOLD}${C_CYAN}==> $*${C_RESET}" >&2; }
log_dim() { printf '%s\n' "${C_DIM}$*${C_RESET}" >&2; }

# fail "<一句话原因>" ["排查建议行 1" "行 2" ...]
fail() {
    local reason="$1"
    shift
    log_error "${reason}"
    local line
    for line in "$@"; do
        [ -n "$line" ] && printf '       %s\n' "$line" >&2
    done
    exit 1
}

# hint <标题> <行...>：统一缩进的多行提示块。
# 多行提示逐行输出，不用 printf 的 $N 参数索引——那种写法在参数个数与
# 格式串不匹配时会重复或漏行，提示反而更难读。
hint() {
    local title="$1"
    shift
    printf '       %s%s%s\n' "${C_BOLD}" "${title}" "${C_RESET}" >&2
    local line
    for line in "$@"; do
        [ -n "$line" ] && printf '         %s\n' "$line" >&2
    done
}

# ---------------------------------------------------------------------------
# 前置条件检查
# ---------------------------------------------------------------------------

# check_command <命令> <安装提示...>
check_command() {
    local cmd="$1"
    shift
    if ! command -v "$cmd" >/dev/null 2>&1; then
        log_error "缺少命令：${C_BOLD}${cmd}${C_RESET}"
        local line
        for line in "$@"; do
            [ -n "$line" ] && printf '       %s\n' "$line" >&2
        done
        return 1
    fi
    return 0
}

# require_prereqs：缺什么就把「怎么装」说清楚，然后退出。
require_prereqs() {
    local missing=0

    # 同上：E2E_QUIET_OK=1 的调用方只要结果，不要这行进度提示。
    if [ "${E2E_QUIET_OK:-0}" != "1" ]; then
        log_dim "检查前置条件：bash / docker / docker compose V2 / curl / jq"
    fi

    if ! check_command docker \
        "安装 Docker Engine：https://docs.docker.com/engine/install/" \
        "Ubuntu/Debian 可用官方脚本：curl -fsSL https://get.docker.com | sudo sh -s -- --mirror Aliyun" \
        "装完后把当前用户加入 docker 组：sudo usermod -aG docker \$USER && newgrp docker" \
        "WSL2 里也可直接用 Docker Desktop 的 WSL 集成。"; then
        missing=1
    else
        if ! docker info >/dev/null 2>&1; then
            log_warn "docker 命令存在，但连不上 Docker 守护进程（docker info 失败）。"
            hint "常见原因：" \
                "① 守护进程没启动：sudo systemctl start docker" \
                "② 当前用户不在 docker 组：sudo usermod -aG docker \$USER（之后重新登录）" \
                "③ WSL2 未开启 Docker Desktop 的发行版集成。" \
            # 守护进程不可用时后续 compose 必然失败，直接终止。
            fail "Docker 守护进程不可用，无法继续。" \
                "本脚本不会尝试自动启动/修复 Docker，请先按上面的提示处理。"
        fi

        # Compose V2：`docker compose version` 必须成功；V1 的 docker-compose 不算。
        if ! docker compose version >/dev/null 2>&1; then
            log_error "缺少 ${C_BOLD}docker compose${C_RESET}（Compose V2 子命令）。"
            hint "安装方式（任选其一）：" \
                "· Ubuntu/Debian：sudo apt-get install docker-compose-v2（22.04 以上源里有）" \
                "· 或下载插件：https://github.com/docker/compose/releases（放到 ~/.docker/cli-plugins/docker-compose）" \
                "· Docker Desktop 自带 Compose V2。" \
                "注意：旧版 docker-compose（V1，带连字符）不支持本项目需要的 compose 语法。"
            missing=1
        fi
    fi

    if ! check_command curl \
        "安装：sudo apt-get install -y curl（Debian/Ubuntu）或 sudo dnf install curl（Fedora）"; then
        missing=1
    fi

    if ! check_command jq \
        "安装：sudo apt-get install -y jq（Debian/Ubuntu）或 sudo dnf install jq（Fedora）" \
        "Alpine：apk add jq；macOS：brew install jq"; then
        missing=1
    fi

    if [ "$missing" -ne 0 ]; then
        fail "前置条件不满足，已中止。" \
            "装齐上面的命令后重新执行本脚本即可。"
    fi

    # E2E_QUIET_OK=1 时成功不打印（供 -q / --json 这类「只输出一行/一份 JSON」的用法），
    # 失败仍然照常报错——安静只针对成功路径。
    if [ "${E2E_QUIET_OK:-0}" != "1" ]; then
        log_ok "前置条件齐全：docker $(docker --version | sed 's/^Docker version //; s/,.*//') / $(docker compose version --short 2>/dev/null || echo 'compose V2')"
    fi
}

# ---------------------------------------------------------------------------
# .env.e2e
# ---------------------------------------------------------------------------

# require_env_file：文件不存在就从模板复制并提示，然后继续（模板本身是可用的默认值）。
require_env_file() {
    if [ -f "$E2E_ENV_FILE" ]; then
        return 0
    fi
    if [ ! -f "$E2E_ENV_EXAMPLE" ]; then
        fail "找不到配置模板 ${E2E_ENV_EXAMPLE}，仓库不完整。" \
            "请 git checkout 回完整仓库后重试。"
    fi
    if ! cp "$E2E_ENV_EXAMPLE" "$E2E_ENV_FILE"; then
        fail "无法创建 ${E2E_ENV_FILE}。" \
            "请确认仓库目录可写，或手动执行：cp .env.e2e.example .env.e2e"
    fi
    log_ok "首次运行：已从 .env.e2e.example 复制生成 ${C_BOLD}.env.e2e${C_RESET}"
    hint "接下来你可能要改的几处：" \
        "· E2E_STEAM_USERNAME / E2E_STEAM_PASSWORD —— 有专用 Steam 账号时填写（涉及凭据，切勿提交）" \
        "· E2E_API_KEY —— 留空时脚本会生成一个固定长度的占位值" \
        "· E2E_PLAYIT_* —— 端口被占用时统一改这里"
    log_warn "该文件已被 .gitignore 忽略；不要把它复制进聊天、日志或 CI 输出。"
}

# env_get <KEY>：从 .env.e2e 读一个值，未设置时打印空串。
env_get() {
    local key="$1"
    sed -n -E "s/^[[:space:]]*(export[[:space:]]+)?${key}[[:space:]]*=[[:space:]]*//p" "$E2E_ENV_FILE" 2>/dev/null |
        tail -n 1 |
        sed -E 's/[[:space:]]+$//; s/^"(.*)"$/\1/; s/^'"'"'(.*)'"'"'$/\1/'
}

# ---------------------------------------------------------------------------
# 内存 / 端口预检
# ---------------------------------------------------------------------------

# check_memory：< 3.5GB 警告，< 2.5GB 给出强警告（不阻断，3GB 环境是明确支持目标）。
check_memory() {
    local avail_mb="" total_mb=""

    if [ -r /proc/meminfo ]; then
        total_mb="$(awk '/^MemTotal:/ { printf "%d", $2/1024 }' /proc/meminfo)"
        avail_mb="$(awk '/^MemAvailable:/ { printf "%d", $2/1024 }' /proc/meminfo)"
    fi

    if [ -z "$avail_mb" ]; then
        log_warn "读不到 /proc/meminfo，跳过内存检查。"
        return 0
    fi

    log_dim "内存：可用 ${avail_mb} MB / 总计 ${total_mb} MB"

    if [ "$total_mb" -lt 2600 ]; then
        log_warn "总内存 ${total_mb} MB 低于官方最低要求（2 GB），星露谷服务端可能 OOM 或被内核杀掉。"
        hint "建议：" \
            "· 关掉其它容器/浏览器后再启动" \
            "· WSL2：在 %UserProfile%\\.wslconfig 里把 memory= 调到 4GB 以上" \
            "· 设置 E2E_SERVER_TPS=30 降低 CPU/内存压力"
    elif [ "$total_mb" -lt 3600 ]; then
        log_warn "总内存 ${total_mb} MB：可以跑，但比较紧（官方推荐 4 GB）。"
        hint "建议：" "· 先在 3GB 下实测，并在 docs/build.md 记录实测占用" \
            "· 玩家高峰或装机下载期间更吃内存，避免同时跑别的重负载。"
    fi

    if [ "$avail_mb" -lt 1200 ]; then
        log_warn "当前可用内存只有 ${avail_mb} MB，可能不够拉起两个容器（steam-auth + server）。"
        hint "可以先用 df/docker stats 看看谁在占内存，或先停止不用的容器。" "本脚本不会因此中止。"
    fi
}

# 默认端口表（名称 端口 协议），与 scripts/sandbox/docker-compose.yml 的宿主机端口一致。
E2E_PORT_ROWS=(
    "游戏端口 24642 udp"
    "查询端口 27015 udp"
    "API 端口 8080 tcp"
    "VNC 端口 5800 tcp"
)

# _addr_has_port <本地地址列> <端口>
# 本地地址列形如 0.0.0.0:8080 / 127.0.0.1:8080 / *:8080 / [::]:8080 / 127.0.0.53%lo:53。
# 判定「末尾的 :端口 就是真实端口」：去掉它之后不应再残留冒号，
# 否则 :80 会误匹配 8080、:53 会误匹配 5353。
_addr_has_port() {
    local addr="$1" port="$2"
    local rest
    [ "$addr" = "${addr%:"$port"}" ] && return 1
    rest="${addr%:"$port"}"
    case "$rest" in
        *:*) return 1 ;;
    esac
    return 0
}

# _listen_port <tcp|udp> <端口>
# 返回 0 = 有监听，1 = 没有，2 = 系统里没有 ss/netstat 无法判断。
# 刻意避开两处方言差异：不把端口拼进 awk 正则（部分 awk 要额外转义），
# 也不用 case 通配（会被 extglob/引号规则绊住）。只做纯字符串比较。
# UDP 那一轮扫描整行的每一列，因为不同 ss 版本/参数下列位置不一致。
_listen_port() {
    local proto="$1" port="$2" out line addr
    if command -v ss >/dev/null 2>&1; then
        if [ "$proto" = "tcp" ]; then
            out="$(ss -lntH 2>/dev/null || true)"
            while IFS= read -r line; do
                [ -z "$line" ] && continue
                addr="$(printf '%s' "$line" | awk '{print $4}')"
                if _addr_has_port "$addr" "$port"; then return 0; fi
            done <<<"$out"
        else
            out="$(ss -lnuH 2>/dev/null || true)"
            while IFS= read -r line; do
                [ -z "$line" ] && continue
                for addr in $line; do
                    if _addr_has_port "$addr" "$port"; then return 0; fi
                done
            done <<<"$out"
        fi
    elif command -v netstat >/dev/null 2>&1; then
        if [ "$proto" = "tcp" ]; then
            out="$(netstat -ltn 2>/dev/null || true)"
        else
            out="$(netstat -lun 2>/dev/null || true)"
        fi
        while IFS= read -r line; do
            [ -z "$line" ] && continue
            addr="$(printf '%s' "$line" | awk '{print $4}')"
            if _addr_has_port "$addr" "$port"; then return 0; fi
        done <<<"$out"
    else
        return 2
    fi
    return 1
}

# port_conflict_hint <名称> <端口> <协议>：说清楚是谁占的。
port_conflict_hint() {
    local name="$1" port="$2" proto="$3" mapped
    : "$name"

    if command -v ss >/dev/null 2>&1; then
        if [ "$proto" = "tcp" ]; then
            log_dim "  当前 TCP/${port} 的监听（含进程）：" >&2
            ss -lntpH 2>/dev/null | awk -v p=":${port}" '$4 ~ (p "$")' | sed 's/^/      /' >&2
        else
            log_dim "  当前 UDP/${port} 的监听（含进程）：" >&2
            ss -lnupH 2>/dev/null | awk -v p=":${port}" '$5 ~ (p "$")' | sed 's/^/      /' >&2
        fi
    fi
    if command -v docker >/dev/null 2>&1; then
        mapped="$(docker ps --format '{{.Names}}\t{{.Ports}}' 2>/dev/null | grep -F ":${port}->" || true)"
        [ -n "$mapped" ] && log_dim "  冲突的容器：${mapped}" >&2
    fi
    log_dim "  处理：改 .env.e2e 里对应的 E2E_*_PORT，或停掉占用者。" >&2
}

# check_ports <name:port:proto> ...：任一端口被占则收集后统一报错退出。
check_ports() {
    local conflicts=() summary=""
    local entry name port proto rc

    for entry in "$@"; do
        IFS=: read -r name port proto <<<"$entry"
        rc=0
        _listen_port "$proto" "$port" || rc=$?
        case "$rc" in
            0) conflicts+=("${name}:${port}:${proto}") ;;
            2)
                log_warn "系统里没有 ss 也 netstat，无法检查 ${port}/${proto} 是否被占用。"
                log_dim "  装 iproute2（sudo apt-get install -y iproute2）后可获得端口检查能力。" >&2
                ;;
        esac
        summary="${summary}${port}/${proto} "
    done

    if [ "${#conflicts[@]}" -eq 0 ]; then
        log_ok "端口可用：${summary}"
        return 0
    fi

    log_error "端口冲突（${#conflicts[@]} 个）："
    local c
    for c in "${conflicts[@]}"; do
        IFS=: read -r name port proto <<<"$c"
        printf '     %s%s %s/%s%s\n' "${C_RED}· " "$name" "$port" "$proto" "${C_RESET}" >&2
        port_conflict_hint "$name" "$port" "$proto"
    done
    fail "有端口被占用，沙箱启动会导致绑定失败或把流量打到别人的服务上。" \
        "改 .env.e2e 里对应的 E2E_GAME_PORT / E2E_QUERY_PORT / E2E_API_PORT / E2E_VNC_PORT 后重试。"
}
# ---------------------------------------------------------------------------
# compose 调用
# ---------------------------------------------------------------------------

# 渲染出的 compose 文件路径（由 e2e-render-env.sh 写入）。
rendered_compose_file() {
    echo "${E2E_RUN_DIR}/docker-compose.e2e.yml"
}

# render_compose：调用渲染脚本，生成实际使用的 compose 文件。
render_compose() {
    if [ ! -x "$E2E_RENDER_SCRIPT" ]; then
        fail "找不到可执行的 ${E2E_RENDER_SCRIPT}。" \
            "请在仓库根目录执行：chmod +x scripts/*.sh"
    fi
    "$E2E_RENDER_SCRIPT" "$@" >/dev/null || fail "渲染 compose 文件失败（见上方输出）。"
}

# compose <args...>：所有 docker compose 调用都走这里，保证项目名与 compose 文件一致。
compose() {
    docker compose \
        -p "${E2E_PROJECT:-$E2E_PROJECT_DEFAULT}" \
        --env-file "$E2E_ENV_FILE" \
        -f "$(rendered_compose_file)" \
        "$@"
}

# ---------------------------------------------------------------------------
# REST 探测
# ---------------------------------------------------------------------------

e2e_api_base() {
    echo "http://127.0.0.1:${E2E_API_PORT:-8080}"
}

# resolve_api_port：确定 API 端口。优先级：
#   调用方显式导出的 E2E_API_PORT > 渲染出的 compose 文件 > 8080
# 导出优先，是为了让 scripts/e2e-fake-api.sh 这类相位联调能不改配置直接指过去。
resolve_api_port() {
    if [ -n "${E2E_API_PORT:-}" ]; then
        return 0
    fi
    local port=""
    if [ -f "$(rendered_compose_file)" ]; then
        port="$(sed -n -E 's/^[[:space:]]*- "([0-9]+):8080"$/\1/p' "$(rendered_compose_file)" | head -n 1)"
    fi
    E2E_API_PORT="${port:-8080}"
}

# api_probe <path>
# 发一次 GET，同时拿到 body 与状态码。结果写进全局变量：
#   API_HTTP_CODE   HTTP 状态码（连接失败时为空）
#   API_BODY        响应体
#   API_CURL_ERR    连接层错误（DNS/连接被拒/超时），成功时为空
# 返回 0 表示请求完成（哪怕是 4xx/5xx）；非 0 表示连接层失败。
api_probe() {
    local path="$1"
    local key="${E2E_API_KEY:-}"
    local -a auth=()
    local tmp
    if [ -n "$key" ]; then
        auth=(-H "Authorization: Bearer ${key}")
    fi

    API_HTTP_CODE=""
    API_BODY=""
    API_CURL_ERR=""

    tmp="$(mktemp)" || return 1
    # 不依赖 curl 的 -w（它的输出时机/格式在不同版本和嵌套 shell 里不一致），
    # 改为把状态码写进响应头文件：HTTP/1.1 200 OK → 取第二个字段。
    if ! curl -sS --max-time "${E2E_HTTP_TIMEOUT:-8}" \
        -D "${tmp}.hdr" -o "${tmp}.body" \
        "${auth[@]}" "$(e2e_api_base)${path}" 2>"${tmp}.err"; then
        API_CURL_ERR="$(cat "${tmp}.err" 2>/dev/null || true)"
        [ -n "$API_CURL_ERR" ] || API_CURL_ERR="curl 请求失败"
        rm -f "$tmp" "${tmp}.hdr" "${tmp}.body" "${tmp}.err"
        return 1
    fi
    API_HTTP_CODE="$(awk 'NR==1 {print $2}' "${tmp}.hdr" 2>/dev/null || true)"
    API_BODY="$(cat "${tmp}.body" 2>/dev/null || true)"
    rm -f "$tmp" "${tmp}.hdr" "${tmp}.body" "${tmp}.err"
    case "$API_HTTP_CODE" in
        [0-9][0-9][0-9]) return 0 ;;
        *)
            API_CURL_ERR="未能解析 HTTP 状态码：${API_HTTP_CODE:-<空>}"
            API_HTTP_CODE=""
            return 1
            ;;
    esac
}

# ---------------------------------------------------------------------------
# 杂项
# ---------------------------------------------------------------------------

# require_repo_root：脚本必须在仓库内运行（脚本自身按相对路径找文件，但与 cwd 无关）。
require_repo_root() {
    if [ ! -f "${E2E_COMPOSE_FILE}" ]; then
        fail "缺少沙箱 compose 模板：${E2E_COMPOSE_FILE}" \
            "仓库不完整；请在完整仓库中运行本脚本。"
    fi
}

# ensure_run_dir
ensure_run_dir() {
    mkdir -p "$E2E_RUN_DIR"
}

# 打印一段「这脚本会做什么/不会做什么」，供各脚本 --help 复用。
print_safety_note() {
    cat >&2 <<'EOF'
安全说明：
  · .env.e2e 含 Steam 凭据，已被 .gitignore 忽略；脚本从不回显密码原文。
  · 默认保留存档卷（玩家的共同财产）；删除存档必须显式 --purge。
  · 默认不注册开机自启；需要时用 --restart unless-stopped 显式开启。
EOF
}
