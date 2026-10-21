# JunimoServer (svds) REST API 覆盖度核实 —— 能否替代 docker exec + tmux 控制台通道

> 调研日期：2026-10-21 ｜ 目的：判定 JunimoServer 内置 HTTP API 是否足以覆盖「GamePlatform 插件」所需的读写操作，从而决定是否还需要保留 docker exec + tmux 的控制台通道
> 方法：只读精读本地快照 `D:\program\ai\plugin-stardew\.work\sources\svds`（`4e4e4eb`，2026-09-26，mod 版本 `1.4.1`）的**路由注册源码**（`[ApiEndpoint]` 属性 + `HandleRequestAsync` 的 `switch` 分派），并按需检索 `docker/`、`docs/`；未联网。
> 证据分级：**【一手】**＝源码/仓内文档原文可核，附 `文件:行号`；**【推断】**＝基于一手事实的推理；**【未证实】**＝仓内无可靠一手来源。
> 行号基准：`mod/JunimoServer/Services/Api/ApiService.cs`（5344 行）、`.../ApiService.TestEndpoints.cs`（2866 行）、`.../ApiService.TestEndpoints.Models.cs`。

---

## 0. 结论（5 行）

1. **判定：部分（REST 可做主通道，但不能完全替代 CLI/tmux）。**
2. 读操作（状态/玩家/分槽/日期时间/TPS/FPS/设置/备份状态）**100% 有端点**，写操作的大头（时间、时钟倍率、渲染、新开档、重载世界、授权、删分槽、聊天）也都有端点。
3. **但 6 类写入没有 REST 端点**：踢人、封禁/解封、创建/列表/恢复备份、改游戏内设置、优雅关服/重启、触发存档；其中前三类在源码里**连控制台命令都没有**，只能走 `docker exec` 文件/进程操作。
4. **框架级兜底通道不可用于生产**：唯一能「任意调用控制台命令」的 `POST /test/console` 被 `Env.IsTest`（`SDVD_ENV=test`）硬门禁，生产环境返回 404（`ApiService.cs:2198-2207`）。
5. **结论**：插件应采用「REST 为主（状态/玩家/时间/备份读/聊天/重载）+ 容器 exec 为辅（踢人封禁、备份创建与恢复、改设置、关服重启、强制存档）」的双通道架构；cli/tmux **不是必须**（命令可经 FIFO 或 exec 直写），但在「节日/事件卡死人工介入」这一条上是**唯一可用手段**（`!event` 是游戏内聊天命令，REST 无法触发）。

---

## 1. 端点全表（以源码路由注册为准）

### 1.1 生产路由（`ApiService.cs` 的 `HandleRequestAsync` switch，`ApiService.cs:2109-2339`）

鉴权口径：除标 **公开** 外，均需 `API_KEY`（若 `API_KEY` 为空则全部放开）。公开集合由反射从 `[ApiEndpoint(Public = true)]` 自动构建（`ApiService.cs:1177-1188`）。

| # | Method | Path | 作用 | 鉴权 | 源码锚点 |
|---|---|---|---|---|---|
| 1 | GET | `/status` | 服务器状态快照：`isOnline`/`isReady`/`dayTransitionComplete`/`farmName`/`day`/`season`/`year`/`timeOfDay`/`isPaused`/`playerCount`/`maxPlayers`/`tps`/邀请码与连接码 | **公开** | `:2811`、`:2820-2896`、模型 `:43-141` |
| 2 | GET | `/players` | 在线玩家：`id`/`name`/`isOnline`/`location`（**无**分槽位号、**无**加入时间） | 需 key | `:2899`、模型 `:146-162` |
| 3 | GET | `/farmhands` | 全部 farmhand 槽：`id`/`name`/`isCustomized`（**无**槽位序号、**无**占用者） | 需 key | `:4176`、模型 `:481-491` |
| 4 | GET | `/health` | 存活探测：`status`(ok/degraded)/`isFrozen`/`lastTickMs`/`pendingActions`/`tickCount` + Steam/Galaxy 侧信号；**不阻塞游戏线程**，卡死时仍回 200 | **公开** | `:3474-3533` |
| 5 | GET | `/wait/status` | 长轮询 `/status`，过滤条件 `since`/`isReady`/`dayTransitionComplete`/`isPaused`/`day`/`playerCount`，超时 408（上限 10s） | 需 key | `:3559-3616`、`:3539` |
| 6 | GET | `/wait/players` | 长轮询 `/players` | 需 key | `:3777` |
| 7 | GET | `/wait/farmhands` | 长轮询 `/farmhands`（支持 `hasFarmhand`/`requireCustomized`） | 需 key | `:3852`、`:1133-1140` |
| 8 | GET | `/wait/health` | 长轮询 `/health`（`ready` 谓词基于 tick 新鲜度） | 需 key | `:3978`、`:3541-3544` |
| 9 | GET | `/diagnostics/state` | 直接读 `Game1` 的实时引擎快照（E2E 诊断用）：`otherFarmerUids`/`netReady`/`newDaySync`/`activeClickableMenu`/`timeOfDay`/`cabins`/`farmhandData`/`disconnectingFarmers`/`hostLocation` 等 | 需 key | `:2920-2928`、`:190-259` |
| 10 | GET | `/diagnostics/handler-timing` | 各 handler 平均耗时 | 需 key | `:3743` |
| 11 | GET | `/stats` | 性能：`fps`/`tps`/`avgTickMs`/`memoryMb`/`gcGen0-2`/`pendingActions`/`gameThreadWaitMs`/`uptimeSeconds` | 需 key | `:4154-4173` |
| 12 | GET | `/settings` | **只读** `server-settings.json`：`game.farmName/farmType/profitMargin/startingCabins/spawnMonstersAtNight`、`server.maxPlayers/cabinStrategy/separateWallets/existingCabinBehavior/allowCabinRelocation` | 需 key | `:4185-4209` |
| 13 | GET | `/cabins` | 小屋策略/总数/已分配/可用/位置/迁移状态/堆叠点 | 需 key | `:4212-4229` |
| 14 | GET | `/rendering` | 当前渲染帧率（0 = 关） | 需 key | `:4231-4236` |
| 15 | GET | `/screenshot` | 截图（base64 PNG，走游戏线程） | 需 key | `:4238-4245` |
| 16 | GET | `/auth` | 密码保护状态：`enabled`/`authenticatedCount`/`pendingCount`/`timeoutSeconds`/`maxAttempts` | 需 key | `:4292-4322` |
| 17 | GET | `/swagger/v1/swagger.json` | OpenAPI 规范（**路径含 `v1` 但非 HTTP 版本前缀**） | **公开** | `:5290`、spec 版本串 `:1984-1995` |
| 18 | GET | `/docs` | 内嵌 Swagger/文档 UI | **公开** | `:5299` |
| 19 | POST | `/rendering?fps=N` | 设渲染帧率（0 关） | 需 key | `:4360`、分派 `:2280-2283` |
| 20 | POST | `/time?value=600-2600` | 设游戏内时刻（600=6:00，2600=次日 2:00），并主动 push 到客户端 | 需 key | `:4390-4455` |
| 21 | POST | `/clock-speed?multiplier=N` | 时钟倍率（`>0`，1 = 恢复默认） | 需 key | `:4457-4509` |
| 22 | POST | `/roles/admin?name=\|playerId=` | 授予管理员（二选一，否则 400） | 需 key | `:4530` |
| 23 | POST | `/auth/timeout?value=N` | 改未认证踢出超时 | 需 key | `:4324-4336` |
| 24 | POST | `/newgame` | **JSON body** 创建新游戏（`farmType`/`farmName`/`startingCabins`/`cabinStrategy`/`maxPlayers`/`profitMargin` 等），未给字段取 settings 默认 | 需 key | `:4842-5104` |
| 25 | POST | `/reload` | 重读 `server-settings.json` 并在进程内重载当前世界（**不是容器重启**）；要求 0 客户端在线否则 409；阻塞等待完成，120s 超时 504 | 需 key | `:5106-5210`、`:5143-5149` |
| 26 | DELETE | `/farmhands?name=\|playerId=` | 删除 farmhand（要求离线；存档中拒绝） | 需 key | `:4609-4698` |
| — | GET | `/ws` 升级 | WebSocket（见 §1.3，**先于鉴权处理**，走消息内 token 认证） | WS 内认证 | `:2184-2188`、`:2447-2656` |

补充：非法方法返回 405（`:2335-2339`）；游戏线程繁忙（存档/日切）时返回 503 + `retry: true`（`:2341-2363`）；错误响应统一 `{ error, ... }`。

### 1.2 生产环境不可达的路由：`/test/*`（31 条）

全部被 `IsTestPath` + `Env.IsTest` 双重门禁（`ApiService.TestEndpoints.cs:35-36`；`ApiService.cs:2198-2207`）。`Env.IsTest` 决定于环境变量 `SDVD_ENV`（`mod/JunimoServer/Env.cs:15-20`，默认 `production`）。生产镜像/`docker-compose.yml` **不设** `SDVD_ENV`（`docker-compose.yml`、`docker/modern/docker-compose.yml` 全仓检索无此键），只有 E2E 容器设 `SDVD_ENV=test`（`tests/JunimoServer.Tests/.../ServerContainer.cs:296`）。生产环境命中 `/*` → 401（无 key）或 404（有 key），与未知路由不可区分（`:2196-2203`）。

| Method | Path | 作用 | 锚点 |
|---|---|---|---|
| GET | `/test/crops` | 枚举世界内所有带作物的 HoeDirt | `TestEndpoints.cs:215` |
| GET | `/test/festival_state` | 读 host 节日状态（`isFestivalDay`/`whereIsTodaysFest`/`isFestivalActive`/`festivalStartReady/Required`/`festivalEndReady/Required`/`timeOfDay`） | `:311-347` |
| GET | `/test/farmers` | 某地点内的 farmer（`location`，默认 Farm） | `:349` |
| GET | `/test/object_at_tile` | 某格是否有 Object | `:407` |
| POST | `/test/set_date` | 直接设 season/day/year | `:460-529` |
| GET | `/test/farmevent_state` | 读 host 当前过夜 FarmEvent | `:573` |
| POST | `/test/farmevent` | 排队一个过夜 FarmEvent | `:601` |
| POST | `/test/saver_crop` | 改 CropSaver 记录 | `:645` |
| POST | `/test/lightning_strike` | 对某格作物确定性落雷 | `:784` |
| POST | `/test/debug_command` | 用 `Game1.game1.parseDebugInput` 执行**原版调试命令** | `:889-934` |
| POST | `/test/host_farmhouse_bed` | 替换 host 农舍所有床 | `:936` |
| POST | `/test/set_ip_connections` | 运行期翻转 LAN/IP 门 | `:984` |
| POST | `/test/host_menu` | 开/关一个惰性 host 菜单 | `:1028` |
| POST | `/test/stamp_claim` | 给未定制分槽打上伪造认领标记 | `:1070` |
| POST | `/test/precustomize_farmhand` | 预定制空分槽 | `:1151` |
| POST | `/test/break_cabin_link` | 打断 cabin↔farmhand 链接 | `:1277` |
| POST | `/test/stamp_lobby_home` | 污染分槽 + 合成 NPC 配偶的 lobby home 字段 | `:1411` |
| POST | `/test/galaxy_relogin` | 触发 Galaxy 重登（不中断） | `:1554` |
| POST | `/test/seed_import_source` | 伪造可导入 owner 的 master + FarmHouse | `:1588` |
| POST | `/test/import_save` | 克隆存档并跑 `saves import` | `:1772` |
| POST | `/test/console` | **按名字调用任意已注册控制台命令**（反射 `SCore.CommandManager`） | `:1889-1937`、`:1945-1975` |
| POST | `/test/corrupt_save` | 克隆并损坏存档 | `:2132` |
| POST | `/test/fail_next_newgame` | 让下次建档抛错 | `:2197` |
| POST | `/test/force_save` | **同步持久化当前世界**（不日切），超时 60s | `:2217-2258` |
| GET | `/test/save_tmp_exists` | 存档旁是否残留 `.tmp` | `:2260` |
| GET | `/test/wedding_state` | 读 host 婚礼状态与 wait-gate 计数 | `:2301` |
| GET | `/test/npc_sprite_integrity` | NPC 精灵完整性扫描状态 | `:2384` |
| POST | `/test/break_npc_sprite` | 置空某 NPC 的 Sprite | `:2424` |
| POST | `/test/heal_npc_sprites` | 立即执行精灵修复扫描 | `:2463` |
| POST | `/test/pacing_probe_spawn` | 生成节拍探针实体 | `:2514` |
| GET | `/test/pacing_probe_state` | 读探针实体状态 | `:2720` |

> **重要**：`/test/console` 的注释直接承认「`saves reload` 的 guard/kick 路径只存在于控制台命令里——没有任何 HTTP 端点能到达它，SMAPI 4.4 没有公共的命令调用 API」（`TestEndpoints.cs:1900-1901`）。这说明**上游自己知道存在 REST 覆盖空洞**，只是选择用 test-only 端点填坑而非产品化。

### 1.3 WebSocket `/ws`（生产可用）

- 握手在鉴权**之前**处理（`ApiService.cs:2184-2188`），因此 `API_KEY` 存在时也必须先连上再认证。
- 认证：连接后 10s 内发 `{"type":"auth","payload":{"token":"<API_KEY>"}}`，成功回 `auth_success`，失败回 `auth_failed` 并关闭（`:2510-2606`）；`API_KEY` 未设时自动通过（`:2461-2470`）。
- 客户端 → 服务端消息类型：`auth` / `ping` / `chat_send`（`{author, message}`）（`:2668-2694`）；**其它类型被静默忽略**（`switch` 无 default，`:2694`）。
- `chat_send` 不直接写聊天，而是抛 `OnExternalChatMessage` 事件（`:2688-2690`），由 `ChatCommandsService.HandleExternalChatMessage` → `SendExternalMessage` 以 `"(Web) {author}: {message}"` 形式 `SendPublicMessage` 广播（`ChatCommands.cs:59`、`:65-84`、`:116-119`）；作者名截 32 字符、消息截 450 字符、去控制字符（`:67-79`、`:89-114`）。
- 服务端 → 客户端：`auth_success`/`auth_failed`/`pong`/`chat`（`{playerName,message,timestamp}`，`:2429-2445`）。
- 限长：单消息 16KB（`:1514`）。

---

## 2. 覆盖度矩阵（11 项平台需求）

| # | 平台需求 | 判定 | 端点 / 缺什么 |
|---|---|---|---|
| 1 | **读服务状态**（是否在跑 / 世界是否已加载 / 存档名 / 游戏内日期时间 / TPS / FPS） | ✅ **有端点**（存档名需注意） | 「在跑」= `GET /health`（`isFrozen`/`lastTickMs`，`ApiService.cs:3474`）；「世界已加载」= `/status` 的 `isOnline`+`isReady`+`dayTransitionComplete`（`:2879-2882`、定义 `:86-99`）；日期/时间 = `/status` 的 `day`/`season`/`year`/`timeOfDay`（`:2887-2890`）；TPS = `/status.tps`（30s 均值，`:131-132`、`:2824-2825`）+ `/stats.tps`（即时值，`:4162`）；FPS = `/stats.fps`（`:4161`）+ `/rendering.fps`（`:4231`）。**「存档名」无独立字段**：`farmName` 是农场名（`:1469`），不是 `Saves/<Name>_<id>` 目录名；要拿目录名需走 `saves info`/`saves` 控制台命令（`SavesCommand.cs:25-47`）或读 `junimohost.gameloader.json`（`docs/features/backup.md:73-77`）。**天气无字段**（全仓无 weather 出现在 `/status` 模型中） |
| 2 | **读在线玩家列表**（名字 / farmhand 槽位 / 加入时间） | ⚠️ **部分** | `GET /players` 给 `id`/`name`/`isOnline`/`location`（`:2899`、`:146-162`）；`GET /farmhands` 给 `id`/`name`/`isCustomized`（`:4176`、`:481-491`）。**「槽位号」两个模型都没有**——`/diagnostics/state` 才给 `farmhandData`（`ApiService.TestEndpoints.Models` 的 `DiagnosticsFarmhandState`）但那在生产可用（`/diagnostics/state` 是生产路由）；**「加入时间」wire 上不存在**：快照里有 `PlayerFirstSeenAtUtc`，但文档明确写着「Kept off the wire-serialized PlayerInfo so the public /players response shape doesn't change」（`ApiService.cs:1125-1131`），只能在 `X-Snapshot-Age-Ms` 之类侧面推断，或自建轮询记录首次出现时间 |
| 3 | **踢人 / 封禁** | ❌ **无，需绕行** | 全端点清单里没有任何 kick/ban/unban 路由（§1.1 已穷举）。能力只存在于**游戏内聊天命令**：`!kick`（`Commands/KickCommand.cs:12-52`，`Game1.server.kick`）、`!ban`（`BanCommand.cs:17-51`，`Game1.server.ban`）、`!unban`（`UnbanCommand.cs:12`）、`!listbans`（`ListBansCommand.cs:12`）；这些是 **chat command，不是 console command**（`ModEntry.cs:328-357` 的 `RegisterChatCommands`，`RegisterCommand(...)`），无法经 FIFO/SMAPI 控制台触发。**必须走 exec**：① 作为某玩家在游戏内打字（不可行）；② 改存档/写入 ban 列表文件（需逆向格式）；③ 用 `POST /test/console`（生产 404）。**另注**：`/test/console` 也只能调 console 命令，踢人封禁连这条都不通 |
| 4 | **创建备份 / 列出备份 / 恢复备份** | ❌ **无，需绕行** | 仓库里 **REST 层完全没有 backup 路由**。唯一的备份实现是 `BackupScheduler`：在 `GameLoop.Saved` / `SaveCreated` 时调 `BackupService.CreateBackupForCurrentDaySync()`（`Services/Backup/BackupScheduler.cs:24-47`），而该服务**向外部 HTTP 端点 `POST /backup` 发请求**（`BackupService.cs:49`）——即备份由**镜像外的另一个服务**（未在本快照的 `docker/`、`mod/` 中出现）负责，仓内无对应实现【一手：调用点存在；未证实：外部服务归属】。`BackupScheduler` 也**没有被任何 DI 注册/实例化**（全仓检索 `Services.Backup` / `AddHttpClient` 无命中）。**实际能力**：SMAPI 自带 `SaveBackup` mods 每日打 zip 到 `/data/game/save-backups`（`docker/smapi/build-installer.sh:38,73`；`docs/features/backup.md:7,12-31`）；恢复流程全是 `docker exec`/`docker compose` shell 步骤（`docs/features/backup.md:34-57`、`:114-139`、`:167-222`）。**结论**：备份三件事都得由平台侧用 exec/文件服务做；REST 一个端点都没有 |
| 5 | **读游戏内设置 / 改游戏内设置**（难度、雨天等） | ⚠️ **读有（窄），写无** | 读：`GET /settings`（`ApiService.cs:4185-4209`）只覆盖 `farmName`/`farmType`/`profitMargin`/`startingCabins`/`spawnMonstersAtNight`/`maxPlayers`/`cabinStrategy`/`separateWallets`/`existingCabinBehavior`/`allowCabinRelocation`。`farmType`/`profitMargin` 可视为「难度」；**「雨天/天气」既无读也只有内测端点能改**（生产路由无 weather 字段）。写：**没有任何 `PUT/PATCH /settings`**——`/reload` 只是「重读文件并重载世界」（`:5106-5110`），前提是平台已经用文件通道改好了 `server-settings.json`。**改设置必须走文件（bind mount `./.local-container/settings:/data/settings`，`docker-compose.yml:22`）** |
| 6 | **控制游戏内时间**（推进 / 暂停） | ⚠️ **推进有，暂停无** | 推进：`POST /time?value=`（`:4390-4455`，范围 600–2600，主动推送客户端）+ `POST /clock-speed?multiplier=`（`:4457`，可 0.5x/10x，加快或放慢时间流逝）。**暂停：无端点**。`isPaused` 只能读（`/status.isPaused`，`:2892`），写入口只有内部自动化 `AlwaysOn.SetPaused`（`AlwaysOn.cs:1202-1215`）与客户端行为；`gameTimeInterval` 被内存重置（`:4440`）但非「暂停」语义。**注意**：`AlwaysOn` 在无玩家时会自动暂停/恢复时钟（`AlwaysOn.cs:1098`、`:1202-1215`），所以「暂停」多半由自动化自行管理，平台不必强求 |
| 7 | **上传 / 删除模组（SMAPI `Mods` 目录）** | ❌ **无，需绕行** | 无任何文件类端点。模组目录 `/data/Mods`（`docker/modern/rootfs/opt/bin/start-game.sh:5`、`docker/rootfs/startapp.sh:8`），且**每启动都会 `rm -rf /data/Mods/smapi/` 再从 `/data/game/Mods/*` 重新拷贝**（`start-game.sh:164-168`、`startapp.sh:343-347`），所以往 `smapi/` 里放东西会被清掉；用户模组应放 `/data/Mods/extra`（`docs/features/mods.md:38`、`docs/admins/operations/upgrading.md:25`）。装/删后需 `docker compose down && up -d`（`mods.md:48-53`）。**必须走 exec/文件服务** |
| 8 | **优雅关服 / 重启** | ❌ **无，需绕行** | 无 stop/quit/restart/exit 端点。`/reload` 是**进程内重载世界**，不是关服（`:5106-5110`、`GameManagerService.cs:136,183` 的 `Game1.ExitToTitle`）。真正的退出只有错误路径的 `Environment.Exit(1)`（`ModEntry.cs:123,288`；`GameManagerService.cs:446`（网络不可达 2 分钟））。**优雅关服必须走容器控制**：`docker compose restart` / `docker compose down`（`docs/admins/operations/commands.md:250-257`），冒烟做法是先 `POST /time` 推到深夜触发日存，或先 `/test/force_save`（生产不可用）。**SMAPI 侧无「存档后退出」控制台命令**（仓内注册的 console 命令只有 `info`/`saves`/`cabins`/`settings`/`rendering`/`farmhand`/`invitecode`/`host-auto`/`host-visibility`，见 `ServerCommand.cs:79`、`SavesCommand.cs:59`、`AlwaysOn.cs:82-91`、`InviteCodeCommand.cs:42`） |
| 9 | **发送游戏内聊天 / 广播** | ✅ **有端点（WebSocket）** | `POST /...` 无 HTTP 端点，但 WebSocket `/ws` 的 `chat_send` 即可广播（`ApiService.cs:2674-2693` → `ChatCommands.cs:65-84` → `SendPublicMessage`）；收到玩家聊天经 `/ws` 的 `chat` 事件回流（`:2429-2445`、`ChatCommands.cs:158-164`）。**限制**：消息被强加 `(Web) ` 前缀、作者名 32 字符、正文 450 字符、控制字符被剔（`ChatCommands.cs:67-81,89-114`）；不支持只发给某玩家 |
| 10 | **触发存档（save now）** | ❌ **无（生产），需绕行** | 生产路由无 save 端点。`POST /test/force_save` 能「不日切同步持久化」（`TestEndpoints.cs:2217-2258`，内部走 `SaveNow.TrySave`），但生产 404。**必须走绕行**：① 等自然日切/自动保存；② 通过 `POST /time?value=2600` 之类推到 2:00 AM 让自动化走睡眠存档（隐含副作用大）；③ exec 写入控制台——但仓内**没有**自注册的 `save` 命令（SMAPI 内建控制台命令只有 `help`/`harmony_summary`/`reload_i18n`，来自 `LogManager`；`save` 属原版调试命令，需 `parseDebugInput`，而 `DeveloperMode: true` 已开（`docker/modern/rootfs/data/smapi-config.json`、`docker/rootfs/data/smapi-config.json`），`Program.enableCheats = true` 也已置位（`ChatCommands.cs:44`），故 `save` 应可在 SMAPI 控制台生效——【推断】，建议实测）。**最稳妥：走 `/test/force_save` 的等价物由平台自建 mod，或接受「不主动存档」** |
| 11 | **节日 / 事件卡住时的人工介入入口** | ❌ **无，需绕行（且是 CLI 唯一不可替代处）** | `!event` 是**管理员聊天命令**：`AlwaysOnFestivals.cs:83-88` `RegisterCommand("event", "Starts the current festival's event.", StartEventCommand, requiresAdmin: true)`——不在 SMAPI 控制台命令表里，**FIFO/tmux 也调不到**，只能由游戏内某位 admin 玩家在聊天里打 `!event`。REST 侧只有**观测**：`GET /diagnostics/state` 给 `activeClickableMenu`/`netReady`（`:2920`）可用于判断卡死；`/test/festival_state` 给 `festivalStartReady/Required` 但**生产不可达**。**这是整个「REST vs CLI」对比里最关键的反例**：CLI 也没有这个能力，需要「让某个 admin 玩家发一条聊天命令」的替代路径（例如：用 `/roles/admin` 提权一个受控账号 → 用 WS `chat_send`？**不行**，`chat_send` 走的是 `SendPublicMessage` 广播文本，**不经过 ChatWatcher 的命令解析**（`ChatCommands.cs:149-211` 的入口是 `ChatWatcher` 的 Harmony 补丁 `ChatBox.receiveChatMessage`，见 `:48-54`），所以外部发不了 `!event`）→ **只能靠 VNC/游戏内操作或自建 mod 补端点** |

**小计**：✅ 有端点 3 项（1、9，以及 6 的推进部分）；⚠️ 部分 2 项（2、5、6 合并计为部分覆盖）；❌ 缺少 6 项（3、4、7、8、10、11）。

---

## 3. 鉴权细节

| 项目 | 事实 | 锚点 |
|---|---|---|
| Header 名 | `Authorization`（**不是** `X-API-Key`；`Env.cs:111` 的注释写 `X-API-Key` 是**过时注释**，实际代码读 `Authorization`） | `ApiService.cs:1931`；对照 `Env.cs:109-116` |
| 格式 | `Bearer <API_KEY>`，前缀大小写不敏感，token 去首尾空格后**字符串全等**比较（非常量时间比较） | `ApiService.cs:1938-1944` |
| 开关 | `API_KEY` 为空（未设/空串）→ `_authEnabled = false` → **所有端点全部放开**，含写端点 | `:1175`、`:1926-1929` |
| 未授权响应 | `401` + `WWW-Authenticate: Bearer` + `{"error":"Unauthorized. Provide a valid Authorization header: Bearer <api-key>"}` | `:1950-1958` |
| 公开端点 | `GET /status`、`GET /health`、`GET /docs`、`GET /swagger/v1/swagger.json`；由反射从 `[ApiEndpoint(..., Public = true)]` 生成并**排除** `/test/*` | `:1177-1188`、`:2811`、`:3474`、`:5290`、`:5299` |
| 公开端点鉴权语义 | 判定键是 `(method, path)`，`/status` 公开但 `GET /wait/status` **不公开** | `:2190` |
| **`API_ENABLED=false` 行为** | `ApiService.Entry()` 直接 `return`，**不注册任何事件、不监听端口**（`:1217-1224`）。模块侧 `Env.ApiEnabled` 默认 `true`（`Env.cs:76`）。容器侧：`startapp.sh` 的 phase responder 也跳过（`docker/rootfs/startapp.sh:144-146`），即**启动期间连 `/status` 的 503 占位都没有** → 平台探测会得到「连接被拒」。**注意**：镜像启动脚本会拒绝在无 `API_KEY` 且 `ALLOW_INSECURE_SETUP!=true` 时启动（`docker/rootfs/startapp.sh:32-54`、`docker/modern/rootfs/opt/bin/start-game.sh:33-55`），**但这条 gate 只在 `API_ENABLED=true` 时评估**——即「关掉 API」= 必须同时接受无 key 的 VNC/API 暴露风险为零？实际上这是推荐的安全组合：`API_ENABLED=false` + `ALLOW_INSECURE_SETUP` 无论 | `startapp.sh:32`、`:46` |
| 只读 key 概念 | **没有**。单一 `API_KEY`，同一个 key 既能读也能 `POST /newgame`、`DELETE /farmhands` | 全仓无 `READ_ONLY`/`readonly`/`scope`/`role` 相关的 key 概念 |
| WS 认证 | 独立于 HTTP header：连接后 10s 内 `{"type":"auth","payload":{"token":"<API_KEY>"}}`；`API_KEY` 空则自动通过 | `:2510-2606`、`:2461-2470` |
| 无 key 启动的前置 | 镜像要求 `ALLOW_INSECURE_SETUP=true`，否则 `exit 1` | `docs/admins/configuration/environment.md:185-187` |
| 侧信道 | 每个响应带 `X-Snapshot-Age-Ms`（读接口数据陈旧度）、回显 `X-Request-Id` | `ApiService.cs:2118-2167` |

---

## 4. 「自动备份 / 定时备份」的配置面

| 层 | 现状 | 锚点 |
|---|---|---|
| REST | **无**（无 backup 路由，§2 #4） | §1.1 穷举 |
| 环境变量 | **无** `BACKUP_*` 变量。`Env.cs` 全量环境变量里没有任何备份相关项 | `mod/JunimoServer/Env.cs:15-116`；`.env.example` 无备份键 |
| `server-settings.json` | **无**备份键（该文件只管游戏/服务器/小屋/钱包等） | `docs/admins/configuration/server-settings.md` |
| 机制 A：SMAPI `SaveBackup` mod | **每日一次**，zip 到 `/data/game/save-backups`，命名为 `{date} - SMAPI {ver} with Stardew Valley {ver}.zip`；**频率/保留策略只能改 SMAPI mod 自己的 `config.json`（容器内文件）** | `docs/features/backup.md:7,12-31`；打包进镜像 `docker/smapi/build-installer.sh:38,73` |
| 机制 B：仓库自带 `BackupScheduler`/`BackupService` | 每次 `Saved`/`SaveCreated` 触发，向**外部** `POST /backup` 发 `{date:{day,season,year}}`；**没有 DI 注册、没有外部服务实现、也没有配置项** | `BackupScheduler.cs:24-47`、`BackupService.cs:33-58` |
| 机制 C：`_old` 副本 | 游戏自动保留上一份存档，**不可配置**，且不在 SMAPI zip 里 | `docs/features/backup.md:59-63` |
| 机制 D：平台侧定时 | 文档建议用宿主 cron/Task Scheduler 跑 `docker run ... tar` 或 `docker compose` 脚本 | `docs/features/backup.md:167-249` |

**结论**：**没有任何经 REST 或环境变量的「自动/定时备份」配置面**。若要可控的定时备份，只能 ① 平台侧自己调度（推荐，且天然不受容器内文件影响），或 ② 进容器改 SMAPI `Save Backup` 的 `config.json`（属于「容器内 settings」路线，脆弱）。

---

## 5. API 稳定性

| 维度 | 事实 | 锚点 |
|---|---|---|
| URL 版本前缀 | **没有**。所有业务路由是根路径（`/status`、`/players`、`/time`…），**无 `/api/v1`**。唯一的 `v1` 出现在 **OpenAPI 文档路径** `/swagger/v1/swagger.json` 与 spec 的 `version: "v1"` 字段——那是 Swagger 规范版本，不是 URL 版本化 | `ApiService.cs:2210-2334`、`:5290`、`:1984-1995` |
| 版本探测 | `/status.serverVersion` 回 mod 版本（当前 `1.4.1`），`/status.gameVersion` 回游戏版本（`1.6.15`） | `:2822-2823`、`:2878-2879`；manifest `Version: 1.4.1` |
| 契约文档 | 有自动生成的 OpenAPI（可在 `/docs` 里浏览），且 spec 生成与路由共用同一 `IsTestPath` 门禁，防止「文档说有、实际 404」的漂移 | `:1984-1995`、`TestEndpoints.cs:30-36` |
| 响应模型演进 | 明确做过「不破坏 wire 形状」的取舍：`PlayerFirstSeenAtUtc`/`FarmhandChangeTracks` **故意不上 wire**，只为不改 `/players`、`/farmhands` 的形状 | `:1125-1131`、`:1133-1140` |
| 加性演进 | `/status` 持续加字段（invite code 系列 `galaxyLobbyState`/`steamSessionState`/`authReadiness`/`connectionStatusCode`、`dayTransitionComplete`、`farmTypeKey`、`sequence`）——都是**可选新字段**，未改已有字段类型 | `:43-141`、`:2820-2896` |
| 破坏性改动风险 | 【推断，git 历史不可得】本地快照是**单 commit 浅克隆**（`git log` 只有 `4e4e4eb`，无父提交、无 tag），**无法从 git 历史判定**。仓内 `CHANGELOG.md` 停在 `1.5.x` 之前的 `1.4.1`（2026-01）且只写 CI/steam 相关，**未记录任何 API 破坏性改动**。发布流程用 Conventional Commits + release-please，`feat!:`/`BREAKING CHANGE:` 会 bump 到 major 并在 `### ⚠️ Breaking changes` 里高亮（`docs/developers/contributing/ci-cd.md:34,478`）——**说明项目有「把破坏性改动集中到 major」的纪律** |
| 结构风险（真正的隐患） | 路由是**手写 `switch` 字符串匹配**，不是 ASP.NET 路由表；`[ApiEndpoint]` 属性只用于 OpenAPI 生成与公开集合反射，**不参与派发**。新增端点若忘了在两个 switch 里都加分支，就出现「spec 有、路由没有」的漂移（当前两者对齐，但靠人工纪律） | `:2210-2339`、`:1177-1188`、`OpenApiGenerator.Generate` `:1984-1995` |
| 不稳定性来源（外部） | `/test/*` 31 条全在生产 404，但 spec 的包含条件绑在 `Env.IsTest`，**升级时这批端点可以随意改名/删除而不算破坏性变更**；若平台曾用 `SDVD_ENV=test` 跑生产，将失去版本保证 | `:2186-2207`、`Env.cs:15-20` |

**判定**：URL 层**无版本化**，但（a）有 OpenAPI 契约、（b）有「additive-only」的自觉纪律、（c）有 breaking→major 的发布纪律；**风险等级：中低**。平台侧应在启动时拉 `/swagger/v1/swagger.json` 做**契约快照对比**，把字段增减当告警。

---

## 6. 「必须走 CLI / exec 的残留场景」清单

先把三类**能力面**区分清楚，否则「要不要 CLI」会被误判：

| 能力面 | 触发方式 | 能否经 REST | 能否经 FIFO 直写 | 能否经 tmux |
|---|---|---|---|---|
| SMAPI **控制台命令**（`info`/`saves`/`cabins`/`settings`/`rendering`/`farmhand`/`invitecode`/`host-auto`/`host-visibility`，以及 SMAPI 内建/原版调试命令如 `save`、`world_setday`） | `Console.ReadLine()` → `RawCommandQueue` | ❌（`/test/console` 生产 404） | ✅ | ✅ |
| **游戏内聊天命令**（`!kick`/`!ban`/`!unban`/`!event`/`!cabin`/`!migrate`/`!stackspot`/`!changewallet`/`!joja`/`!admin`/`!lobby`/`!login`…） | 游戏内 `ChatBox` → Harmony 补丁 `ChatWatcher` | ❌（`WS chat_send` 走 `SendPublicMessage`，**不经过命令解析**） | ❌ | ❌ |
| **容器/文件操作**（备份、mod 目录、环境变量、重启） | shell | ❌ | ❌ | ❌ |

### 6.1 必须走 **exec / 文件通道**（CLI 也做不到）

1. **创建 / 列出 / 恢复备份** —— 无 REST、无控制台命令；恢复需在容器停止状态下换 `Saves/` 目录（`docs/features/backup.md:34-57,114-139`）。
2. **上传 / 删除 SMAPI 模组** —— 无 REST；要写 `/data/Mods/extra` 并 `down/up`（`docs/features/mods.md:38,48-53`）。
3. **改游戏内设置**（难度/雨天等）—— 只能改 bind mount 上的 `server-settings.json`，再 `POST /reload` 生效（`ApiService.cs:5106-5110`）。
4. **优雅关服 / 重启** —— 只有 `docker compose restart|down|up`（`docs/admins/operations/commands.md:250-257`）。
5. **环境变量类配置**（`API_KEY`/`API_PORT`/`SERVER_TPS`/`SERVER_FPS`/`ALLOW_INSECURE_SETUP`…）—— 改 `.env` 后重建容器（`docs/admins/configuration/environment.md`）。
6. **读「存档目录名」/读 SMAPI 日志**（`SMAPI-latest.txt`、`/tmp/server-output.log`）—— 无 REST 字段；需文件或日志流（`ApiService.cs` 无 log 端点）。
7. **定时/自动备份策略** —— 无配置面（§4），只能平台侧调度或改容器内 SMAPI mod 配置。

### 6.2 必须走 **cli/tmux（或 FIFO 直写）**——但仅当需要控制台命令时

8. **`saves import` / `saves reload --force` / `saves info` / `cabins migrate …` / `settings newgame --confirm` / `farmhand release|rebind`** —— 这些是**只有控制台命令**的能力（`SavesCommand.cs:25-47,59`、`SettingsCommand.cs:22-46`、`FarmhandCommand.cs`（`consoleReg=1`）、`CabinsConsoleCommand.cs`（`consoleReg=1`））。注意：`/reload` 覆盖了 `saves reload` 的一部分（0 客户端时），`/newgame` 覆盖了 `settings newgame`，但 `saves import`、`cabins migrate`、`farmhand release/rebind` **无 REST 等价物**。
9. **任意原版调试命令**（`save`、`world_setday`、`money`、`wm …`）：`DeveloperMode` 与 `enableCheats` 都已开（`docker/modern/rootfs/data/smapi-config.json`、`ChatCommands.cs:44`），可经控制台生效【推断，建议实测 `save`】。
   - **注意**：FIFO 直写（`printf 'save\n' >> /tmp/junimo/smapi-input`）与 tmux 是**等价**的传输手段，后者不是必需的（`docker/modern/rootfs/opt/bin/start-game.sh:199-214`、`:199`；`server-command-loop` 的 `send_to_server()` 就是往同一 FIFO 追加）。

### 6.3 **任何通道都做不到**（REST / FIFO / tmux 全部无解，需自建 mod 或 VNC）

10. **踢人 / 封禁 / 解封** —— 只有游戏内聊天命令 `!kick`/`!ban`/`!unban`（§2 #3）。**这是最硬的一块**：平台若要用，要么 ① 由玩家在游戏内打字（不可自动化），要么 ② 自建一个薄 mod 暴露 `POST /admin/kick|ban`（实现就 3 行 `Game1.server.kick/ban` + `RoleService` 检查，可直接抄 `KickCommand.cs`/`BanCommand.cs` 的函数体），要么 ③ 改存档写入 ban 列表【未证实格式】。
11. **触发 `!event`（节日/事件卡死人工介入）** —— 同样是聊天命令（`AlwaysOnFestivals.cs:83-88`）。**FIFO/tmux 也调不到**。要么自建 mod 端点，要么人肉进 VNC/游戏内。
12. **`!cabin` / `!migrate place` / `!stackspot place`（需玩家自身坐标）** —— 语义依赖「某玩家的当前位置」，无 REST 等价物。

### 6.4 结论式判断

- **「CLI/tmux 是否会成为必须依赖」→ 不会成为唯一依赖，但不能删。** 控制台命令这一类可以被「exec 直写 FIFO」代替（tmux 非必需），而 REST 已覆盖最高频的读与大部分写。
- **「REST 是否足以完全替代 CLI/tmux」→ 不足以。** 三处硬空洞：**踢人/封禁**、**节日/事件介入（`!event`）**、**备份的创建与恢复**；再加上 mod 管理、改设置、关服重启、强制存档四类运维动作，都只能走 exec/文件。
- **推荐通道分工**（供插件选型参考，【推断】）：
  1. **REST + WS 为主**：状态/玩家/时间/时钟/渲染/聊天/`/reload`/`/newgame`/角色授权/删分槽/`/diagnostics/state`（判断卡死）。
  2. **exec + 文件服务为辅**：备份三件事、mod 上传删除、改 `server-settings.json`、关服重启、读日志。
  3. **exec 直写 FIFO（不用 tmux）**：`saves import`、`cabins migrate`、`farmhand release/rebind`、以及 `save` 等原版调试命令。
  4. **自建薄 mod 补 3 个端点**：`POST /admin/kick`、`POST /admin/ban`（+`unban`）、`POST /admin/event`、`POST /save`——每个 5–30 行，直接复用现成聊天命令的实现体，可一次性把「必须人肉」的场景归零。

---

## 附录 A：核验清单

| # | 结论 | 一手锚点 |
|---|---|---|
| 1 | 生产路由共 26 条（25 HTTP + 1 WS），全部在单一 `switch` 中分派 | `ApiService.cs:2109-2339` |
| 2 | 公开端点 = `/status`、`/health`、`/docs`、`/swagger/v1/swagger.json` | `ApiService.cs:1177-1188`、`:2811`、`:3474`、`:5290`、`:5299` |
| 3 | 鉴权是 `Authorization: Bearer`，非常量时间全等比较；`API_KEY` 空则全放开 | `:1924-1945`、`:1175` |
| 4 | `Env.cs` 里 `X-API-Key` 的注释是过时错误注释 | `Env.cs:109-116` vs `ApiService.cs:1931` |
| 5 | `API_ENABLED=false` → 模块不监听、容器 phase responder 也不起 | `ApiService.cs:1219-1223`、`docker/rootfs/startapp.sh:144-146` |
| 6 | 无任何 backup 路由；备份靠 SMAPI `SaveBackup` + exec 脚本 | `docs/features/backup.md:7,12-57,167-222` |
| 7 | `BackupService` 向外部 `POST /backup` 请求，且未被 DI 注册 | `BackupService.cs:49`、`BackupScheduler.cs:24-47` |
| 8 | `/test/*` 31 条生产不可达（`Env.IsTest` ← `SDVD_ENV`） | `TestEndpoints.cs:35-36`、`ApiService.cs:2198-2207`、`Env.cs:15-20` |
| 9 | `/test/console` 的注释承认「saves reload 只在控制台命令里，无 HTTP 端点可达」 | `TestEndpoints.cs:1900-1901` |
| 10 | `/test/force_save` 能同步存档但生产 404 | `TestEndpoints.cs:2217-2258` |
| 11 | 踢/封/解封/`!event` 均为聊天命令，且外部 `chat_send` 不经过命令解析 | `KickCommand.cs:12-52`、`BanCommand.cs:17-51`、`AlwaysOnFestivals.cs:83-88`、`ChatCommands.cs:48-59,149-211,2674-2693` |
| 12 | `/players` 不含首见时间（刻意不上 wire） | `ApiService.cs:1125-1131` |
| 13 | 无 URL 版本前缀；`v1` 仅在 Swagger 路径/spec 版本 | `ApiService.cs:2210-2334`、`:5290`、`:1984-1995` |
| 14 | git 历史不可得（单 commit 浅克隆），稳定性只能从契约纪律推断 | `git log --oneline` → 仅 `4e4e4eb` |
| 15 | 模组目录 `/data/Mods`，`Mods/smapi/` 每次启动被重建，用户模组放 `/data/Mods/extra` | `start-game.sh:5,164-168`、`startapp.sh:343-347`、`docs/features/mods.md:38` |
| 16 | 关服/重启只有容器层手段 | `docs/admins/operations/commands.md:250-257` |
| 17 | 无 key 且 `API_ENABLED=true` 时镜像拒绝启动 | `docker/rootfs/startapp.sh:32-54` |
| 18 | REST 写的「时间」会主动 push 到客户端 | `ApiService.cs:4437-4446` |

## 附录 B：未证实 / 建议补测

1. **`git 历史`与「最近破坏性改动」**：本地快照为单 commit 浅克隆，无法回答「最近有无破坏性改动」。建议在完整克隆上跑 `git log -p -- mod/JunimoServer/Services/Api/` 并对照 release-please 的 major bump 记录。
2. **`save` 等原版调试命令能否经 FIFO/SMAPI 控制台生效**：`DeveloperMode: true` + `enableCheats = true` 已在位，理论上可以，但仓内没有自测证明；建议实测 `printf 'save\n' >> /tmp/junimo/smapi-input` 后看日志/存档 mtime。
3. **`BackupService` 的外部 `POST /backup` 服务是谁**：本快照 `docker/`、`tools/` 内无实现；可能是历史遗留（组件已移除，调度器也没注册）。需确认是否为死代码。
4. **`/diagnostics/state` 在生产的稳定性**：它是生产路由（不属 `/test/*`），但注释自称「test harness」用途、逐字段 try/catch 反射读 `Game1`；长期轮询对游戏线程的开销未实测。
5. **踢人后玩家能否立即重连 / ban 持久化位置**：`Game1.server.ban(id)` 的持久化落盘位置与格式仓内无文档，需实测。
6. **`/reload` 的开销与在线约束**：要求 0 客户端在线（`:5143-5149`），平台侧何时触发需产品决策；120s 阻塞等待对平台 HTTP 超时设置的影响需实测。
