# stardew-platform-bridge

给 **JunimoServer** 托管的星露谷专用服务器补一组上游缺失的 HTTP 端点
（踢人 / 封禁 / 解封 / 事件 / 存档 / 备份）。

这是一个**独立 SMAPI 模组**，与 JunimoServer 并列安装在同一个 `Mods` 目录下：

- **不 fork、不修改、不引用 `JunimoServer.dll`**（哪怕只做 `ProjectReference` 也会把它的
  `ModService` 扫描、Harmony patch、DI 容器一起拖进来，等于把两个模组焊死）。
- 需要复用上游逻辑的地方，**照抄它的调用序列**（`Game1.server.kick`、`Game1.bannedUsers`、
  `Multiplayer.saveFarmhands()` + `SaveGame.getSaveEnumerator()`、
  `Event.answerDialogueQuestion(host, "yes")`），每处都在 `GameActions.cs` 里用
  `[UPSTREAM]` 标注了出处（`文件:行号`）。
- 上游的唯一 ID 是 `JunimoHost.Server`，本模组是 `GamePlatform.StardewBridge`，两者互不冲突，
  SMAPI 会在日志里分别加载。

---

## 1. 端点

监听 **`http://127.0.0.1:8081/`**（仅回环；JunimoServer 自己的 API 默认占 8080，不要重号）。

鉴权：**每个** 请求都要带 `Authorization: Bearer <API_KEY>`，`API_KEY` 来自环境变量。
**`API_KEY` 为空时模组拒绝监听**（只在日志里打 Error），不会退化成"无鉴权的 kick/ban API"。

所有成功响应都是 `200 {"success":true, ...}`；所有失败响应都是
`{"success":false,"message":"...","code":"..."}` + 合适的状态码（`code` 在部分路径省略）。

| 方法 | 路径 | 请求体 | 成功字段 |
|---|---|---|---|
| POST | `/platform/kick` | `{"playerName":"..."}` | `kicked` |
| POST | `/platform/ban` | `{"playerName":"..."}` | `banned` |
| POST | `/platform/unban` | `{"playerName":"..."}` | `unbanned` |
| POST | `/platform/event` | `{"eventName":"..."}`（可空） | `state` = `triggered` \| `already-running`、`message` |
| POST | `/platform/save` | `{"force":false}`（可空） | `saved:true` |
| POST | `/platform/backup` | 无 | `fileName`、`serverDirectory`、`playerDirectory` |
| GET  | `/platform/backup` | 无 | `count`、`backups[]{fileName,sizeBytes,modifiedUtc}` |
| POST | `/platform/backup/restore` | `{"fileName":"...","force":false}` | `restored` |
| GET  | `/platform/health` | 无 | `worldLoaded`、`snapshotUtc`（额外加的存活探针，不碰游戏线程） |

`playerName` 接受三种写法：农夫显示名、SMAPI 用户名、数字 UMI（用户 ID）。请求体为空也是合法的。

### 状态码约定

| 码 | 含义 |
|---|---|
| 200 | 成功 |
| 400 | 参数缺失 / JSON 非法 / `fileName` 不是裸 zip 名 |
| 401 | 缺少或错误的 Bearer |
| 404 | 玩家 / 封禁记录 / 备份文件不存在；路径未知 |
| 405 | 路径存在但方法不对 |
| 409 | 状态不允许：无存档、目标是主机、非节日事件、有其他玩家在线时存档/恢复 |
| 413 | 请求体过大（>64 KiB） |
| 499 | 客户端取消 |
| 500 | 内部错误（游戏线程内抛异常） |
| 501 | **反射未命中**：目标成员在当前游戏版本上的形态与预期不符（见第 5 节） |
| 503 | 游戏线程繁忙（日切换 / 存档中），可重试 |

### 示例

```powershell
# Windows PowerShell
$env:API_KEY = "<与服务器进程相同的 key>"
$h = @{ Authorization = "Bearer $env:API_KEY" }
$base = "http://127.0.0.1:8081"

Invoke-RestMethod -Method Post "$base/platform/kick"  -Headers $h -ContentType 'application/json' -Body '{"playerName":"Alice"}'
Invoke-RestMethod -Method Post "$base/platform/ban"   -Headers $h -ContentType 'application/json' -Body '{"playerName":"Alice"}'
Invoke-RestMethod -Method Post "$base/platform/unban" -Headers $h -ContentType 'application/json' -Body '{"playerName":"Alice"}'
Invoke-RestMethod -Method Post "$base/platform/event" -Headers $h -ContentType 'application/json' -Body '{"eventName":"Town"}'
Invoke-RestMethod -Method Post "$base/platform/save"  -Headers $h -ContentType 'application/json' -Body '{}'
Invoke-RestMethod -Method Post "$base/platform/backup" -Headers $h
Invoke-RestMethod -Method Get  "$base/platform/backup" -Headers $h
Invoke-RestMethod -Method Post "$base/platform/backup/restore" -Headers $h -ContentType 'application/json' -Body '{"fileName":"bridge-backup-20261022-021000-Junimo_430843225.zip","force":true}'
```

```bash
# 容器内（bash / curl）
curl -s -X POST http://127.0.0.1:8081/platform/save \
  -H "Authorization: Bearer $API_KEY" -H 'Content-Type: application/json' -d '{}'
```

---

## 2. 环境变量

| 变量 | 必需 | 说明 |
|---|---|---|
| `API_KEY` | **是** | Bearer 令牌。为空 → 模组拒绝启动监听。**日志里从不打印其值**（只打印长度）。 |
| `BRIDGE_LISTEN_PREFIX` | 否 | 覆盖监听前缀，默认 `http://127.0.0.1:8081/`。**只接受回环地址**（`127.0.0.1` / `localhost` / `[::1]`），其他值会被拒绝启动——这个变量存在的意义就是防止误配成 `http://+:8081/`。 |
| `BRIDGE_BACKUP_DIR` | 否 | 备份输出目录（绝对路径）。**容器部署强烈建议设置**，例如 `/data/Stardew/save-backups`（游戏目录在持久卷上，见第 4 节）。默认回退到 `<游戏目录>/save-backups`。 |

---

## 3. 构建

本机没有 .NET SDK，**这条命令没有在本机验证过**；下面是按上游 `Dockerfile` 的实际构建方式写的。

```powershell
# GAME_PATH 指向星露谷安装目录（含 Stardew Valley.dll / StardewModdingAPI.dll / smapi-internal/）
dotnet build .\stardew-platform-bridge.csproj -c Release /p:GamePath="D:\Steam\steamapps\common\Stardew Valley"
```

- `Pathoschild.Stardew.ModBuildConfig` 4.4.0 负责解析 `GamePath`、引用 SMAPI、并在
  `EnableModDeploy=true` 时把产物拷进 `$(GamePath)\Mods\stardew-platform-bridge\`。
- 同一文件里另外**显式**引用了 `Stardew Valley.dll` / `StardewModdingAPI.dll` /
  `smapi-internal\0Harmony.dll` / `xTile.dll` / `MonoGame.Framework.dll`，全部
  `<Private>false</Private>`。这样做与上游 `JunimoServer.csproj` 的写法一致（上游也是在
  ModBuildConfig 之外显式列游戏程序集），目的是让编译时看到的游戏程序集版本
  **就是服务器镜像里那一份**，而不是 ModBuildConfig 自己挑的版本。
- 目标框架 `net6.0`：星露谷 1.6.15 / SMAPI 4.5.x 运行在 net6 上（见上游
  `docker/smapi/build-installer.sh`，它显式关了 `CheckEolTargetFramework`）。**不要随手升 net8。**
- 不产生 NuGet 运行时依赖：HTTP 是 BCL 的 `HttpListener`，JSON 是 `System.Text.Json`，
  压缩是 `System.IO.Compression`。所以 Mods 目录里只需要
  `stardew-platform-bridge.dll` + `manifest.json` 两个文件。

### 打包（不含编译，手工整理产物）

```powershell
New-Item -ItemType Directory -Force .\dist\stardew-platform-bridge | Out-Null
Copy-Item .\bin\Release\net6.0\stardew-platform-bridge.dll .\dist\stardew-platform-bridge\
Copy-Item .\manifest.json .\dist\stardew-platform-bridge\
```

---

## 4. 部署

### Docker（JunimoServer 官方镜像）

> ⚠️ **路径以实测镜像为准，不是以源码快照为准。** 下面的 `/data/Stardew` 是用
> `sdvd/server:latest` 实跑 `docker run --entrypoint cat /startapp.sh` 核对出来的，
> 与上游源码快照里写的 `/data/game` 不一致（见 `docs/adr/0002` 修订）。
>
> **把模组卷挂到 `/data/Mods` 是错的**：那是启动时被 `init_mods()` 先
> `rm -rf /data/Mods/smapi/` 再重建的暂存区，用户模组会每次重启被清掉。

上游启动脚本把 `GAME_DEST_DIR=/data/Stardew` 下的 `Mods/*` 拷进
`SMAPI_MODS_PATH=/data/Mods/smapi/` 这个暂存区。所以：

```yaml
# docker-compose.yml
services:
  server:
    environment:
      API_KEY: ${API_KEY}                       # 上游已用这个变量，本模组复用同一个
      BRIDGE_BACKUP_DIR: /data/Stardew/save-backups
    volumes:
      - sdv-game-data:/data/Stardew              # 必须落在持久卷上
      - ./bridge/dist/stardew-platform-bridge:/data/Stardew/Mods/stardew-platform-bridge:ro
```

启动后确认日志里出现：

```
[stardew-platform-bridge] Loaded. Endpoints will bind to http://127.0.0.1:8081/ ...
[stardew-platform-bridge] HTTP bridge listening on http://127.0.0.1:8081/
```

`/data/Stardew` 必须是持久卷（游戏本体 1.5 GB 装在这里，镜像里没有）。
**不要把模组放进 `/data/Mods`**，原因见上。

### 裸机 / Windows 主机

装到 `%APPDATA%\StardewValley\Mods\stardew-platform-bridge\`，然后：

```powershell
$env:API_KEY = "<强随机 key>"
.\StardewModdingAPI.exe      # 或在游戏目录下启动 SMAPI
```

**端口暴露**：只绑 `127.0.0.1`。远程访问请自行加隧道（SSH 本地转发 / platform 侧代理），
不要把 8081 直接映射到公网——这条 API 能封人、能覆盖存档。

---

## 5. 待实测项清单（必须在一台真实实例上逐条过）

代码在本机**未经编译、未经运行**（本机无 .NET SDK）。以下每一项都是"我无法在当前环境确认"的点，
按风险从高到低排列。每条都给了**如何判断失败**：模组的错误设计是"失败即返回带原因的 HTTP 错误"，
所以多数情况不需要翻日志。

### 5.1 未命中即 501 —— 反射路径（`[REFLECT]`）

| # | 位置 | 依赖的成员 | 失败表现 | 验证方法 |
|---|---|---|---|---|
| R1 | `GameActions.SaveOnGameThread` | `SaveGame.getSaveEnumerator()` | `POST /platform/save` → 501 `SaveGame.getSaveEnumerator not found by reflection`，或 501 `... did not return an enumerator` | 上游 `Util/SaveNow.cs:39` 在**同一程序集内**不加限定地调用它，所以它至少是可达的；但静态/实例、返回类型、是否重载未知。跑一次 `/platform/save`（空服务器）看 200 且 `Saves/<名>/` 的 mtime 变了。 |
| R2 | 同上 | `SaveGame` 的实例入口（仅当 R1 解析到实例方法时用） | 501 `... is an instance member and no SaveGame instance was reachable` | 若 R1 是静态方法，这条路径永远不会走到，可忽略。 |
| R3 | `GameActions.EventOnGameThread` | `Event.answerDialogueQuestion(NPC, string)` | `POST /platform/event` → 501 `Event.answerDialogueQuestion(host,"yes") could not be invoked` | 上游 `AlwaysOnFestivals.cs:425` 以两个实参调用它，形状可信；但 NPC 参数的具体类型/重载需要在节日当天验证。**必须在一个真实节日里测**（见 5.4 备注：`Game1.whereIsTodaysFest` 只有真实过夜才会被填）。 |
| R4 | 同上 | 私有字段 `Event.festivalHost` | 501 `could not read Event.festivalHost`，或 409 `this festival has no host NPC...` | 上游 `AlwaysOnFestivals.cs:332` 用 SMAPI 反射按同名字段读，形状可信。 |
| R5 | `GameActions.EventOnGameThread` | `Event.procession`（"已经开始"探测） | **不会报错**：探不到就当"未开始"，照常触发 | 这是有意的降级。若重复调用 `/platform/event` 会重复触发，说明该探测不成立，需要在真实节日上确认。 |
| R6 | `FindPlayerOnGameThread` | `Multiplayer.getUserName(long)`（用户名匹配） | **不报错**：退化到只按显示名/UMI 匹配 | 用"SMAPI 用户名（非显示名）"踢一次人，看是否 404。上游 `ModHelperExtensions.cs:32-35` 用的是这个方法。 |
| R7 | `SaveOnGameThread` | `Game1.multiplayer` 私有静态字段 | 501 `could not reach Game1.multiplayer` | 与上游 `ModHelperExtensions.cs:19` 完全相同的读法。 |

### 5.2 编译期符号（从未编译，`[DOC]`）

| # | 符号 | 依据 | 若编译失败怎么办 |
|---|---|---|---|
| C1 | `Constants.GamePath` / `Constants.SavesPath` / `Constants.SaveFolderName`（`StardewModdingAPI`） | 上游 `SavesCommand.cs:308,315`、`SaveNow` 注释直接使用 | 上游用了就是有；若类型不同（如 `SavesPath` 是属性），改访问方式即可，逻辑不变 |
| C2 | `Farmer.currentLocation?.NameOrUniqueName` | 上游 `ApiService.TestEndpoints.cs:921`、`ApiService.cs:1473` 附近 | 同上 |
| C3 | `@event.isFestival`、`Game1.whereIsTodaysFest`、`Game1.CurrentEvent` | 上游 `AlwaysOnFestivals.cs:251,273,362` | 上游用了就是有 |
| C4 | `Multiplayer.saveFarmhands()` | 上游 `SaveNow.cs:37` | 上游用了就是有 |
| C5 | `Game1.Multiplayer.isDisconnecting(Farmer)` | 上游 `OnlineFarmers.cs:31-38` | 上游用了就是有 |
| C6 | `Game1.server.kick(long)` / `Game1.server.ban(long)` | 上游 `KickCommand.cs:44`、`BanCommand.cs:49` | 上游用了就是有 |
| C7 | `Game1.bannedUsers`（`Dictionary<string,string>` 读写删） | 上游 `UnbanCommand.cs:30-45`、`ListBansCommand.cs:17-25` | 上游用了就是有 |
| C8 | `Game1.player.farmName?.Value` | 1.6 的 `NetString` 包装 | 只影响 `/platform/health` 之外的快照字段（当前未对外暴露 farmName），可删 |

### 5.3 运行时行为（不是编译问题，是语义问题）

| # | 事项 | 风险 | 建议 |
|---|---|---|---|
| B1 | **封禁是否持久化** | 上游自己的审计文档写明 `Game1.bannedUsers` 是运行时字典，重启可能丢（`.claude/plans/audit-security.md:135`）。本模组**不额外做持久化**。 | 如果平台要求封禁跨重启生效：每次开服后由 platform 重新下发 `POST /platform/ban`，或由 platform 自己存一份黑名单。 |
| B2 | **存档时的 farmhand 状态** | 上游 `SaveNow.cs:20-25` 明确写了：有其他玩家在线时 `saveFarmhands()` 会走 `ResetFarmhandState`，属于"可控测试流可用、运营态不安全"。因此本模组**默认拒绝**（409），必须 `{"force":true}` 才执行。 | 运营侧调用前先确认 `/platform/health` 或人数；空服务器最安全。 |
| B3 | **恢复存档必须停机** | 游戏进程持有当前存档，运行中覆盖必然损坏。本模组在世界已加载时返回 409，只有 `force:true` 才动，并在日志里用 `Warn` 明确说明"必须重启"。 | 标准流程：停容器 →（可选）手动跑 restore → 启动。`force:true` 只给"我能接受当前世界作废"的场景。 |
| B4 | **恢复前后的现场保护** | 现有存档会被复制到 `../Backups/<save>_<stamp>/`（**不在** `Saves/` 里，否则游戏会把它当成第二个存档）。 | 恢复错了就从这个目录拷回去。 |
| B5 | **备份目录落点** | 默认 `<游戏目录>/save-backups`。容器里如果 `/data/Stardew` 是镜像层或只读，备份会丢/失败。 | 一定设 `BRIDGE_BACKUP_DIR` 指到持久卷。 |
| B6 | **`POST /platform/event` 只覆盖"主持人对话式"主事件** | 上游 `!event` 的实现是 `_eventCommandUsed = true` 让**它自己的每秒 tick** 去调用 `answerDialogueQuestion(host,"yes")`。我们绕过了那个 tick 直接调用同一函数，因此**不会**做上游的公告（"The Egg Hunt will begin in …"）和倒计时。 | 如果需要公告，platform 自己发聊天，或接受"直接开始"。 |
| B7 | **无主机 NPC 的节日** | 幽灵节（Spirits Eve）/ 冬星宴（Feast of Winter Star）在上游是 `HasMainEvent = false`，本模组返回 409 并说明原因。 | 符合上游语义。 |
| B8 | **`/platform/event` 与上游 `AlwaysOn` 的竞态** | 如果上游的倒计时同时在跑，两边都会 `answerDialogueQuestion("yes")`。 | 只在"上游还没开始"时调用；我们用 `procession` 做了弱探测（R5）。 |
| B9 | **HttpListener 在 .NET 6/Linux 的竞态** | 上游专门给 dotnet/runtime#28658 打了 Harmony patch（`JunimoServer.Shared/HttpListenerFix.cs`），且是在**任何** `HttpListener.Start()` 之前装好。 | 本模组不重复打这个 patch（会与上游的 patch 冲突/重复），依赖上游已经打过。**但**如果 `API_ENABLED=false` 导致上游 `ApiService` 不启动，**patch 依然会被应用**（它在 `LoadServiceDependencies` 里、与 API 开关无关），所以安全。若某天上游把 patch 移走，本模组的 listener 在极端并发下可能出现 `ArgumentNullException`。 |
| B10 | **模组加载顺序** | 本模组不依赖上游的任何静态初始化，所以顺序无关。 | 无需固定顺序。 |
| B11 | **`ReturningToTitle` 后不自动重启** | 回到标题界面时 listener 关闭，再次开局不会重开。 | 平台侧表现为连接被拒，需要重启进程（与上游 `/reload` 语义一致：换世界就重启）。 |

### 5.4 一次完整的冒烟脚本（真实实例上跑）

```powershell
$base="http://127.0.0.1:8081"; $h=@{Authorization="Bearer $env:API_KEY"}

# 0) 鉴权
(Invoke-WebRequest "$base/platform/health").StatusCode            # 期望 401
(Invoke-WebRequest "$base/platform/health" -Headers $h).Content   # 期望 {"success":true,...}

# 1) 空服务器存档（最容易被反射问题挡住，先测它）
Invoke-RestMethod -Method Post "$base/platform/save" -Headers $h -ContentType 'application/json' -Body '{}'

# 2) 备份 / 列表
Invoke-RestMethod -Method Post "$base/platform/backup" -Headers $h
Invoke-RestMethod -Method Get  "$base/platform/backup" -Headers $h

# 3) 有人在线时存档应当被拒绝（除非 force）
Invoke-RestMethod -Method Post "$base/platform/save" -Headers $h -ContentType 'application/json' -Body '{}'
#   → 409，说明 B2 生效

# 4) 踢 / 封 / 解封（需要一个真实客户端连上）
Invoke-RestMethod -Method Post "$base/platform/kick"  -Headers $h -ContentType 'application/json' -Body '{"playerName":"<客户端名>"}'
Invoke-RestMethod -Method Post "$base/platform/ban"   -Headers $h -ContentType 'application/json' -Body '{"playerName":"<客户端名>"}'
Invoke-RestMethod -Method Post "$base/platform/unban" -Headers $h -ContentType 'application/json' -Body '{"playerName":"<客户端名>"}'
#   → 解封后看 !listbans（服务端聊天）应为空

# 5) 节日事件（必须真实过夜到节日当天，/test/set_date 不会填 whereIsTodaysFest）
Invoke-RestMethod -Method Post "$base/platform/event" -Headers $h -ContentType 'application/json' -Body '{}'
```

---

## 6. 与上游版本绑定关系

| 项 | 值 | 说明 |
|---|---|---|
| 上游仓库 | `stardew-valley-dedicated-server/server`（即 `svds`） | 本模组只读其源码作为"调用序列"参考 |
| 上游模组版本 | JunimoServer **1.4.1**（`mod/JunimoServer/JunimoServer.csproj` 的 `<Version>`） | 各 `[UPSTREAM]` 注里的行号是**这一版**的 |
| 上游 UniqueID | `JunimoHost.Server` | 本模组 `GamePlatform.StardewBridge`，无冲突 |
| SMAPI | **4.5.2**（`docker/Dockerfile` 的 `ARG SMAPI_VERSION=4.5.2`） | `manifest.json` 的 `MinimumApiVersion` 写 4.5.0 |
| 星露谷 | **1.6.15**（`docs/developers/architecture/game-engine-notes.md` 的 `decompiled/sdv-1.6.15-24356/`） | 反射路径全部针对 1.6.15 |
| 运行时 | **.NET 6**（`docker/smapi/build-installer.sh`） | `TargetFramework=net6.0` |
| ModBuildConfig | **4.4.0**（与上游 `JunimoServer.csproj` 相同） | 版本一致可避免游戏程序集解析漂移 |

**升级上游时要做的事**：`GameActions.cs` 里所有 `[UPSTREAM] file:line` 注记可能失效，需要重新
对照新版本确认下列调用没有变化（它们就是本模组的行为等价物）：

1. `Services/Commands/KickCommand.cs` → `Game1.server.kick(UniqueMultiplayerID)`
2. `Services/Commands/BanCommand.cs` → `Game1.server.ban(UniqueMultiplayerID)`
3. `Services/Commands/UnbanCommand.cs` → `Game1.bannedUsers` 的匹配/删除规则
4. `Services/AlwaysOnServer/AlwaysOnFestivals.cs:418-428` → `answerDialogueQuestion(host,"yes")`
5. `Util/SaveNow.cs:29-43` → 两段式保存
6. `Util/OnlineFarmers.cs` → "在线且非断线中"的判定

---

## 7. 文件结构

```
bridge/
├─ stardew-platform-bridge.csproj   构建（net6.0 + ModBuildConfig 4.4.0 + 显式游戏程序集引用）
├─ manifest.json                    SMAPI 清单，UniqueID = GamePlatform.StardewBridge
├─ ModEntry.cs                      入口：读 API_KEY、监听器生命周期、快照泵、Dispose
├─ GameThreadDispatcher.cs          把后台线程的写操作排到游戏主线程并等结果
├─ PlatformEndpoints.cs             路由、Bearer 鉴权、请求体、统一 JSON 错误
├─ GameActions.cs                   真正的游戏调用（含 [UPSTREAM]/[DOC]/[REFLECT] 标注）
└─ README.md                        本文
```

### 线程模型（为什么不在 HTTP 线程里直接调用游戏）

```
HTTP 线程 ──► PlatformEndpoints ──► GameActions ──► GameThreadDispatcher ──► UpdateTicked（游戏线程）
                    │                    │                     └─ 原子认领：超时的请求永远不会再改世界
                    │                    └─ 备份/恢复：纯文件 I/O，不占游戏线程
                    └─ 读：GET /platform/backup 直接读盘；其他读走 1Hz 快照
```

---

## 8. 安全说明

- **不记录 `API_KEY`**：启动日志只打印 key 的长度；401 日志只记录来源 IP 与路径，不记录被提交的令牌。
- **不记录敏感信息**：日志里出现的玩家标识形如 `Alice#123456789`（显示名 + 公开的 UMI），
  不包含 Steam ID / IP 之外的凭证。
- **常量时间比较**：Bearer 令牌先各自 SHA-256 再 `CryptographicOperations.FixedTimeEquals`，
  避免按长度/前缀泄露时序信息。
- **路径穿越防护**：`/platform/backup/restore` 只接受裸 `*.zip` 文件名，解析后再次校验
  必须落在备份目录内；zip 内必须且只能有 **一个** 顶层存档目录。
- **回环绑定**：监听前缀默认且仅允许 `127.0.0.1` / `localhost` / `[::1]`。
