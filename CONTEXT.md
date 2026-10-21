# CONTEXT — plugin-stardew 术语表

本项目的领域：把《星露谷物语》(Stardew Valley) 的**无头联机服务器**接入 GamePlatform 平台，作为一个插件（`gameCode=stardew`）管理实例的部署、观测与运维。以下术语按「含义精确、避免同义词漂移」定义。

## 星露谷域术语

| 术语 | 定义 |
|---|---|
| **无头房主（headless host）** | 以 `--server` 参数启动的游戏本体进程，扮演完整玩家角色但无真人操作。**注意**：`--server` 是**游戏本体**参数，不是 SMAPI 参数（SMAPI 只认 `--developer-mode` 等 5 个）。 |
| **SMAPI** | Stardew Modding API，游戏模组加载器。星露谷的无头运行、控制台命令、模组能力都由它承载。 |
| **SMAPI 控制台** | SMAPI 独立线程 `Console.ReadLine()` 读标准输入、主线程 `OnGameUpdating` 派发的命令通道。**不是** RCON。 |
| **存档（save）** | `Saves/<FarmName>_<id>/` 目录，必须含 `<FarmName>_<id>` 与 `<FarmName>_<id>+SaveGameInfo` 两个 XML 文件。 |
| **farmhand** | 联机时的客机玩家角色；与「房主」相对。JunimoServer 的 API 有专门的 farmhand 槽位管理。 |
| **节日（festival）/ 不可跳过事件** | 夺走房主控制权、无编程跳过入口的强制事件。**架构级无解**，只能人工介入（进 VNC）。这是本项目的已知硬限制，不是缺陷。 |
| **Xvfb / VNC** | 无头环境下的虚拟显示与观测通道。星露谷即使 `--server` 也**不能**脱离 X server 运行（社区与官方均无此结论支持）。VNC 是人工救火入口。 |

## 上游术语

| 术语 | 定义 |
|---|---|
| **JunimoServer** | `stardew-valley-dedicated-server/server`，MIT，369★，SMAPI 4.5.2 / 星露谷 1.6.15 对齐。**本项目的上游运行时**：提供官方镜像、steam-auth 侧车、HTTP API、自动备份、CLI 控制台。 |
| **svds** | JunimoServer 的项目代号（`sdvd` 是其 Docker Hub 组织名：`sdvd/server`、`sdvd/steam-service`）。本地快照位于 `.work/sources/svds`。 |
| **steam-auth 侧车** | `sdvd/steam-service` 容器，负责 Steam 登录态的独立保存（`steam-session` 卷），使容器重启**无需重过 Steam Guard**。 |
| **attach-cli** | `docker compose exec server attach-cli`，JunimoServer 的 tmux 分屏控制台：上栏日志、下栏命令输入，非 `cli` 前缀的输入直接送 SMAPI 控制台。 |
| **puppy-stardew-server** | 一个早期同类开源项目（分析见 `D:\program\doc\20-knowledge\software\puppy-stardew-server-analysis.md`）。**仅作参考实现**，不进入本项目的运行路径。 |

## 平台术语映射

| 平台概念 | 本项目用法 |
|---|---|
| **GameInstance（实例）** | 一个实例 = 一个星露谷世界（一份存档 + 一个 JunimoServer 容器组）。 |
| **gameCode** | `stardew`（ADR-0007）。 |
| **`getDeployConfigs()`（ADR-0008）** | 插件声明 `docker-compose` 部署模板，把上游镜像与变量写进平台部署向导。 |
| **`InstanceFileService`** | 以 `(instanceId, relativePath)` 寻址；docker 型实例走 `docker exec` + `docker cp`。用于存档与模组文件操作。 |
| **`FileAccessService.executeCommand(hostId, cmd, timeoutMs)`** | 主机级命令执行。需要绕过平台抽象直连 `docker exec` 时使用。 |
| **`InstanceInfoProvider`（ADR-0017）** | 按实例提供动态信息（玩家数等），插件子容器内的 `@Component`。 |
| **`ExtensionClient`** | 插件持久化唯一入口，绑定 pluginId。本项目存插件发明的元数据（实例 ↔ API_KEY 映射、备份索引）。 |
| **`TaskHandler` / `ScheduledTaskHandler`** | 两套不通用：前者用于异步任务（备份、上传，有重试/互斥），后者用于定时计划（定时备份）。 |
| **`RconService`** | **星露谷不适用**，本插件不使用。 |

## 避免的近义说法

- 说「无头房主」不说「dedicated server」——星露谷没有真正的 dedicated server，房主是完整玩家。
- 说「SMAPI 控制台」不说「RCON」——星露谷无 RCON。
- 说「JunimoServer」不说「上游服务端/游戏容器」——避免与平台「实例」混淆。
- 说「备份恢复（restore）」不说「存档上传覆盖」——上游已有 restore 接口，不要退化成 puppy 的手工覆盖做法。
- 说「假绿」时明确指「容器/进程活着但世界未加载」这一具体失效态。
