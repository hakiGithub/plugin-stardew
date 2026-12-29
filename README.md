# plugin-stardew

星露谷物语（Stardew Valley）服务器管理插件，将基于 [JunimoServer](https://github.com/stardew-valley-dedicated-server/server) 的无头联机服务器接入 [Game Platform Manager](https://github.com/hakiGithub/game_platform_manager)，提供实例健康观测、玩家管理、存档备份、模组管理与白名单控制台。

插件由一个 Java PF4J 后端、一个 Vue 3 前端子应用，以及一个随游戏运行的自建 SMAPI 模组 **`stardew-platform-bridge`**（桥接 mod）组成。

## 基本信息

| 项 | 值 |
|---|---|
| `plugin.id` | `plugin-stardew` |
| `gameCode` | `stardew` |
| 插件版本 | `1.0.0` |
| 平台登记状态 | 开发中（本地仓库，尚未在主仓库 `docs/plugins.md` 登记为已上线） |
| 上游运行时 | JunimoServer（镜像 `sdvd/server` + Steam 登录侧车 `sdvd/steam-service`） |
| 通信路线 | 上游 JunimoServer REST API（`:8080`）+ 自建 SMAPI Bridge HTTP（`127.0.0.1:8081`）+ 平台文件/主机命令服务面 |
| REST 前缀 | `/api/plugin/stardew/` |
| 前端开发端口 | `5174` |

## 核心概念

- **无头房主（Headless Host）**：星露谷没有真正的独立服务端（dedicated server）。`--server` 模式启动的是游戏本体进程，扮演一个完整玩家角色但无人操作；`--server` 是**游戏本体参数**，不是 SMAPI 参数。
- **SMAPI 控制台**：模组加载器 SMAPI 的标准输入命令通道（独立线程读 stdin、游戏主线程执行），**星露谷没有 RCON**，本插件不使用宿主 `RconService`。
- **图形环境与 VNC 救火**：即使使用 `--server`，游戏仍依赖 X server（容器中由 Xvfb 提供虚拟显示）。遇到无法编程跳过的事件时，运维人员可通过 VNC（默认端口 `5800`）远程桌面接管。
- **"假绿"（False Healthy）**：指容器/进程存活，但世界存档尚未真正加载的状态。插件通过 `HealthEvaluator` 与 Bridge `/platform/health` 的 `worldLoaded` 字段专门识别这种假健康。
- **存档目录**：`Saves/<FarmName>_<id>/` 必须包含 `<FarmName>_<id>` 与 `<FarmName>_<id>+SaveGameInfo` 两个 XML 文件才算有效存档。

## 功能特性

### 管理菜单（5 项）

菜单路径由 `StardewMenuPaths` 统一定义，`StardewExtension.getMenus()` 与前端路由共用，避免字面量漂移：

| 菜单 | 路由 | 说明 |
|---|---|---|
| 概览 | `/dashboard` | 服务健康状态（含世界是否加载的真实探测）、农场与世界信息、在线人数 |
| 玩家 | `/players` | 在线玩家列表、联机客机槽位（farmhand）状态、踢出、封禁与解封 |
| 存档与备份 | `/saves` | 存档列表、手动创建备份、存档恢复；支持配置自动备份定时计划（`AutoBackupScheduleHandler`） |
| 模组 | `/mods` | 模组列表（解析 `manifest.json`）、上传、删除与配置编辑 |
| 日志与控制台 | `/console` | 分类日志查看、白名单内控制台命令下发（`ConsoleActionRegistry`）与操作审计记录（`StardewAuditService`） |

插件还通过 `StardewInstanceInfoProvider`（ADR-0017）向主平台实例列表提供在线人数信息。

## 架构与通信路线

后端通过 `CompositeStardewGameClient` 组合多个通道，按能力分工：

```
插件 Java 后端（PF4J 子容器）
  ├── JunimoRestClient     → 上游 JunimoServer REST API（容器内 8080，Bearer API_KEY）
  ├── PlatformBridgeClient → 自建 stardew-platform-bridge 模组（仅绑回环 127.0.0.1:8081，Bearer API_KEY）
  └── InstanceFileService / FileAccessService → 模组与存档文件操作、白名单控制台命令与主机侧脚本执行
```

### 为什么需要自建 Bridge 模组

上游 JunimoServer 的 REST API 并未覆盖全部运维动作。`bridge/` 下的 C# SMAPI 模组（UniqueID `GamePlatform.StardewBridge`）作为**独立模组**与上游 `JunimoServer.dll` 并列放在 `Mods/` 目录中，补齐以下端点：

- `POST /platform/kick`、`/ban`、`/unban`：踢人、封禁、解封
- `POST /platform/event`：触发主持人对话式节日事件（部分无主持 NPC 的节日会返回 409）
- `POST /platform/save`：存档保存（有其他玩家在线时默认返回 409，需 `force:true`）
- `POST /platform/backup`、`GET /platform/backup`、`POST /platform/backup/restore`：备份创建、列表与恢复
- `GET /platform/health`：无锁健康探针，返回 `worldLoaded` 与快照时间

Bridge 设计要点（完整端点与状态码见 [bridge/README.md](bridge/README.md)）：

- **不引用上游模组 DLL**：仅参照上游调用序列调用游戏原生 API（`GameActions.cs` 中带 `[UPSTREAM]` 出处注释），不 fork、不修改上游模组。
- **游戏主线程安全**：HTTP 请求线程不直接改游戏状态，写操作经 `GameThreadDispatcher` 派发到游戏主线程执行，带超时原子认领。
- **安全加固**：监听地址强制仅允许回环（`127.0.0.1` / `localhost` / `[::1]`）；`API_KEY` 为空时模组拒绝启动监听；令牌使用 SHA-256 + 常量时间比较；备份恢复路径做防目录穿越校验。
- **密钥托管**：`API_KEY` 在插件侧由 `SecretCipher` 加密后存入 `ExtensionClient`（`StardewApiKeyResource`），主密钥由 `MasterKeyResolver` 解析。

## 部署配置（Docker Compose）

`StardewExtension.getDeployConfigs()` 声明 `docker-compose` 模板（`StardewDeployConfig`）：

| 配置项 | 默认值 / 要求 |
|---|---|
| 服务镜像 | `sdvd/server`（游戏主服务）+ `sdvd/steam-service`（Steam 登录态侧车，避免重启重过 Steam Guard） |
| 镜像版本 | 默认钉住 `1.5.0-preview.140`（变量 `IMAGE_VERSION`）。两个镜像仓库的标签集不完全相同，升级前需核对目标标签是否存在 |
| 工作目录 | `/data` |
| 命名卷 | `sdv-game-data`（挂载到 `/data/Stardew`，约 1.5 GB 游戏本体在此）、`sdv-mods`、`sdv-saves`、`sdv-steam-session` |
| 映射端口 | 游戏 UDP `24642`、查询 UDP `27015`、VNC TCP `5800`；上游 API 端口 `8080` **不映射到宿主机** |
| Steam 账号 | 需配置有效的 Steam 登录凭据，配合 `steam-auth` 侧车维持登录态（详见 ADR-0008） |

### 桥接模组的安装位置（重要）

上游启动脚本会把 `/data/Stardew/Mods/*` 复制到 `/data/Mods/smapi/` 暂存目录，并**先清空 `/data/Mods` 下的部分目录**：

- **正确做法**：将 `stardew-platform-bridge/`（含 `stardew-platform-bridge.dll` 和 `manifest.json`）放到持久卷内的 **`/data/Stardew/Mods/stardew-platform-bridge`**，或挂载只读卷到该具体子路径。
- **错误做法**：不要直接挂载卷到 `/data/Mods` 顶层（会被启动初始化脚本清理覆盖）。
- **环境变量**：确保 Bridge 容器环境变量 `API_KEY` 与插件侧保存的 API Key 一致，并建议设置 `BRIDGE_BACKUP_DIR=/data/Stardew/save-backups` 使备份落在持久卷上。

## 构建与测试

本仓库包含**三套独立生命周期的工具链**，不能只用一条命令串起来：

| 组件 | 工具链要求 | 构建产物 |
|---|---|---|
| 插件后端 | JDK 17+、Maven 3.9+（不继承 `gpm-parent`，不使用 Lombok） | `target/plugin-stardew-1.0.0.jar` |
| 前端子应用 | Node.js 18+ | `src/main/resources/ui/` |
| Bridge SMAPI 模组 | .NET 6 SDK（`net6.0`）+ 星露谷游戏本体 DLL + SMAPI 引用 | `stardew-platform-bridge.dll` + `manifest.json` |

### 1. 平台 SDK（Maven Central 自动解析）

后端以 `provided` 依赖 `io.github.hakigithub:gpm-plugin:1.0.0` 与 `gpm-api:1.0.0`，两者均已发布到 Maven Central，构建时自动下载到本地 Maven 仓库，无需本地预装。

### 2. 构建 Bridge 模组（若需内置或部署模组）

```powershell
# GAME_PATH 指向本机《星露谷物语》安装目录（含 Stardew Valley.dll、StardewModdingAPI.dll、smapi-internal/）
dotnet publish .\bridge -c Release /p:GamePath="C:\Program Files (x86)\Steam\steamapps\common\Stardew Valley"
```

将 `bridge/bin/Release/net6.0/`（或 publish 目录）下的 `stardew-platform-bridge.dll` 与 `bridge/manifest.json` 复制到：

- 用于随 JAR 分发：复制到 `src/main/resources/mods/stardew-platform-bridge/`（**此目录默认不在 Git 中预置编译产物，需自行生成**；只放 dll 和 `manifest.json`，不放 `.pdb`）；或
- 直接部署到游戏容器：复制到游戏实例的 `/data/Stardew/Mods/stardew-platform-bridge/` 目录。

> 没有安装游戏本体 DLL 的环境，可运行仓库自带的桩程序集编译校验脚本 `scripts/verify-bridge-compile-host.ps1`（Windows）或 `scripts/verify-bridge-compile.sh`（Linux/macOS）检查 C# 语法与逻辑编译。注意：目标框架必须保持 `net6.0`，不要改成 `net8.0`（上游镜像运行时基于 .NET 6）。

### 3. 构建前端与后端 JAR

前端产物写入 `src/main/resources/ui/`，**必须先构建前端再打包 JAR**：

```powershell
# 1. 前端构建与测试
Push-Location frontend
npm install
npm run test
npm run build
Pop-Location

# 2. 后端单元测试与打包
mvn clean package
# 只跑测试：mvn test
```

**后端产物**：`target/plugin-stardew-1.0.0.jar`（Spring / PF4J 等框架依赖均为 `provided` 不打包，因此 JAR 体积很小）。

> **切勿在 `pom.xml` 添加 `<annotationProcessorPaths>`**：显式声明处理器路径会关闭 classpath 上的注解处理器自动发现，导致 PF4J 的处理器不再生成 `META-INF/extensions.idx`。结果是"插件显示 STARTED，但菜单不出现、定时任务不生效"且无明显报错。
>
> 每次改完 POM 建议检查扩展索引是否存在：
> ```bash
> unzip -p target/plugin-stardew-1.0.0.jar META-INF/extensions.idx
> # 预期输出包含 com.gameplatform.plugin.stardew.StardewExtension
> ```

### GitHub Actions 自动构建

仓库内置两条互不干扰的工作流：

- **单元测试 CI（[`.github/workflows/build.yml`](.github/workflows/build.yml)，工作流名 `test`）**：push 到 `main`/`master`、提交 Pull Request 时自动触发，只从 Maven Central 解析 GamePlatform SDK 并执行 `mvn -B clean test`；**不构建前端、不打包 JAR、不上传任何产物**，推送 `v*` tag 也不会触发。
- **手动打包 JAR（[`.github/workflows/release.yml`](.github/workflows/release.yml)，工作流名 `release`）**：只在 Actions 页面手动 `Run workflow` 触发，用于功能积累一批后打包看效果。流程包含前端构建、`mvn -B clean package` 与 `plugin.properties`/`ui/index.html`/`Plugin-Id` 校验；产物只上传到该次 Actions 运行页的 **Artifacts**（名称 `plugin-stardew-jar`，保留 30 天）供下载测试，**不会创建或上传到 GitHub Release**。

工作流只构建 Java 插件 JAR 与前端；`bridge/` 下的 C# SMAPI 模组需要游戏 DLL 单独构建。本仓库尚未配置 GitHub 远端，配置后推送才会触发。

下载 Artifact 后放入主平台 `game_platform_manger/backend/plugins/`（或用 `scripts/deploy-plugin.sh` 热部署），即可在「插件扩展台」加载。

## 部署与端到端测试

### 部署到平台

将 `target/plugin-stardew-1.0.0.jar` 复制到主平台 `backend/plugins/` 后启动平台，或使用热部署（在主平台 Git Bash 环境中）：

```bash
PLUGIN_ID=plugin-stardew JAR_NAME=plugin-stardew-1.0.0.jar \
  bash scripts/deploy-plugin.sh --skip-build \
    --jar "D:/program/ai/gpm-workspace/plugin-stardew/target/plugin-stardew-1.0.0.jar"
```

插件实例创建后会通过上游 API 与 Bridge 探测世界健康状态，并将 `API_KEY` 加密存储。

### 本地 E2E 脚本

仓库 `scripts/` 下提供一整套本地容器化 E2E 脚本（参考 `.env.e2e.example` 配置环境变量，不要直接提交真实 `.env.e2e` 凭据）：

```bash
bash scripts/e2e-up.sh        # 启动 E2E 环境（真实或 fake 上游）
bash scripts/e2e-smoke.sh     # 运行冒烟验证
bash scripts/e2e-status.sh    # 查看环境状态
bash scripts/e2e-down.sh      # 销毁环境
```

另有 `e2e-fake-api.sh`（无 Steam 凭据时的模拟上游 API）与 `diagnose-docker-net.sh`（网络诊断）辅助脚本。

## 前端开发调试

```powershell
Set-Location frontend
npm run dev    # http://localhost:5174，/api 代理到主平台 http://localhost:8080
```

dev 模式下使用 `?instanceId=<实例ID>` 指定目标实例；Wujie 嵌入模式下由主应用注入 `instanceId` 与 token（hash 路由）。

## 项目结构

```text
plugin-stardew/
├── pom.xml                               # 独立单模块 Maven POM（无平台父 POM，不用 Lombok）
├── src/
│   ├── main/java/com/gameplatform/plugin/stardew/
│   │   ├── StardewPlugin.java            # PF4J 入口
│   │   ├── StardewExtension.java         # 扩展点实现、5 项菜单与 compose 部署声明
│   │   ├── StardewMenuPaths.java         # 菜单与路由共享的路径常量
│   │   ├── channel/                      # 通道抽象：Composite / JunimoRestClient / PlatformBridgeClient / HealthEvaluator
│   │   ├── console/                      # 白名单命令注册表、日志服务与操作审计
│   │   ├── controller/                   # 状态、玩家、存档、自动备份、模组、控制台控制器
│   │   ├── deploy/                       # StardewDeployConfig（docker-compose 模板）
│   │   ├── extension/                    # StardewInstanceInfoProvider（实例列表在线人数）
│   │   ├── mods/                         # 模组扫描、manifest 解析与名称安全校验
│   │   ├── persistence/                  # API Key 密文与审计的 ExtensionClient 模型
│   │   ├── players/                      # 玩家与封禁业务逻辑
│   │   ├── saves/                        # 存档备份/恢复与实例生命周期联动
│   │   ├── schedules/                    # 自动备份定时计划 Handler 与声明
│   │   └── secret/                       # API Key 生成、主密钥解析与对称加密
│   ├── main/resources/
│   │   ├── plugin.properties             # PF4J 插件清单
│   │   └── ui/                           # 前端构建产物（不入 Git）
│   └── test/                             # JUnit 单元测试
├── bridge/                               # C# SMAPI 模组 stardew-platform-bridge（net6.0）
│   ├── stardew-platform-bridge.csproj
│   ├── manifest.json                     # UniqueID: GamePlatform.StardewBridge
│   ├── ModEntry.cs                       # 入口、配置读取与监听器生命周期
│   ├── PlatformEndpoints.cs              # 路由、Bearer 鉴权与 JSON 响应
│   ├── GameThreadDispatcher.cs           # HTTP 线程 → 游戏主线程任务派发
│   └── GameActions.cs                    # 具体游戏 API 调用序列
├── frontend/                             # Vue 3 + Vite 前端子应用（端口 5174）
├── docs/
│   ├── adr/                              # ADR-0001 ~ 0012
│   ├── build.md                          # 详细构建与平台 SDK 版本踩坑记录
│   ├── compatibility.md                  # 版本兼容性说明
│   └── research/                         # 上游调研资料
├── scripts/                              # 桥接编译校验与 E2E 脚本
├── CONTEXT.md                            # 领域术语表（必读：精确术语与避免用词）
└── AGENTS.md                             # Agent 协作约定（Issue 追踪、triage 标签）
```

## 已知限制

1. **节日与强制事件的硬限制**：部分节日过场和不可跳过事件会夺走房主控制权且没有通用编程跳过入口，属于星露谷游戏机制的架构级限制，不是插件缺陷——极端卡住时需要通过 VNC（端口 5800）人工介入。Bridge 的 `/platform/event` 只覆盖主持人对话式主事件；幽灵节、冬星宴等无主持 NPC 的节日返回 409，且不会附带倒计时广播公告。
2. **版本强绑定与反射依赖**：Bridge 针对星露谷 **1.6.15**、SMAPI **4.5.2**（.NET 6）及 JunimoServer 1.4.1 系列实现，部分非公开游戏成员通过反射访问（未命中时明确返回 HTTP 501 而不静默失败）。升级游戏或上游镜像版本前，必须对照上游变更复核 `GameActions.cs` 的 `[UPSTREAM]` 调用序列。
3. **封禁不保证跨重启持久**：上游使用运行时字典 `Game1.bannedUsers` 保存封禁，重启进程后可能丢失；如需持久封禁，平台侧需记录并在开服后重新下发封禁指令。
4. **存档与恢复的安全约束**：有其他玩家在线时执行存档会被默认拒绝（返回 409，因为 `saveFarmhands()` 会重置客机状态），仅在明确评估后可传 `force:true`；**恢复存档必须在停机状态下进行**（运行中覆盖游戏持有的存档极易损坏世界），恢复前现场会备份到 `Backups/` 目录。
5. **控制台命令白名单**：出于安全考虑，Web 控制台只开放白名单内的只读/管理命令，不支持任意 Lua 执行；Steam 登录依赖外部账号凭据与 `steam-auth` 侧车。
6. **换世界需重启进程**：游戏回到标题界面时 Bridge 的 HTTP 监听器随之关闭且不会自动重开，切换世界应通过重启容器/实例完成。

## 相关文档与许可证

- [CONTEXT.md](CONTEXT.md) — 领域术语表与概念边界定义
- [docs/build.md](docs/build.md) — 详细构建步骤、PF4J 独立仓库坑位与平台 SDK API 注意事项
- [docs/compatibility.md](docs/compatibility.md) — 游戏 / SMAPI / 上游版本兼容性矩阵
- [bridge/README.md](bridge/README.md) — Bridge 模组完整接口文档、线程模型、安全说明与冒烟清单
- [docs/adr/](docs/adr/) — 架构决策记录 ADR-0001 ~ 0012（上游选择、三路控制通道拆分、Bridge 决策、密钥加密、Steam 凭据与命令白名单等）

本仓库暂未附带 `LICENSE` 文件，默认保留所有权利。
