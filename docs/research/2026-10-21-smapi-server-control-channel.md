# 星露谷物语无头服务器的控制通道：一手证据调研

> 调研日期：2026-10-21 ｜ 目的：为「把《星露谷物语》无头服务器接入 GamePlatform 插件」的控制通道选型收集一手证据
> 方法：浅克隆 SMAPI 与各候选 mod 仓库逐文件精读；官方 wiki 页面直接抓取；Steam 官方 API/协议文本直接抓取。
> 证据分级：**【一手】**＝源码/官方文档原文可核；**【推断】**＝基于一手事实的推理，未实测；**【未证实】**＝查不到可信一手来源。
> 文中所有 `文件:行号` 均相对于下列克隆快照（行号按该 commit 校准）。

| 仓库 | 快照 commit | 提交日期 |
| --- | --- | --- |
| `Pathoschild/SMAPI` | `e5b8bf3` | 2026-09-28 |
| `stardew-valley-dedicated-server/server`（JunimoServer） | `4e4e4eb` | 2026-09-26 |
| `anqinou-art/NagiBridge` | `a2f7e20` | 2026-09-20 |
| `Rethunk-Tech/mortar-smapi-bridge` | `5956886` | 2026-10-19 |
| `zunderscore/StardewWebApi` | `a4c1bae` | 2025-01-04 |
| `funny-snek/Always-On-Server-for-Multiplayer` | `d486401` | 2019-02-26 |
| `Novex/stardew-remote-control` | `1abd4ca` | 2020-04-25 |
| `huntercavazos/stardew-multiplayer-docker` | `b7e1c44` | 2026-07-20 |
| `flex420/stardew` | `f983ecc` | 2024-04-09 |

---

## 0. 结论摘要（8 行）

1. **我们参考的 `--server` 不是 SMAPI 的参数**：SMAPI 自身只认 5 个参数（`docs/technical/smapi.md:39-49`），其源码里没有任何 server 模式；`--server` 是游戏本体（1.6 专用服务器）的参数，被 launch 脚本原样透传给游戏二进制【一手】。
2. **控制台命令确实走标准 stdin**：SMAPI 起一个线程无限 `Console.ReadLine()`（`LogManager.cs:120-146`），能重定向到 FIFO 正常读命令，JunimoServer 生产镜像即 `tail -f <fifo> | StardewModdingAPI`（`start-game.sh:203-214`）【一手】。
3. **但 `docker exec -i` 给不了它 stdin**：容器顶层是 `script -q -f --return -c "tail -f FIFO | StardewModdingAPI"`，SMAPI 的 stdin 已被管道占用，`docker exec -i` 只能给「新起的进程」stdin。命令实际是**向该 FIFO 追加一行**，或走 tmux——与 plugin-dst 的 `tmux send-keys` 同构【一手（拓扑）+推断（exec 语义）】。
4. **现成 mod 级 HTTP 通道存在且成熟**：JunimoServer（369★，MIT，2026-10 活跃）的 mod 内置 `HttpListener` REST+WebSocket API（Bearer API key），带 **game-thread dispatcher**（`GameThreadDispatcher.cs`）——这是「mod 桥接」的现成参考实现，不必从零设计【一手】。
5. **通用桥接 mod 也可选**：mortar-smapi-bridge 用「mod 起 TCP + 反射塞 `SCore.RawCommandQueue`」实现任意控制台命令注入（AGPL-3.0，127.0.0.1+token）；NagiBridge 是 farmhand 侧的 100+ 端点大字典（要登录成玩家才有所有权）【一手】。
6. **「不启动 X server」没有社区结论支持**：JunimoServer 仍跑 Xvfb+Openbox，且明确写「headless Docker 无 GPU 没有 OpenGL，放弃 Wayland」；官方 wiki 也没有任何 headless 说明【一手（均为间接否证）/未证实（正面结论）】。
7. **存档契约很稳**：`~/.config/StardewValley/Saves/<Farm>_<id>/` 下必须同时有 `<Farm>_<id>` 与 `SaveGameInfo` 两个 XML（`$XDG_CONFIG_HOME` 可改根）【一手】，平台侧 InstanceFileService 可以完全覆盖「备份/上传/换存档」。
8. **许可上「自购」在 Steam 协议里找不到明确支持**：Steam 订阅协议只给「个人、非商业」许可，未对「常驻服务器托管」作任何明示授权；`steamcmd` 在协议中零次出现——puppy 的「需自购游戏」是社区惯例，不是 ToS 背书【一手（协议原文）/推断（合规解读）】。

---

## 1. SMAPI 的模式与控制台输入面

### 1.1 `--server` 的真实身份【一手】

- SMAPI 的 **installer** 只识别 `--install` / `--uninstall` / `--game-path` / `--no-prompt`；**SMAPI 本体**只识别 `--developer-mode(-off)` / `--no-terminal` / `--prefer-terminal-name` / `--use-current-shell` / `--mods-path`。原文明确写「SMAPI itself recognises five arguments」——**没有 `--server`**。
  - 来源：`Pathoschild/SMAPI/docs/technical/smapi.md:29-49`（仓库快照 `e5b8bf3`）。
- 源码侧交叉验证：`Program.Start()` 只解析 `--no-terminal`、`--mods-path`、`--developer-mode*`（`src/SMAPI/Program.cs:192-233`）；全仓库检索 `"server"` 在 C# 源码中只命中 SMAPI 自己的 Web 服务、mod 黑名单、`ServerIntroduction` 网络消息等，**没有任何 server 模式分支**。
  - 来源：`src/SMAPI/Program.cs:195-233`；`src/SMAPI/Constants.cs:136`；`src/SMAPI/Framework/Networking/MessageType.cs:21`。
- 结论：**`./StardewModdingAPI --server` 里的 `--server` 被 `unix-launcher.sh` 原样透传给游戏可执行文件**（launcher 只在自己的 `while` 中消费 `--skip-terminal|--use-current-shell|--prefer-terminal-name=`，其余 `*) shift;;`，最后 `exec $LAUNCH_FILE "$@"`）。
  - 来源：`src/SMAPI.Installer/assets/unix-launcher.sh:36-44`、`:100`、`:191-194`。

**【推断】** 若平台自己下载 SMAPI 安装包，安装后**根本不存在 `--server` 这个入口**——puppy 能用，是因为它把参数交给了游戏本体（SMAPI 只是被 launch 脚本带进去）。也就是说：puppy 分析文档 §4/§5.4 把 `--server` 记作「SMAPI 的服务器模式」是**表述错误**（不影响其工程结论，但会影响我们抄参数）。

### 1.2 控制台命令与标准输入【一手】

- SMAPI 在**游戏初始化完成时**起独立线程跑命令循环：`new Thread(() => LogManager.RunConsoleInputLoop(...)).Start()`，条件是 `Settings.ListenForConsoleInput`（默认 `true`）。
  - 来源：`src/SMAPI/Framework/SCore.cs:549-564`；默认值 `src/SMAPI/Framework/Models/SConfig.cs:16-21`、`:62-63`。
- 读输入就是 `Console.ReadLine()`，读到的行进入 `RawCommandQueue`，**在游戏主线程的 `OnGameUpdating` 里被排空并派发**（`if (this.RawCommandQueue.TryDequeue(...))`），`CommandQueue` 是加了 `lock` 的线程安全队列。
  - 来源：`src/SMAPI/Framework/Logging/LogManager.cs:120-146`（`RunConsoleInputLoop`）；`src/SMAPI/Framework/SCore.cs:623-638`；`src/SMAPI/Framework/CommandQueue.cs:1-45`。
- 支持的语法：`<命令名> [参数...]`，命令名大小写不敏感、解析用游戏/模组注册的命令表（`help` 列出全部）；内建 `help` / `harmony_summary` / `reload_i18n`（`LogManager.cs:124-128`），其余来自 `ConsoleCommands` mod 与第三方 mod 的 `helper.ConsoleCommands.Add`。
  - 来源：`src/SMAPI/Framework/CommandManager.cs:36-66`；`src/SMAPI/ICommandHelper.cs:6-18`；wiki `Modding:Console_commands#How_to_enter_console_commands`（"You can enter console commands directly into the SMAPI console window. You can type help…"）、wiki `Modding:Modder_Guide/APIs/Console#Intro`。
- **关键**：它是 `ReadLine`（按行），不是 `ReadKey`；所以「写一行进 stdin」是完全受支持的用法，不需要 PTY 也能工作（PTY 只影响颜色/回显，见 §1.3 的 `script -q`）。

### 1.3 生产实现怎么接 stdin：FIFO，而不是 `docker exec -i`【一手】

JunimoServer 的启动路径（这是目前最成熟的开源实现）：

- `mkfifo /tmp/junimo/smapi-input` → `script -q -f --return -c "tail -f \"${INPUT_FIFO}\" | \"${SMAPI_EXECUTABLE}\"" <LOG>` 。注释解释了为什么 FIFO 放在 `/tmp/junimo` 而不是 `/tmp`：宿主机开 `fs.protected_fifos` 时，root 身份的 CLI 写不进 sticky 目录里属于 app 用户的 FIFO。
  - 来源：`stardew-valley-dedicated-server/server`（`4e4e4eb`）`docker/modern/rootfs/opt/bin/start-game.sh:192-217`。
- 命令下发就是 `print -r -- "$1" >> "$INPUT_FIFO"`（`server-command-loop`）或 `echo "rendering off" > "$INPUT_FIFO"`（`toggle-rendering.sh`）。
  - 来源：`.../opt/bin/server-command-loop`（`send_to_server()`）、`.../opt/bin/toggle-rendering.sh:5-22`。
- 运维入口是 tmux：`attach-cli` 建一个双 pane 会话，最后 `exec tmux attach-session -t "$SESSION_NAME"`。
  - 来源：`.../opt/bin/attach-cli:148-154`；文档 `docs/admins/operations/commands.md:7-27`（"CLI Console | `docker compose exec server attach-cli`"）。
- **`docker exec -i` 能不能直接喂 stdin？不能**——容器主进程是 `script → (tail -f FIFO | SMAPI)`，顶层进程的 stdin 不是 SMAPI 的 stdin，SMAPI 的 stdin 是管道读端；`docker exec -i` 只能给 **新起进程** 的 stdin，给不到已存在的 SMAPI。这一点由上引启动命令的拓扑直接决定【一手（拓扑）+推断（exec 语义）】。

对照 puppy 的做法（`/proc/1/fd/0` 写 stdin）与参考分析文档 §10.2 记录的 issue #6（`EACCES: permission denied, open '/proc/10/fd/0'`）：

- 【推断】`/proc/<pid>/fd/0` 是否可写取决于「目标进程是谁、以谁的身份、fd 0 指向什么」：JunimoServer 用 `script` 给 SMAPI 一个 **PTY 从端**作为 stdin，直接写 `/proc/<pid>/fd/0` 会往 **PTY 主端缓冲里当输入**注入——可行但语义脆弱；puppy 那边面板与游戏同容器不同身份时就会吃 EACCES。FIFO/tmux 路线不依赖 `/proc` 权限，是更稳的同构做法。

### 1.4 用 SSH→`docker exec` 两层控制时的可行形态【推断，基于上述一手事实】

| 形态 | 命令 | 依赖 | 评级 |
| --- | --- | --- | --- |
| A. exec 写 FIFO | `docker exec <c> sh -c 'printf "%s\n" "help" >> /tmp/junimo/smapi-input'` | 容器里存在 FIFO 且 app 用户可写（注意 `fs.protected_fifos` 与目录属主） | 高（JunimoServer 自己就这么干） |
| B. exec tmux | `docker exec <c> tmux send-keys -t <sess>:0.1 "help" Enter` | 容器内有 tmux 会话且在跑 | 高（与 ADR-0002 一致；C-c 等控制字符需注意 `stty intr undef` 已由 attach-cli 处理） |
| C. exec attach | `docker exec -it <c> attach-cli` 然后 stdin 喂 | PTY 分配（`docker exec -it` 才分配） | 中（交互式会话，命令边界难判定） |
| D. 写 `/proc/<pid>/fd/0` | puppy 做法 | `/proc` 访问权限 + 目标 fd 类型 | 低（EACCES 高发） |

**输出侧**：两条一手路径——(1) SMAPI 的 `SMAPI-latest.txt` 日志文件（`Constants.LogDir` = `%appdata%…/StardewValley/ErrorLogs`，Linux 即 `$XDG_CONFIG_HOME/StardewValley/ErrorLogs`，见 `src/SMAPI/Constants.cs:88-100`）；(2) 容器 stdout（JunimoServer 用 `script -q -f --return` 把同一份输出写进 `/tmp/server-output.log` 再 `tail` 给面板）。

---

## 2. mod 侧可编程通道

### 2.1 逐个核实：现成的「外部 HTTP/TCP 调用游戏内 API」mod

| 项目 | 形态 | 最后活动 | 1.6.x 兼容性（证据） | 许可 | 结论 |
| --- | --- | --- | --- | --- | --- |
| **JunimoServer**（`stardew-valley-dedicated-server/server`） | SMAPI mod 内 `HttpListener`（`http://+:<port>/`）+ `/ws` WebSocket；Bearer `API_KEY`；`/status` `/players` `/farmhands` `/settings` `/cabins` `/stats` `/rendering` `/time` `/clock-speed` `/newgame` `/reload` `/screenshot` `/docs` `/swagger/v1/swagger.json` 等；写操作用 `GameThreadDispatcher` 编组到游戏线程 | `4e4e4eb`，2026-09-26；369★ | README 徽章 `Stardew Valley v1.6.15`；Dockerfile `ARG SMAPI_VERSION=4.5.2`；`manifest.json` `MinimumApiVersion 3.0.0`（实际随镜像） | MIT（`LICENSE`） | **最强候选**：既有控制通道也有 always-on 全套 |
| **mortar-smapi-bridge**（`Rethunk-Tech/mortar-smapi-bridge`） | mod 起 loopback TCP：一行 token + 一行命令 → 反射写入 `SCore.RawCommandQueue`，等价「像在 SMAPI 控制台敲命令」；另有可选 `GET /state` 只读快照 | `5956886`，2026-10-19 | README 明写「SMAPI 4.5.2 或更高 4.x + Stardew Valley 1.6.14+」；SMAPI 5 上自动关闭并告警 | **AGPL-3.0** | 通用「命令注入 + 状态快照」，体积最小 |
| **NagiBridge**（`anqinou-art/NagiBridge`） | mod 起 HTTP，主机 7842 / farmhand 7843，100+ 端点（`/state` `/warp` `/sleep` `/chat` `/money` …） | `a2f7e20`，2026-09-20 | README：「built for Stardew Valley 1.6+ / SMAPI 4.0+」，同一 dll 跨平台 | MIT | 端点最丰富，但**面向 farmhand 角色所有权**（要有人占用该角色） |
| **StardewWebApi**（`zunderscore/StardewWebApi`） | `HttpListener` 绑 `localhost:7882`，只读查询 + 少量玩家动作 + `/events` WebSocket | `a4c1bae`，2025-01-04；7★ | `manifest.json` `MinimumApiVersion 4.0.0`，`net6.0` + ModBuildConfig 4.1.1；**未见 1.6.14+ 的明确声明与维护** | MIT | 参考实现可以，长期维护风险高 |
| **SVAssistant** | APIRest | `138c5b4`，2024-03-30；0★ | README 声明 1.6+/SMAPI 4.1.1 | MIT | 作者自述练手，**不建议** |
| **AlwaysOnServer 自带 API** | —— | 无 | —— | —— | AlwaysOnServer 本身**不提供**任何对外接口（见 §3） |
| RemoteControl（`Novex/stardew-remote-control`） | 游戏内**聊天**命令（`!admin`/`!cabin`/`!shutdown`）+ SMAPI Integration API，不是网络接口 | `1abd4ca`，2020-04-25 | 源码 `using Harmony;`（Harmony 1.x，SMAPI 4 起为 Harmony 2）→ **不可能在 SMAPI 4/1.6 上加载** | 仓库有 LICENSE | 已过时，只作思路参考 |

一手来源：
- `server`：`mod/JunimoServer/Services/Api/ApiService.cs:2000-2001`（`http://+:{Env.ApiPort}/`）、`:1920-1956`（Bearer 校验）、`:2811` 起各 `[ApiEndpoint]`；`mod/JunimoServer/Services/GameThread/GameThreadDispatcher.cs:1-40`（线程编组与「`UpdateTicked` 而非 `UnvalidatedUpdateTicked`，避免写进存档过程」）；`docs/features/rest-api.md`；`docs/developers/architecture/networking.md`（端口表）。
- mortar：`README.md`「Discovery and protocol」段与「SMAPI has no public API for arbitrary commands (`ICommandHelper` only adds them), so the line is added to `SCore.RawCommandQueue` by reflection」；实现 `src/MortarSmapiBridge/ModEntry.cs:227-237`、`:133-141`（`typeof(Mod).Assembly.GetType("StardewModdingAPI.Framework.SCore")` + `Instance`）。
- Nagi：`manifest.json`（`MinimumApiVersion 4.0.0`）、`README.md`「Game starts an HTTP server on `localhost:7842`（host）/`7843`（farmhand）」、`AGENTS.md` 端点表。
- WebApi：`src/manifest.json`、`src/StardewWebApi.csproj`（`net6.0` + `Pathoschild.StardewModBuildConfig 4.1.1`）、`src/Server/WebServer.cs:15-40`。
- RemoteControl：`ModEntry.cs:1-40`（`using Harmony;`、`HarmonyInstance.Create`）、`manifest.json` `MinimumApiVersion 2.10.0`。

**SMAPI 自身的「对外接口」不是网络**：`docs/technical/web.md` 描述的是 SMAPI 官网/日志上传等 Web 服务，与游戏进程内控制无关。

### 2.2 自研一个「桥接 mod」的最小可行面【一手为主】

**(a) SMAPI 是否允许 mod 起后台监听？** 允许且已有先例：JunimoServer / mortar / StardewWebApi 都用 `System.Net.HttpListener`（.NET 6 自带），NagiBridge 同样在 `Task.Run` 里起监听。SMAPI 的 mod 加载会提示「mod 直接使用敏感 .NET API（文件/shell）」但**不阻止**（`SConfig.cs:65`），且 SMAPI 4.5 起新增「已知恶意散落文件」扫描（`SCore.cs:450-467`），属安全提示不属禁用。

**(b) 多线程访问 `Game1` 的官方规则**：SMAPI 官方 wiki 没有一句「禁止跨线程访问 Game1」的成文规则（【未证实】），但已有实现一致地遵守同一纪律，可以据此形成我们的规则：
- SMAPI 自己：stdin 线程只做 `ReadLine` → 入 `CommandQueue`，**真正派发在主线程 `OnGameUpdating`**（`SCore.cs:549-564` + `:623-638`）。
- JunimoServer：`GameThreadDispatcher` 把 HTTP 线程的动作排到 `Helper.Events.GameLoop.UpdateTicked`，并显式说明「读接口用周期快照，不排队」；注释还点出「用 `UpdateTicked` 而不是 `UnvalidatedUpdateTicked`，因为前者在存档过程中会被抑制，避免把改动写进存档数据」（`GameThreadDispatcher.cs:1-40`）。
- mortar：状态快照在 `OneSecondUpdateTicked` 里生成，监听线程只发「最后一份快照」（README「Stream overlay」段）。
- NagiBridge：自带 `Queue<Action> _mainThreadQueue` + `lock`，在 tick 里 drain（`ModEntry.cs:33-36`、`:375-380`）。

**推荐最小面**（【推断】，照抄上游纪律）：读语义走「tick 里生成快照 + HTTP 返回快照」；写语义走「HTTP 入队 → tick 里执行 → 完成 Task / 超时取消」；命令类动作直接用 `SCore.RawCommandQueue`（反射，mortar 已验证）或注册自有 `helper.ConsoleCommands.Add`（公共 API）。

**(c) `manifest.json` 字段与版本约束**（wiki `Modding:Modder_Guide/APIs/Manifest`，last edited 2026-01-07）：
- 必填：`Name` / `Author` / `Version` / `Description` / `UniqueID`（格式 `<名字>.<mod 名>`）/ `EntryDll`（或 `ContentPackFor`）。
- 版本约束字段：`MinimumApiVersion`（如 `"4.5.0"`）、`MinimumGameVersion`（如 `"1.6.14"`）；依赖用 `Dependencies: [{ UniqueID, MinimumVersion?, IsRequired? }]`。
- 构建：`Pathoschild.Stardew.ModBuildConfig`（NuGet 最新 `4.4.0`）+ `net6.0`；`Pathoschild.Stardew.ModBuildConfig` 会自动探测游戏目录（`docs/technical/mod-package.md:1-80`）。

**(d) 一个现实的天花板**：`ICommandHelper` 只有 `Add`（`src/SMAPI/ICommandHelper.cs:6-18`），**没有「执行别人命令」的公共 API**——所以「外部任意命令注入」必须二选一：反射 `SCore.RawCommandQueue`（mortar 路线，升级即可能断，mortar README 明写 SMAPI 5／改名后会关掉通道），或只暴露自己注册的命令（安全但能力受限）。

---

## 3. AlwaysOnServer 的现状与替代品

### 3.1 原版 AlwaysOnServer 的现状【一手】

- 上游 `funny-snek/Always-On-Server-for-Multiplayer` 最后提交 **2019-02-26**（`d486401`，PR 由 Pathoschild 更新代码），`manifest.json` `MinimumApiVersion 2.10.2`、`Version 1.20.0`；源码是 SMAPI 3 时代的 API（`helper.Events.GameLoop.*`、`helper.Data`）。【一手】
- 但**社区仍在 1.6 上用它，而且用的是第三方 unofficial 分支**：`huntercavazos/stardew-multiplayer-docker`（`b7e1c44`，2026-07-20）内置的 `docker/mods/Always On Server/manifest.json` 为
  `"Version": "1.20.3-unofficial.2-mikkoperkele"`、`"UniqueID": "mikko.Always_On_Server"`、**`"MinimumApiVersion": "4.0.0"`**——即上游 1.20.0（SMAPI 2.10.2）之后，是 mikkoperkele 的 unofficial 构建把它抬到了 SMAPI 4；镜像还写死一长串 env 配置（`docker/mods/Always On Server/config.json.template`）。`flex420/stardew`（`f983ecc`，2024-04-09，README 自称 "Updated for 1.6!"）同样内置。【一手】
  > 【推断】这意味着：**上游 AOS 本身并不支持 SMAPI 4**，社区靠「unofficial 重编」续命；平台若要 1.6.x，不能依赖上游仓库，得依赖 Nexus 上这类非官方构建，版本治理风险高。
- 它**不提供任何对外接口**：全部能力通过游戏内热键（默认 F9）+ 配置项 + 控制台命令 `server` / `debug_server` 暴露（`Always On Server/ModEntry.cs:108-109`、`Framework/ModConfig.cs`）。【一手】

### 3.2 SkillLevelGuard 修的那个坑，根因已定位【一手】

`AlwaysOnServer` 在 `SaveLoaded` 时**把房主五个技能等级全部改成 10**，并把原值写进 `data/<SaveFolderName>.json`：

```
data.FarmingLevel = Game1.player.FarmingLevel; ...
Game1.player.FarmingLevel = 10; ... Game1.player.CombatLevel = 10;
```
来源：`Always On Server/ModEntry.cs:129-151`（另有两处同样的「开启即拉满」：`:231-243`、`:290-302`，以及关闭时回写 `:257-263`、`:314-320`）。

**【推断】** 对 pete 分析文档 §4.4 的补充：问题不只是「房主技能被改」，而是**它只回写 `Level` 不碰 `experiencePoints`**，于是「等级 10 / 经验 0」这种不一致会写进存档；SkillLevelGuard 的做法（按经验反算等级）本质是在**修这个不一致**。Puppy 把根因记成「模组打架」不够准确——这更像**上游 mod 的持久化缺陷**。

### 3.3 2026 年主流方案对比【一手】

| 方案 | 是否还依赖 AlwaysOnServer | 房主离线继续推进的方式 | 已知副作用/坑 |
| --- | --- | --- | --- |
| **puppy-stardew-server** | 是（内置 AlwaysOnServer + AutoHideHost + ServerAutoLoad + SkillLevelGuard） | 反射 `Game1.startSleep` + 定时睡眠 + 节日/ReadyCheck 靠 xdotool | 节日与不可跳过事件卡死；重启后联机层需人工重载；技能等级需 SkillLevelGuard 兜底（见 §3.2） |
| **JunimoServer**（`server`，369★，MIT） | **否，自己重写了 Always-on 服务**（`Services/AlwaysOnServer/`，配置项签名与 AOS 同源但实现独立） | 隐形 host + 玩家不在时**自动暂停**（保留离开时刻）；1:00 后空场等 `AUTO_SLEEP_GRACE_SECONDS` 再睡；节日自己处理（`AlwaysOnFestivals.cs`，含 `netReady` 就绪协助） | 见下 |
| **stardew-multiplayer-docker（smd / flex420 fork）** | 是 | AlwaysOnServer + AutoLoadGame 自动读档 | 文档说明仍需 VNC 首次建档；`tail-smapi-log.sh` 仅读日志 |
| **「真人房主 + Tailscale / 中继」** | 否 | 人不在就没有世界 | 不是 24/7，但最稳（puppy README 自称推荐） |

JunimoServer 的副作用清单（一手，来自其自身文档/源码）：
- **保存玩家数据的安全边界**：把「原玩家」降级为 farmhand 时，会清理克隆 host 的技能等级、经验、收藏、配偶等字段（`Services/SaveImport/SaveImportXmlTransform.cs:41-130`，注释解释了为什么「配偶必须清」否则会双配偶）。**反过来看**：这种「改写存档 XML」的做法说明它的 host 接管本身也是入侵式操作，升级时需回归测试。
- **存档导入会改 XML**：`saves import` 支持 `--swap-host-to <id>`（`docs/admins/operations/commands.md` 的 `saves` 段）。
- **默认关闭渲染**（`SERVER_FPS=0`）→ VNC 只看得到「Rendering Disabled」提示（`docs/admins/operations/vnc.md:1-10`），并 `Harmony` 掉 `Keyboard.PlatformGetState` / `Mouse.PlatformGetState` 屏蔽输入（`Services/ServerOptim/ServerOptimizerOverrides.cs:88-125`）。
- **Mod 兼容面变窄**：会与「自己再实现 always-on / no-pause」「依赖键鼠或窗口」的 mod 冲突（`docs/features/mods.md:80-95`）。
- **Direct IP 的身份缺陷**：直连玩家没有 Steam/GOG 身份，farmhand 是共享池，Steam 玩家的角色在直连下看不见（`docs/admins/operations/networking.md:28-37`）。
- **Steam 中继需要匿名 GameServer 账号 + 一个认证 sidecar** 才拿得到邀请码（`docs/developers/architecture/networking.md`、`docs/developers/architecture/steam-auth.md`）。

---

## 4. 存档、玩家数据、网络条件

### 4.1 存档位置与结构【一手】

- 存档是 **XML**，每个存档一个目录 `<Name>_<uniqueId>/`，**必须有两个文件**：`<Name>_<uniqueId>`（主文件）和 `SaveGameInfo`（列表用的摘要）。
- 路径：Windows `%appdata%\StardewValley\Saves`；Linux/macOS `$XDG_CONFIG_HOME/StardewValley/Saves`（默认 `~/.config/StardewValley/Saves`）；多人存档**只在房主机器**上。
- 存档内含 `<gameVersion>1.6.15</gameVersion>` 之类标签；**旧版本不能读新存档，新版本能读旧存档**。
- 文件里还有 `_old` 后缀的「上一次保存」副本；`_STARDEWVALLEYSAVETMP` 是临时文件。
- 来源：wiki `Saves`（"Save format"、"Find your save files"、"Troubleshooting" 段，last edited 2026-03-23）。
- 代码侧对照：SMAPI 的 `Constants.SavesPath = <AppData>/StardewValley/Saves`、`Constants.CurrentSavePath`（`src/SMAPI/Constants.cs:88-104`）。
- 主机端 `Player/*`：本任务里**没有找到官方 wiki 对「Saves 目录下 `Player/` 子目录」的一手描述**——原问题中的 `Player/*` 说法【未证实】。可核的替代说法是：玩家（farmhand）数据是主存档 XML 里 `<farmhands>` 节点下的 `<Farmer>`，主玩家是 `<player>`（JunimoServer 的注释即如此引用：`SaveImportXmlTransform.cs:30-45`「The ORIGINAL player is preserved verbatim in `<farmhands>`」）；每个 farmhand 的营房是 `<Cabins>`/`<buildings>` 里的 cabin。

### 4.2 加入条件：局域网发现 vs 直连 IP+端口【一手】

- 官方 wiki `Multiplayer#Join_a_world`：PC 上可经 Steam 好友、邀请码、分屏、**IP 地址**加入；IP 方式「may require an open firewall port or virtual LAN service」，**默认 UDP 24642**（脚注引 `StardewValley.Network::Server`）。
- **是否需要别的端口**：一手来源里**只有 24642/udp** 被写明；`27015/udp` 只出现在 JunimoServer 文档的「Steam relay query port」语境（`docs/admins/operations/networking.md:39-49`），属 Steam 中继/查询用途，**不是普通直连必需**。→ 「除 24642/udp 外还必须开放哪些端口」【未证实（官方 wiki 无）、推断（直连仅需 24642/udp；Steam 中继场景才涉及 27015/udp 与出站 UDP/443）】。
- **局域网自动发现的可达性**：官方 wiki 未描述发现协议的实现细节；puppy 的实测结论是「非 host 网络 → 局域网自动发现不可用，必须手输 IP」（参考文档 §3.3 第 5 条）。JunimoServer 文档只说直连需要转发 UDP 24642，未提发现。→ 【推断】容器桥接网络下广播发现基本不可用；平台侧应把「IP + 24642/udp」作为一等公民入口。
- 对照可用的两套「无端口转发」路线（一手）：Steam Datagram Relay（Steam 客户端，约 99% 成功率）与 GOG Galaxy P2P（约 50%）；两者都需要 mod/host 侧建 lobby（`networking.md:5-26`）。

### 4.3 「不启动 X server 也能跑 `--server`」的社区结论【未证实 + 一手否证】

- 官方 wiki 的 modding 文档、SMAPI 文档均**未提及** headless / 无 X 的运行方式（`docs/technical/smapi.md` 全文；`Modding:Modder_Guide/Game_Fundamentals` 全文）。
- 反向证据（一手）：
  - JunimoServer modern 镜像明确写「**Wayland/Cage abandoned**: no OpenGL in headless Docker without a GPU. Use Xvfb + Openbox instead」，并说明「没有窗口管理器时启动期窗口 resize 会崩（null Farmer）」（`docs/admins/operations/modern-docker.md:20-26`）；其 s6 服务仍然先起 `Xvfb :99 ... +extension GLX`（`docker/modern/rootfs/etc/s6-overlay/s6-rc.d/xvfb/run`）。
  - 生产镜像用 `SERVER_FPS=0` **关闭渲染**（用 Harmony 拦 `GameRunner.BeginDraw` → `SuppressDraw()`），但**仍然保留 Xvfb**（同上 + `docs/admins/configuration/environment.md` 的 `SERVER_FPS`）。
- 结论：**「不启 X」目前没有任何社区共识或一手支持；当前最激进的做法也只是「X 在、但从不画」。** 平台若想省掉 Xvfb，必须自己验证 MonoGame/SDL 的 GL 初始化——风险高、无先例可抄。

---

## 5. 版本与许可

### 5.1 版本对应关系【一手】

| 项 | 值 | 来源 |
| --- | --- | --- |
| 星露谷最新 PC 版本（wiki 记录） | **1.6.15**（存档标签示例 `<gameVersion>1.6.15</gameVersion>`） | wiki `Saves`（2026-03-23 修订）；JunimoServer README 徽章 `Stardew Valley v1.6.15`；`decompiled/sdv-1.6.15-24356`（`CLAUDE.md`） |
| SMAPI 当前稳定版 | **4.5.2**（2026-03-14 发布，要求 1.6.14+） | `docs/release-notes.md`「## 4.5.2 Released 14 March 2026 for Stardew Valley 1.6.14 or later」；`Constants.cs:64` `RawApiVersion = "4.5.2"` |
| SMAPI 4.5.2 的版本闸门 | `MinimumGameVersion = 1.6.14`，`MaximumGameVersion = null`（不设上限） | `src/SMAPI/Constants.cs:78-86` |
| Mod 构建包 | `Pathoschild.Stardew.ModBuildConfig` 最新 **4.4.0** | NuGet 索引（2026-10-21 查询） |
| Steam 公开分支构建号 | `16826371`，构建时间 2024-12-22（SteamCMD 协议接口 `api.steamcmd.net/v1/info/413150`） | 该接口 `/v1/info/413150` → `depots.branches.public.buildid` |

**【推断】但 Steam 构建号时间（2024-12-22）与 wiki 的 1.6.15 记录不一致**：可能 (a) 1.6.14/1.6.15 是同一次公开构建里的 hotfix 标注，(b) 该公开接口数据陈旧。**上线前必须以容器内 `Stardew Valley.dll` 的实际版本号（`Game1.version`）为准**，不要用构建号推断版本。

参考实现锁的版本（一手）：JunimoServer `ARG SMAPI_VERSION=4.5.2`（`docker/Dockerfile:2`）；puppy 内置 SMAPI 4.5.2（参考文档 §7.1）。

### 5.2 许可：把游戏下载进容器自玩，合法吗【一手原文 + 推断】

**Steam 订阅协议（SSA，`https://store.steampowered.com/subscriber_agreement/`，2026-10-21 抓取）原文要点：**
- 2.A：「Valve hereby grants … a non-exclusive license and right, to use the Content and Services for your **personal, non-commercial use** … The Content and Services are **licensed, not sold**」。
- 2.G 限制：「You may not use the Content and Services for any purpose other than the permitted access to Steam and your Subscriptions, and to make **personal, non-commercial use** of your Subscriptions」；并禁止 copy/reproduce/publish/distribute、以及「**host or provide matchmaking services** for the Content and Services or emulate or redirect the communication protocols」等。
- 同一协议里 Valve 只对 **Valve 自家游戏** 的单列条款给出了「Dedicated Server Software」许可（2.E），**不适用于** Stardew Valley。
- 全文（本次抓取正文）**没有出现 `steamcmd`**；`steamcmd` 的使用规则在 Valve 的 Steamworks 文档侧，本任务未取到对应一手条款 → 【未证实】。

**逐条映射到 puppy 的前提：**
- 「需自购游戏」——**成立的是「你需要一份正当许可」这一常识**，但 Steam SSA 给的是**个人非商业**许可，**没有**对「24/7 常驻服务器供他人联机」的明示授权；也没有明示禁止。→ 属于**灰色地带**；【推断】风险等级：私人小圈子自用 < 对外提供服务/收费（后者明显越界）。
- Stardew 的 EULA 在 Steam 商店页是通过 `eula/413150_eula_0` 动态加载的，**本次抓取失败（页面提示 "There was an error loading the content of this EULA"）** → Stardew 自身 EULA 的具体条款【未证实】，建议人工在正常浏览器里截取存档。
- 工程侧对照：JunimoServer README 的 Prerequisites 明写「**Steam account that owns Stardew Valley (required to download game files)**」（一手），其下载器用账号登录后拉 app 413150（`tools/steam-service/Program.cs:46` `const uint StardewValleyAppId = 413150`）；smd/flex420 在 README 里有「you are expected to possess a legal copy of the game」的免责声明（一手）。
- 对我们（GamePlatform）的含义【推断】：**平台侧应当把「每个实例绑定用户自己的 Steam 账号」作为前置条件并在 UI 上明示**，不要提供「共享一份游戏文件给多实例」的功能（那会同时触碰 SSA 2.G 的 distribute 限制与版权问题）。

---

## 6. 对 puppy 分析文档 §4 / §5.4 的修正

| 参考文档说法 | 一手证据 | 判定 |
| --- | --- | --- |
| §3.2/§4 把启动写成 `exec ./StardewModdingAPI --server`（暗示 SMAPI 有 server 模式） | SMAPI 只认 5 个参数，无 `--server`；launcher 把它透传给游戏本体（`unix-launcher.sh:36-44`、`:191-194`；`docs/technical/smapi.md:39-49`） | **需修正**：`--server` 是**游戏**的参数 |
| §4.4「SkillLevelGuard 是两模打架的补丁」 | AlwaysOnServer 直接把房主 5 项技能设 10 且只存/回写 `Level` 不碰 `experiencePoints`（`ModEntry.cs:129-151`） | **根因改写**：上游 mod 的持久化缺陷，不是两个 mod 互冲 |
| §5.4「`/proc/<pid>/fd/0` 写 stdin」 | `/proc/<pid>/fd/0` 写入的成功取决于 fd 类型与权限（puppy issue #6 EACCES）；成熟实现改用 FIFO 或 tmux（`start-game.sh:192-217`、`attach-cli:154`） | **手法需替换**：不是错，但脆；有更稳的同构做法 |
| §5.4「等价于任意 SMAPI 控制台命令注入」 | SMAPI 派发在主线程、`ReadLine` 按行、命令表来自注册 mod（`SCore.cs:623-638`；`CommandManager.cs:36-66`） | **成立**，并解释了为什么「按行写 stdin」就够 |
| §10.2「容器重启后联机层不初始化」 | SMAPI 侧无此机制证据；但 JunimoServer 有 `/reload`、`saves reload` 等在线重载（`ApiService.cs:5106`） | 属于**实现级**问题，可在我们的插件里用「重载世界」而非重启绕开【推断】 |

---

## 7. 对通道选型的影响

### 7.1 stdin 注入可行性：**B（有条件可用）**

依据：
1. 命令通道本身**官方支持**——SMAPI 在游戏线程读 `Console.ReadLine()` 并按行派发（`LogManager.cs:120-146`、`SCore.cs:623-638`）【一手】。
2. **`docker exec -i` 不能直接喂已有 SMAPI 的 stdin**：主进程是 `script → (tail -f FIFO | SMAPI)`，stdin 已被管道占用（`start-game.sh:203-214`）【一手（拓扑）+推断（exec 语义）】。
3. 可行替代（均有生产先例）：
   - **exec 写 FIFO**：`docker exec <c> sh -c 'printf "%s\n" "cmd" >> /tmp/junimo/smapi-input'`——JunimoServer 的 CLI/`toggle-rendering.sh` 就这么写；注意 `fs.protected_fifos` 与 FIFO 目录属主（`start-game.sh:192-200` 注释）【一手】。
   - **exec + tmux**：`docker exec <c> tmux send-keys -t <sess>:0.1 "cmd" Enter`——与 plugin-dst ADR-0002 完全同构（`attach-cli:154`）【一手】。
4. 必须接受的限制：
   - **输出只能靠日志解析**（SMAPI 没有「命令回执」通道；未知命令错误只写进日志）——和 plugin-dst 一样是「日志即事件」模型。
   - **命令是全域能力**：`money` / `world_setday` / `save` 等都在同一张命令表里（wiki `Modding:Console_commands`），平台侧必须自己加白名单 + 审计，否则等于把存档交给任何能触发命令的人。
   - 参数含空格/引号时需自行转义（`CommandManager.TryParse` 用 `"` 分组），跨层 shell 引用极易出错。
5. 评级理由：**传输通道易做（★★★☆），但能力面与错误反馈都很弱**；且 `--server` 这个入口本身是我们对 puppy 的误解（见 §6），平台应显式传游戏参数。

### 7.2 mod 桥接可行性：**A-（推荐）**

依据：
1. **有成熟参考实现可对标**：JunimoServer 的 mod 内 `HttpListener` + Bearer key + `GameThreadDispatcher`（MIT），已经在 1.6.15/4.5.2 上跑了 300+ commits 的工程实践（`mod/JunimoServer/Services/Api/`，`docs/features/rest-api.md`）【一手】。
2. **通用命令注入有现成 mod**：mortar-smapi-bridge 用 `SCore.RawCommandQueue` 反射 + loopback token，README 明写版本闸门与降级策略（AGPL-3.0，需注意传染性与分发义务）【一手】。
3. **自研面很小**：`manifest.json` 必需字段就 5 个 + `MinimumApiVersion/MinimumGameVersion`；监听用 .NET 自带 `HttpListener`；线程纪律照抄「tick 排空 + 快照读」即可（§2.2）【一手（字段规范）+推断（工作量）】。
4. **风险与代价**：
   - 维护绑定 SMAPI 内部结构（无论反射 `SCore` 还是依赖 `UpdateTicked` 语义）；
   - **加载即需安装 mod**（平台需具备「往 `Mods/` 放一个 mod 并重启」的部署动作，与 InstanceFileService/容器重建耦合）；
   - 若采用 AGPL 的现成 mod，需评估许可证对平台分发的义务（【推断】AGPL 的传染范围在「通过网络提供」时触发，内部部署相对安全，但需法务确认）。
5. 建议形态【推断】：**自研一个薄 mod**（MIT），暴露 5 类端点：`GET /status`（玩家数/世界/时间/天气/版本）、`GET /players`、`POST /cmd`（只允许我们注册的自有命令，走 `helper.ConsoleCommands.Add` + 主线程队列）、`POST /save`（触发保存并返回完成）、`POST /sleep`/`POST /reload`；控制通道监听 `127.0.0.1`（容器内），平台侧经 InstanceFileService 已有的 `docker exec` 或 SSH 隧道取数据，**不新开对公网端口**。

### 7.3 一句话选型

> **主线走 mod 桥接（A-），stdin（FIFO/tmux）只作 P0 兜底与运维逃生通道（B）。** 理由：stdin 的传输问题已解决但「能力过粗、无回执」，mod 桥接能把「读状态/写动作/存档」拆成有语义、可鉴权、可审计的接口，而它的最小实现已经被 JunimoServer 走通。

---

## 附录 A：核验清单（每条结论对应的一手锚点）

| # | 结论 | 一手锚点 |
| --- | --- | --- |
| 1 | `--server` 不是 SMAPI 参数 | SMAPI `docs/technical/smapi.md:39-49`；`src/SMAPI/Program.cs:195-233`；`src/SMAPI.Installer/assets/unix-launcher.sh:36-44,191-194` |
| 2 | 控制台 = `Console.ReadLine()`，主线程派发 | `src/SMAPI/Framework/Logging/LogManager.cs:120-146`；`src/SMAPI/Framework/SCore.cs:549-564,623-638`；`src/SMAPI/Framework/CommandQueue.cs` |
| 3 | 生产实现用 FIFO + tail + script，命令经 tmux CLI 写入 | `server`@`4e4e4eb`：`docker/modern/rootfs/opt/bin/start-game.sh:192-217`；`.../attach-cli:154`；`.../server-command-loop`；`.../toggle-rendering.sh` |
| 4 | 有现成 HTTP 桥接 mod（JunimoServer / mortar / Nagi / StardewWebApi） | §2.1 表内逐条锚点 |
| 5 | 线程纪律「tick 排空 + 快照读」 | `GameThreadDispatcher.cs:1-40`；mortar `README.md` overlay 段；Nagi `ModEntry.cs:33-36,375-380` |
| 6 | `manifest.json` 必填字段与版本字段 | wiki `Modding:Modder_Guide/APIs/Manifest`（2026-01-07 修订） |
| 7 | AlwaysOnServer 把技能拉满且不回写经验 | `aos`@`d486401`：`Always On Server/ModEntry.cs:129-151,231-243,257-263,290-320` |
| 8 | 存档 = 两文件 XML，位置随 XDG，旧不读新 | wiki `Saves`（2026-03-23 修订）；`src/SMAPI/Constants.cs:88-104` |
| 9 | 直连默认 UDP 24642 | wiki `Multiplayer#Join_a_world` 脚注 1（引 `StardewValley.Network::Server`） |
| 10 | 无 X 无社区结论；上游仍用 Xvfb + Openbox | `server`：`docs/admins/operations/modern-docker.md:20-26`；`.../s6-rc.d/xvfb/run` |
| 11 | SMAPI 4.5.2 ⇄ 1.6.14+ | `docs/release-notes.md`「4.5.2」；`src/SMAPI/Constants.cs:64,78-86` |
| 12 | Steam SSA 只给个人非商业许可，无 steamcmd/dedicated 条款 | `store.steampowered.com/subscriber_agreement/` 2.A / 2.E / 2.G（2026-10-21 抓取） |

## 附录 B：未能证实/建议补测的点

1. **Stardew Valley 自身 EULA**（`store.steampowered.com/eula/413150_eula_0`）——本次抓取失败，需人工取原文（尤其是否有「禁止用于服务器托管」条款）。
2. **Steam 公开构建号与 1.6.15 的对应**——`api.steamcmd.net` 给的 public buildid 时间（2024-12-22）与 wiki 的 1.6.15 不符；建议实测容器内 `Game1.version`。
3. **「Saves 目录下 `Player/*` 文件」**——未在任何一手来源中找到；建议以 XML 内 `<farmhands>`/`<player>` 节点为准。
4. **直连除 24642/udp 外是否还需别的端口**——官方 wiki 只写 24642；`27015/udp` 仅为 Steam 中继查询用途；需实测。
5. **「不启动 X 也能跑」**——无一手来源，仅有反向证据；若确有需求须自建实验。
6. **mod 直接 `HttpListener` 的多线程读写是否已在 1.6.15 上长期稳定**——以 JunimoServer 的 `GameThreadDispatcher` 为最佳实践参考，但未做长时间压力验证。
