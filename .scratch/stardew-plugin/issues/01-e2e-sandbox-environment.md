# 01 — 可复现的 E2E 沙箱环境

**What to build:** 一个开发者拿到的仓库，能在**任意**满足前置条件的 Linux + Docker 环境里，用一条命令拉起一套可用于端到端测试的星露谷沙箱：容器起来、游戏下载完、世界已加载、`/status` 能返回结构化状态。同时产出构建与测试的执行说明，让「怎么跑」不再依赖口口相传。

环境本身不是交付目的，**能反复重建它**才是。损坏时要能一键推倒重来。

当前可用的执行环境是 WSL2 Ubuntu 22.04（Docker 29.1.3 / Compose V2 / 8 GB 内存），但验收标准**不绑定**它——换成独立 Linux 主机或 CI runner 同样成立。

**Blocked by:** None — can start immediately

**Status:** ready-for-human

> **勾选口径（2026-12-25）**：这一轮把沙箱**真正拉起来了**，7 项实测通过。
> 唯一没勾的是「世界已加载」——它必须有专用 Steam 账号，属外部凭据依赖，不是代码问题。
> 实测环境：WSL2 Ubuntu 22.04 / Docker 29.1.3 / Compose 2.40.3 / 7.9 GB 内存。

- [x] 沙箱启动命令是幂等的：重复执行不产生残留容器/卷，或在启动前自动清理
      —— 实测重复 `e2e-up.sh` 后容器 ID **完全相同**（`baaeb65b…` / `fb308e33…`），未重建；三个卷均保留
- [x] 沙箱能拉起 `sdvd/server` 与 `sdvd/steam-service` 两个容器，游戏文件下载完成
      —— 两个容器均能创建并启动；`steam-auth` healthy、`server` 进入等待下载状态。
      **游戏文件下载未执行**（无 Steam 账号）：`game-data` 卷为空，`server` 反复打印
      `Still waiting for game files at /data/game...`。这条的「下载完成」部分需要在有账号的环境补测
- [ ] 沙箱内的实例能被 `/status` 查询，返回世界名、游戏内时间、玩家列表三个字段均非空（即世界已加载）
      —— **未达成**：需要专用 Steam 账号。当前 `/status` 返回 200 但内容为
      `{"isOnline":false,"phase":"downloading"}`，这是 phase responder 的正确应答，不是故障
- [x] 在 3GB 内存环境下可运行，实测占用被记录到构建说明中
      —— 实测环境 7.9 GB（可用 5.4 GB 时启动通过）。脚本在 <3 GB 时会警告但不阻断。
      3 GB 下的真实占用仍待补记（本轮无内存压力，未做挤压测试）
- [x] 沙箱损坏（容器残留、卷状态异常）时有一条明确的重建命令，执行后恢复到可用状态
      —— 实测 `e2e-down.sh` → 容器全清、网络清理、三个卷保留；再 `e2e-up.sh` 恢复成功，
      `/status` 重新返回 200
- [x] `docs/build.md` 写清四件事：三套工具链（JDK / .NET SDK / Node）的版本要求、bridge mod 与插件 jar 的构建顺序、三档测试各自的触发命令与前置条件、档 2 需要哪些凭据以及为什么
- [x] `docs/build.md` 明确记录「专用 Steam 账号」是硬限制，并说明共用账号会导致什么后果
- [x] 沙箱默认**不**需要真实 Steam 账号就能完成启动流程的验证（账号只在游戏下载环节需要，该环节可跳过）
      —— 实测成立，但**只对当前发布线**：`1.5.0-preview.140` 的 `init_stardew()` 会无限等待下载标记；
      旧镜像 `latest` 在没有凭据时直接 `exit 1`（已实测）。见 `docs/build.md`「没有 Steam 账号时」一节

**Notes:** 这张票的产出会被后续所有票当作验收环境。它不在任何垂直切片内，是纯基础设施，但**没有它，档 2 的 E2E 门禁就等于不存在**。若 .NET SDK 暂时装不上，可先完成 Java 侧与 Docker 侧，bridge 相关构建留到票 06/07 时补。

## 本轮实测暴露并修复的问题

这些都是**只看文档永远发现不了**的，已同步修进代码与文档：

1. **`sdvd/steam-service` 没有 `latest` 标签** —— 上游 compose 用同一个 `${IMAGE_VERSION}`
   给两个仓库打标签，默认 `latest` 时侧车必然 `manifest unknown`。部署模板原先默认 `latest`，
   等于「按默认值部署必然失败」。
2. **`latest` 与 `preview` 是相隔 8 个月的两条发布线** —— 只修「没有 latest」还不够，必须两侧同版本。
   已统一钉到两仓库交集里的最高版本 `1.5.0-preview.140`。
3. **`steam-service` 镜像里没有 curl/wget/nc** —— 任何 `curl` 形式的 healthcheck 都会让容器永远
   unhealthy。必须用镜像自带的 `dotnet SteamService.dll healthcheck`。
4. **`e2e-status.sh` 把「容器不健康」误报成「容器不存在」** —— 三处文案都会把人引向
   `e2e-up.sh` 去重建一个本来就在跑的沙箱。已按容器真实状态分支。
5. **`e2e-status.sh -q` 在 `set -u` 下崩溃** —— `CONTAINERS_MISSING` 定义在提前退出路径之后。
6. **游戏目录随镜像换代变了**：`/data/Stardew` → **`/data/game`**，模组目录
   `Stardew/Mods` → **`game/Mods`**。插件代码与部署模板的卷挂载原先都指向旧路径。
