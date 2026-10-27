# ADR-0002: 插件同时承担部署模板与运维功能

日期：2026-10-21 · 状态：已接受

## 背景

平台的分层是：`games/*.yml` + `DeployAdapter` 负责建实例，插件负责实例建好之后的增强。但 **星露谷不在 LinuxGSM 支持名单里**，平台 `backend/core/src/main/resources/games/` 下也没有 `stardew.yml`。若插件只做运维，用户拿到的是一个「插件装好了但无处可用的空壳」——没有任何部署路径能产出一个星露谷实例。

## 决策

插件**两条腿都走**：

1. **部署**：实现 `getDeployConfigs()`（ADR-0008），声明一个 `docker-compose` 部署类型的配置节，内含上游镜像 `sdvd/server`、`sdvd/steam-service` 侧车、端口（24642/udp 游戏、27015/udp 查询、5800 VNC、8080 API）、卷（`game-data`、`saves`、`steam-session`）与变量表。
2. **运维**：插件菜单提供概览、玩家、存档与备份、模组、日志与控制台（见 ADR-0005）。

**部署类型的限制**：只声明 `docker-compose` 一种。因为平台 `DeployAdapter` 仅支持 `linuxgsm` / `docker` / `docker-compose` / `linuxgsm-docker` 四种，而星露谷只可能落在 `docker-compose`。

## 后果

- 用户可在平台部署向导里一站式创建星露谷实例，不再是「装完无处用」。
- `getDeployConfigs()` 是读取时合并、热部署即生效，后续调整模板不需要动平台代码。
- 风险：平台**不提供**星露谷的「游戏元数据」（图标、默认端口等）。需要评估是否要往平台 `games/` 提交 `stardew.yml`——按 ADR-0002 的范围隔离原则，优先用插件的 `getDeployConfigs()` 覆盖，不直接改平台。

## 未决

- 游戏图标 `icon` 从哪来（插件能否声明，还是必须平台 `games/stardew.yml` 提供）——待查。

## 修订（2026-10）：目录约定以实测镜像为准

用 `sdvd/server:latest` 实际跑 `docker run --entrypoint cat /startapp.sh` 核对后，发现此前按**源码快照**推断的目录结构与**实际镜像**不一致，已修正：

| 项 | 原（源码快照） | 实测镜像 | 说明 |
|---|---|---|---|
| `GAME_DEST_DIR` | `/data/game` | **`/data/Stardew`** | 游戏与 SMAPI 装在这里 |
| SMAPI 模组目录 | `/data/Mods` | **`/data/Stardew/Mods`** | 启动命令未传 `--mods-path`，用默认寻址 |
| `/data/Mods` 的性质 | 当作模组目录 | **启动时清空重建的暂存区** | `init_mods()` 先 `rm -rf /data/Mods/smapi/` 再从游戏目录复制 |

**影响**：若把模组卷挂到 `/data/Mods`，用户装的模组会在下次启动时被 `init_mods()` 清掉。现在 `sdv-mods` 卷挂在 `/data/Stardew/Mods`，`sdv-game-data` 挂在 `/data/Stardew`。

同时确认了两件与设计直接相关的事：

- **命令注入确实走 FIFO**：`/startapp.sh` 用 `mkfifo /tmp/smapi-input` + `script -q -f -c "tail -f FIFO | SMAPI"`。这与本研究结论一致，不是 tmux。控制台功能（票 09）据此实现。
- **`smapi-config.json` 里 `ListenForConsoleInput: true`**，控制台输入通道确实开启。

教训：**源码快照不等于发行镜像**。涉及路径、启动方式、文件布局的决策，必须在真实镜像上核实，不能只读源码。
