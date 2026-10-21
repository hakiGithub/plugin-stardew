#!/usr/bin/env bash
#
# e2e-fake-api.sh —— 仅用于验证 e2e-status.sh / e2e-smoke.sh 的判定逻辑
#
# ⚠️ 这不是沙箱的一部分，也不替代真实沙箱。它监听一个本地端口、按给定相位返回
# 与上游一致的 JSON，让你在没有 Steam 账号、不拉镜像的情况下验证脚本的
# 「三层判定 + 失败诊断」是否符合预期。
#
# 用法：
#   scripts/e2e-fake-api.sh --phase downloading --port 18080
#   scripts/e2e-fake-api.sh --phase loaded --port 18080
#   E2E_API_PORT=18080 scripts/e2e-smoke.sh
#
# 相位（从上到下模拟启动过程）：
#   refused    不监听（curl 连接失败）
#   downloading  /status → 200 {isOnline:false, phase:"downloading"}；/health 503 占位
#   starting    /status → 200 {isOnline:false, phase:"starting"}；/health 200 status=ok
#   degraded    /status → 200 但无 farmName/timeOfDay；/health 200 status=degraded
#   loaded      /status 带农场名与游戏时间；/health 200 status=ok；/players 有 1 人
#
# 只依赖 python3（几乎任何 Linux 都有）。按 Ctrl+C 退出。

set -euo pipefail

PHASE="loaded"
PORT="18080"

usage() {
    cat <<'EOF'
e2e-fake-api.sh —— 假 JunimoServer API（仅用于验证脚本判定逻辑）

用法：
  scripts/e2e-fake-api.sh [选项]

选项：
  --phase <相位>   refused | downloading | starting | degraded | loaded（默认 loaded）
  --port <端口>    监听端口（默认 18080）
  -h, --help       显示本帮助

说明：
  · 只返回 /health、/status、/players 三个端点，其余一律 404
  · 不读 .env.e2e、不连 Docker、不产生任何容器或卷
  · 用来在没有 Steam 账号时验证 e2e-status.sh / e2e-smoke.sh 的输出与退出码
EOF
    printf '%s\n' "退出码：0 正常退出；2 参数错误。"
}

while [ $# -gt 0 ]; do
    case "$1" in
        --phase)
            shift
            [ $# -gt 0 ] || {
                echo "错误：--phase 需要一个值" >&2
                exit 2
            }
            PHASE="$1"
            ;;
        --port)
            shift
            [ $# -gt 0 ] || {
                echo "错误：--port 需要一个值" >&2
                exit 2
            }
            PORT="$1"
            ;;
        -h | --help)
            usage
            exit 0
            ;;
        *)
            echo "错误：未知参数 $1" >&2
            usage
            exit 2
            ;;
    esac
    shift
done

case "$PHASE" in
    refused | downloading | starting | degraded | loaded) ;;
    *)
        echo "错误：--phase 只能是 refused/downloading/starting/degraded/loaded" >&2
        exit 2
        ;;
esac

if ! command -v python3 >/dev/null 2>&1; then
    echo "错误：需要一个 python3 来跑这个假 API（sudo apt-get install -y python3）" >&2
    exit 1
fi

echo "[fake-api] 相位=${PHASE} 端口=${PORT}  →  http://127.0.0.1:${PORT}" >&2
echo "[fake-api] 提示：E2E_API_PORT=${PORT} scripts/e2e-smoke.sh" >&2

PHASE="$PHASE" PORT="$PORT" exec python3 - <<'PY'
import json
import os
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

PHASE = os.environ["PHASE"]
PORT = int(os.environ["PORT"])


def status_body():
    base = {
        "playerCount": 0,
        "maxPlayers": 4,
        "serverVersion": "fake-1.0.0",
        "gameVersion": "1.6.15",
        "isOnline": False,
        "isReady": False,
        "dayTransitionComplete": False,
        "farmName": "",
        "serverName": "stardew-e2e-fake",
        "day": 0,
        "season": "",
        "year": 0,
        "timeOfDay": 0,
        "isPaused": True,
        "tps": 60.0,
        "sequence": 1,
        "connectionStatusCode": "steamSessionDown",
    }
    if PHASE == "downloading":
        base["phase"] = "downloading"
    elif PHASE == "starting":
        base["phase"] = "starting"
    elif PHASE == "loaded":
        base.update(
            {
                "isOnline": True,
                "isReady": True,
                "dayTransitionComplete": True,
                "farmName": "FakeFarm",
                "day": 3,
                "season": "spring",
                "year": 1,
                "timeOfDay": 620,
                "isPaused": False,
                "playerCount": 1,
            }
        )
    return base


def health_body():
    if PHASE == "downloading":
        return {"isOnline": False, "phase": "downloading"}
    if PHASE == "degraded":
        return {"status": "degraded", "isFrozen": True, "lastTickMs": 12000, "tickCount": 10}
    return {"status": "ok", "isFrozen": False, "lastTickMs": 16, "tickCount": 12345}


class Handler(BaseHTTPRequestHandler):
    def _send(self, code, payload):
        raw = json.dumps(payload).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):  # noqa: N802
        path = self.path.split("?")[0]
        if path == "/status":
            self._send(200, status_body())
        elif path == "/health":
            self._send(503 if PHASE == "downloading" else 200, health_body())
        elif path == "/players":
            if PHASE == "loaded":
                self._send(200, {"players": [{"id": 1, "name": "FakeFarmer", "isOnline": True, "location": "Farm"}], "sequence": 1})
            else:
                self._send(200, {"players": [], "sequence": 1})
        else:
            self._send(404, {"error": "not found"})

    def log_message(self, fmt, *args):
        sys.stderr.write("[fake-api] %s\n" % (fmt % args))


if PHASE == "refused":
    sys.stderr.write("[fake-api] refused 相位：不监听端口，直接退出（模拟连接被拒）\n")
    sys.exit(1)

HTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
PY
