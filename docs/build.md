# 构建与测试

本仓库有三套工具链。它们的构建生命周期互不相同，**不要试图用一个命令串起全部**。

| 工具链 | 用途 | 版本 |
|---|---|---|
| JDK | 插件后端（PF4J 插件 JAR） | 17+ |
| Maven | 后端打包 | 3.9+ |
| Node | 前端子应用（Vue 3 + Vite） | 18+（WSL 自带的 12 太旧） |
| .NET SDK | 桥接 mod（C# SMAPI 插件） | 6.0（票 06/07 起需要） |

## 一次性准备：安装平台 SDK 到本地仓库

插件以独立仓库形态构建（无平台父 pom），因此**必须先**把平台的 `api` 与 `plugin` 两个模块装进本地 Maven 仓库，否则 `provided` 依赖解析不到。

```bash
mvn -f <平台仓库>/backend/sdk/pom.xml install -DskipTests
```

安装后本地仓库（本机为 `D:\dev\maven_repo`）应出现 `io/github/hakigithub/gpm-api` 与 `io/github/hakigithub/gpm-plugin`。

> 平台升级后需重跑此命令，再 `mvn clean package` 本插件，否则会用到旧的 API 面。

## 后端：构建与测试

```bash
mvn clean package          # 跑测试并打包
mvn test                   # 只跑测试
```

产物：`target/plugin-stardew-1.0.0.jar`（约 10 KB —— 框架依赖全为 `provided`，不进 JAR）。

独立仓库构建的四个坑（已在 `pom.xml` 里处理，改动时勿回退）：

1. `maven-compiler-plugin` 必须带 `<parameters>true</parameters>`，否则子容器注入宿主服务会报双候选 bean 二义性。
2. 改完 pom 或编译配置后要 `clean package`，否则增量编译会把旧 class 打进 JAR。
3. `plugin.properties` 必须在 JAR 根目录。
4. `<scope>provided</scope>` 的依赖仍是**编译期**依赖，运行时不打包——这正是我们要的效果。

### 关于 Lombok

平台文档建议插件自带 `lombok`（provided），但实测在本仓库的 JDK 17 + Maven 3.9 组合下注解处理器不生效（`getter/setter` 找不到），即便显式配置 `annotationProcessorPaths` 也一样。

**本项目不使用 Lombok**：数据类手写访问器。数量很少，稳定性优先。`pom.xml` 里不声明 lombok 依赖。

### ⚠️ 绝不要在 pom 里声明 annotationProcessorPaths

**这是一个会让插件「静默失效」的坑，本项目踩过一次。** 为了修 Lombok 我曾在 `maven-compiler-plugin` 里加过 `<annotationProcessorPaths>`，结果：

- javac 只运行列表里声明的处理器，**classpath 上的自动发现被关闭**；
- PF4J 的处理器因此不再生成 `META-INF/extensions.idx`；
- 所有 `@Extension` 静默消失 —— 表现是「插件加载成功、状态 STARTED，但菜单不显示、定时任务不生效」，日志里没有任何报错。

**检查方法**（每次改完 pom 必查）：

```bash
unzip -p target/plugin-stardew-1.0.0.jar META-INF/extensions.idx
# 必须看到 com.gameplatform.plugin.stardew.StardewExtension
```

若该文件缺失或为空，说明注解处理器没跑，插件处于「装上了但什么都不工作」的状态。

### 平台 SDK 的注意事项（实测）

- `ExtensionModel.Strategy` 是**同包顶层枚举** `com.gameplatform.plugin.extension.Strategy`，不是注解的嵌套成员。写成 `@ExtensionModel(strategy = ExtensionModel.Strategy.X)` 会编译失败。
- `ExtensionClient` 的完整方法集：`create` / `update` / `delete` / `updateStatus` / `get` / `deleteById` / `updateStatusById` / `getById` / `list(Class, ListOptions)` / `listAll` / `count(Class, ListOptions)` / `getManagedTables`。
- **SDK 版本为 `1.0.0`**。旧发布的同名 `1.0.0` 缺 `InstanceInfoProvider`（ADR-0017）等较新的扩展点；若本地缓存过旧版，先按上面的命令重装主仓库 SDK，避免旧包遮蔽导致编译失败。
- `ScheduleService.list()` 返回 `PageResult<ScheduleVO>` 而不是 `List`；`ScheduleUpdateRequest` 只有 setter，没有 builder。
- `InstanceFileService.listFiles()` 返回的是 `FileAccessService.FileInfo`（嵌套类型），不是 `InstanceFileService.FileInfo`。
- 子容器的 `@ControllerAdvice` 对宿主 DispatcherServlet **不可见**。异常映射必须由控制器自己提供（本项目用 `StardewControllerSupport` 基类）。

## 前端：构建与开发

```bash
cd frontend
npm install
npm run build              # 产物输出到 src/main/resources/ui/
npm run dev                # 开发模式，proxy 转发 /api 到后端 8080
```

前端产物必须先构建再 `mvn package`，才会被打进 JAR。

## 桥接 mod

**构建顺序：先 mod，后 Maven。** 因为 mod 产物是插件 JAR 的资源。

```bash
dotnet publish bridge -c Release
# 将产物 dll + manifest.json 拷入 src/main/resources/mods/stardew-platform-bridge/
```

只提交 dll 与 manifest.json，**不提交 `.pdb`** 与 `bin/`、`obj/`。

### ⚠️ 完整构建需要星露谷游戏本体

`bridge/stardew-platform-bridge.csproj` 里有 6 个 `<Reference>` 指向 `$(GamePath)\*.dll`：

```
Stardew Valley.dll  StardewModdingAPI.dll  0Harmony.dll
xTile.dll  MonoGame.Framework.dll  StardewValley.GameData.dll
```

**没有游戏本体时 `dotnet build` 会直接失败**，报 `The mod build package can't find your game folder`。这些 DLL 不在 NuGet 上分发（版权原因），只能从已安装的正版游戏目录取得。

在装有游戏的机器上，把游戏目录传给 MSBuild 即可：

```bash
dotnet build bridge -p:GamePath="/path/to/Stardew Valley"
```

### 无游戏本体时的编译验证（桩编译）

本仓库提供**两个**桩编译脚本，用于在没有游戏本体的机器上验证 **C# 代码本身的正确性**。
两者做的事完全一样，只是执行环境不同：

```bash
# A. Docker 版：需要 docker，且需要能拉到 mcr.microsoft.com/dotnet/sdk:6.0
bash scripts/verify-bridge-compile.sh

# B. 宿主 dotnet 版（本机推荐）：只要有 .NET SDK 6.0+，不需要任何 Docker 镜像
pwsh scripts/verify-bridge-compile-host.ps1
```

> **为什么要有 B**：国内镜像加速源普遍不覆盖 `mcr.microsoft.com/*`，实测
> `docker.1panel.live` 与 `docker.m.daocloud.io` 对 `mcr.microsoft.com/dotnet/sdk:6.0`
> **全部拉不到**，A 在本机根本跑不起来。B 绕开这个依赖。

它做三件事：① 编译一份桩程序集（`bridge/.stub-build/StubAssemblies.cs`）；② 把桩 DLL 铺成游戏目录的形状；③ 用它当 `GamePath` 编译 bridge。

**能证明**：C# 语法完整、命名空间正确、类型引用形式自洽、csproj 合法、NuGet 依赖可还原。
**不能证明**：真实游戏/SMAPI 的 API 签名确实存在。

> ⚠️ **桩编译产出的 dll 绝对不能投放。** 实测该 dll 的程序集引用是
> `gamepathstub, Version=1.0.0.0`，而不是 `StardewModdingAPI` / `Stardew Valley` ——
> 放进 SMAPI 的 `Mods` 目录会加载失败。可部署的 dll 只能在装有正版游戏的机器上产出。
> 脚本内置了这句警告，避免有人误用。

> 桩是照着 bridge 代码里的**用法**反向写的。桩能编译通过只说明「代码内部自洽」，不说明「它和真实 API 对得上」。**6 处反射调用（`SaveGame.getSaveEnumerator()`、`Event.answerDialogueQuestion()`、`Event.festivalHost`、`Event.procession`、`Multiplayer.getUserName()`、`Game1.multiplayer`）仍必须在装有星露谷的机器上验证**，清单见 `bridge/README.md` 第 5 节。

当前状态（2026-12-24 用宿主 dotnet 10.0.402 重跑）：桩编译**已通过**（0 error，1 warning），真实 API 校验**未做**。

> 那次重跑顺带修掉了两个真实的空引用风险：`GameActions.cs` 的快照采集里
> `Game1.player.UniqueMultiplayerID` 与 `Game1.player.farmName.Value` 都是直接解引用，
> 而快照按 tick 采集、与世界加载存在竞态，`Game1.player` 可能为 null。已改为 `?.`。

### 桩编译踩过的坑（供后续维护）

国内网络直连 `api.nuget.org` 会超时。脚本为此使用命名卷 `stardew-bridge-nuget-cache` 持久化包缓存——命中后 restore 只需约 2 秒，**不要**改成容器内临时目录，否则每次都要重新联网。

## 部署

```bash
PLUGIN_ID=plugin-stardew JAR_NAME=plugin-stardew-1.0.0 \
  bash <平台仓库>/scripts/deploy-plugin.sh --skip-build --jar target/plugin-stardew-1.0.0.jar
```

外部仓库必须用 `--skip-build --jar` 组合：`deploy-plugin.sh` 的默认构建流程绑定平台内的 `plugin-l4d2` 模块。

热部署会卸载再加载插件，**不需要重启平台**。卸载时保持 `purgeTasks=false`（脚本默认），否则会丢任务历史。

## 测试策略（三档）

| 档 | 内容 | 前置 | 何时跑 |
|---|---|---|---|
| 档 1 | 桩服务 + 真 HTTP，走 controller → service → adapter | 仅 JDK | **每票必须通过**（`mvn test`） |
| 档 2 | 真实容器（`sdvd/server` + `sdvd/steam-service`） | Linux + Docker + Compose V2 + Steam 账号 | 发布前 |
| 档 3 | 桥接 mod 的逻辑单测 | .NET SDK | 相关票 |

## 沙箱环境（档 2 / 档 3 的运行时）

档 2 要跑真实容器。这一节只讲**怎么把沙箱拉起来和弄回去**；基础件（镜像、变量、卷）的
出处见 `docs/adr/0003`（镜像与版本钉死）与 `docs/adr/0008`（Steam 账号）。

### 本机网络限制（实测，2026-10）

这台开发机的 Docker 网络有几处会绊住流程，记录在此以免重复排查：

| 现象 | 原因 | 处置 |
|---|---|---|
| `docker pull` 报 `dial tcp 127.0.0.1:443` | WSL 的 DNS 把 `hub.docker.com` / `registry-1.docker.io` 污染成 `127.0.0.1` | 走加速源，见下 |
| 公共 DNS 也返回假地址 | 链路上有 DNS 劫持（解析结果是 `face:b00c` 段） | 无法用公共 DNS 绕过，只能靠加速源 |
| `api.nuget.org` 超时 100s | 直连不可达 | 用持久化缓存卷命中后离线构建 |

**可用镜像加速源**（各源支持的仓库不同，需按需切换）：

```bash
# 诊断：DNS 是否被污染、哪些加速源在线、哪些镜像拉得到
bash scripts/diagnose-docker-net.sh
# 通过指定源拉取并打回标准名字
MIRROR=docker.1panel.live bash scripts/pull-upstream-images.sh
```

实测结果：`docker.1panel.live` 与 `docker.m.daocloud.io` 均在线，但**加速源普遍不覆盖
`library/*` 与 `sdvd/*` 这类路径**，因而探测结果为「拉不到」时不能据此断定镜像不存在。

**注意**：判断「远程是否可用」时，不能只看 `docker image inspect` —— 本地缓存命中会让
检查假成功。这个坑实际踩过一次。

所有脚本在 `scripts/` 下，**不绑定 WSL**：任意 Linux + Docker 环境都能跑，包括独立主机、
CI runner、云主机。脚本本身只依赖 `bash`（4+）、`docker`（含 `docker compose` V2）、`curl`、`jq`。

```bash
scripts/e2e-up.sh          # 拉起
scripts/e2e-status.sh      # 看状态
scripts/e2e-smoke.sh       # 跑一遍冒烟
scripts/e2e-down.sh        # 收回（默认保留存档）
```

每个脚本都支持 `--help`。输出是中文，带颜色；**没有 TTY 时（CI、重定向到文件）自动降级为纯文本**。

### 前置条件与安装（缺什么脚本会直说）

| 依赖 | 用途 | 缺失时的安装 |
|---|---|---|
| `docker` + 守护进程 | 跑容器 | `curl -fsSL https://get.docker.com | sudo sh -s -- --mirror Aliyun`；再把用户加入 `docker` 组 |
| `docker compose`（V2 子命令） | 编排 | `sudo apt-get install -y docker-compose-v2`；V1 的 `docker-compose` 不算 |
| `curl` | 探测 `/health`、`/status` | `sudo apt-get install -y curl` |
| `jq` | 解析 API JSON | `sudo apt-get install -y jq` |
| `ss` 或 `netstat`（iproute2/net-tools） | 端口冲突检测 | 缺失时脚本降级为「跳过端口检查」并警告 |

内存与磁盘：官方最低 2 GB，推荐 4 GB；磁盘另需 ≥ 2 GB（游戏文件约 1.5 GB）。
`e2e-up.sh` 会在启动前读 `/proc/meminfo`，**3 GB 环境会明确警告但不阻断**；实测占用见文末。

### 日常流程

```bash
# 1. 首次：脚本会自动从 .env.e2e.example 生成 .env.e2e 并提示你改哪里
scripts/e2e-up.sh

# 2. 用专用 Steam 账号跑完整流程（下载游戏 → 加载世界 → 等待 /status 就绪）
#    首次登录可能需要 Steam Guard 验证码：
docker attach stardew-e2e-steam-auth
#    输入验证码（不回显是正常的），离开用 Ctrl+P Ctrl+Q —— 绝不能用 Ctrl+C

# 3. 常看就用：
scripts/e2e-status.sh          # 三层状态
scripts/e2e-smoke.sh --wait 600
```

`e2e-up.sh` 是幂等的：重复执行只核对配置，容器配置真的变了才会重建；项目下多余的容器会被
`--remove-orphans` 收掉。它不会重复创建卷，也不会动已有存档。

### 三层健康判定（与 ADR-0007 对齐）

`e2e-status.sh` 的判据就是插件 `InstanceInfoProvider` 的那三层：

| 层 | 判据 | 失败态 | 退出码 |
|---|---|---|---|
| ① 容器 | `server` 与 `steam-auth` 都在跑，且 healthcheck 不是 `unhealthy` | `DOWN` | 5 |
| ② 服务 | `GET /health` → 200 且 `status=ok` | `STARTING` | 4 |
| ③ 世界 | `GET /status` → `isOnline=true`、`farmName` 非空、`timeOfDay≠0` | `LOADED_NO_WORLD` | 3 |

第 ② 层是「假绿」的守卫：容器起来、API 通了，但存档没加载。**这时面板不能显示正常**，
所以脚本把它单独作为一个状态报出来，并给出下一步。全绿退出码 0，可直接用于 CI 门禁：

```bash
scripts/e2e-status.sh -q       # 只打一行结论
scripts/e2e-status.sh --json   # 机器可读（CI / 其它脚本）
```

### 没有 Steam 账号时也能验证启动流程

**账号只在「下载游戏文件」和「建立联机会话」时需要**，容器编排本身不需要。上游
`sdvd/steam-service` 在没有凭据时也能正常起 HTTP 服务（`/health` 返回 200），
`sdvd/server` 则会阻塞在「等待游戏文件下载完成」——**这正是可以验证的部分**：

```bash
scripts/e2e-up.sh --skip-download
```

> ✅ **2026-12-25 实测确认（`1.5.0-preview.140`）**：`server` 确实会无限等待，
> 日志反复打印 `Still waiting for game files at /data/game...`，容器状态是
> `running / unhealthy`。这**不是故障**：`init_stardew()` 在等
> `.download-manifest-413150` 这个下载完成标记，没有账号就永远等不到。
>
> ⚠️ **旧镜像（`sdvd/server:latest`，2026-01-07 构建）没有这个行为**：它的
> `init_stardew()` 在没有凭据时直接 `Error: Steam credentials are required
> for first-time setup` + `exit 1`，容器退出。也就是说「无账号能验证启动流程」
> 只对**当前发布线**成立。若把镜像换回 `latest`，`--skip-download` 会立刻失败。

它能验证：两个容器被正确创建/启动、healthcheck 生效、`steam-auth` 的 HTTP 侧车可用、
`server` 正确等待它、端口映射与卷挂载与 UID/GID 正确、`.local-e2e/settings` 可写、
断开重来不残留容器或卷。

**它不能验证**：游戏文件下载、世界加载、`/status` 的农场名与时间字段、玩家联机。
这些必须有专用 Steam 账号。脚本在这种情况下会明确报出 `phase=downloading`，而不是假装成功。

### `--skip-download` 下的「四层」可观测结果（实测）

跑通后你会看到这些**预期**现象，不要误判成故障：

| 观测点 | 预期值 | 说明 |
|---|---|---|
| `server` 容器 health | `unhealthy` | 它的 healthcheck 探 `/health`，而 `/health` 此时是 503 |
| `steam-auth` 容器 health | `healthy` | 无账号也能起 HTTP 服务 |
| `GET /status`（带 key） | **200** `{"isOnline":false,"phase":"downloading"}` | 由镜像自带的 phase responder（bash+nc）应答 |
| `GET /health`（带 key） | **503** | phase responder 的设计：mod 未接管前，除 `/status` 外一律 503 |
| `e2e-status.sh` | `DOWN · 容器在跑但未通过健康判定`，退出码 5 | ① 层不过 |
| `e2e-smoke.sh` | 4 项全红 | 正是它该做的事：如实报出世界没加载 |

`/status` 的 key 在容器内是 `API_KEY` 环境变量（`.env.e2e` 留空时脚本会自动生成一个）：

```bash
docker exec stardew-e2e-server bash -c \
  'curl -s -w "\nHTTP %{http_code}\n" -H "Authorization: Bearer ${API_KEY}" http://127.0.0.1:8080/status'
```

想单独验证 `e2e-status.sh` / `e2e-smoke.sh` 的判定逻辑（不碰 Docker、不碰网络）时，
可以用假 API 回放各个相位：

```bash
scripts/e2e-fake-api.sh --phase starting --port 18080 &   # downloading|starting|degraded|loaded
E2E_API_PORT=18080 scripts/e2e-smoke.sh
```

它只是测试桩，不是沙箱的一部分。

### 端口

默认宿主机端口：游戏 `24642/udp`、查询 `27015/udp`、API `8080`、VNC `5800`。
`e2e-up.sh` 在启动前逐个检测，被占用就报错并指出**是谁占着**（含冲突的容器名）。
改 `.env.e2e` 里的 `E2E_*_PORT` 即可换端口；容器内端口是上游写死的，只有宿主机侧可变。

`27015/udp` 最容易撞——LinuxGSM 系列（DST、7DTD 等）默认就占它。

### 停止、重建、丢弃

```bash
scripts/e2e-down.sh            # 停容器、删网络，**保留全部卷**
scripts/e2e-down.sh --rm-run-dir   # 再顺手删 .local-e2e/（渲染产物与 settings）
scripts/e2e-down.sh --purge    # 连存档一起删（不可恢复，交互需再输项目名）
```

存档卷（`stardew-e2e_saves`）默认保留：**存档是玩家的共同财产**，收集器顺手清掉的话
没有办法找回。同理 `game-data`（1.5 GB 游戏文件）与 `steam-session`（登录态）也保留，
下次 `e2e-up.sh` 可以从原处继续，不必重下载、不必重过 Steam Guard。

环境彻底损坏时（容器残留、卷状态异常）：

```bash
scripts/e2e-down.sh --purge --yes   # 只有确认可以丢弃存档时才用
scripts/e2e-up.sh
```

### 换到别的 Linux 环境（不绑定 WSL）

脚本里没有写死任何 WSL 路径。迁移到别的机器上只需要：

1. **把仓库 clone 到该机器**（或在 CI 里 checkout）。不要依赖 `/mnt/d` 这类 WSL 挂载路径
   做 bind mount —— Docker 守护进程看不到宿主机的 Windows 盘符，只有 WSL 里的（集成）Docker
   才有 `/mnt/c` 之类。`.local-e2e/` 就在仓库里，随仓库走即可。
2. 装齐上表里的四个依赖，确认 `docker info` 能连通守护进程。
3. `cp .env.e2e.example .env.e2e` 后填 Steam 账号（或用 CI secret 注入，见下）。
4. `scripts/e2e-up.sh`。

需要改的只有 `.env.e2e`。脚本会用 `docker compose config` 能接受的写法渲染一份
`.local-e2e/docker-compose.e2e.yml`，所以不需要在各环境里各自手改 compose 文件。

**CI / 无人值守环境**：

```bash
# 凭据从 CI secret 注入，不落盘（覆盖 .env.e2e 里的同名项）
export E2E_STEAM_USERNAME=... E2E_STEAM_PASSWORD=... E2E_API_KEY=...
scripts/e2e-up.sh --no-pull --timeout 1800
scripts/e2e-smoke.sh
```

CI 里的状态门禁直接用退出码：`0` 全绿、`3` 世界未加载、`4` 启动中、`5` 容器不在跑。

**Rootless Docker**：把 `.env.e2e` 的 `E2E_UID`/`E2E_GID` 都设为 `0`（rootless 下容器内 0 即宿主用户）。
普通用户不填即可，脚本取 `id -u` / `id -g`。

### 沙箱与生产部署的差异

沙箱只起 `server` 与 `steam-auth`，**不起** `discord-bot` 与 `proxy`（`caddy`）：

- 它们需要额外的凭据/域名，与档 2 的验收目标无关；
- `proxy` 会占用 80/443，容易和主机上别的服务打架。

沙箱的容器名与卷名都带项目前缀（`stardew-e2e-*`），不会和别的 Compose 项目里的
`sdvd-server`、`saves` 之类撞名。改 `E2E_PROJECT` 就等于另起一套互不干扰的沙箱。

### 故障速查

| 现象 | 先看 | 常见原因 |
|---|---|---|
| `e2e-status.sh` 报 `DOWN` | `docker ps -a --filter name=^stardew-e2e-` | 项目名不匹配 / 容器已退出 |
| 报 `STARTING` 很久 | `docker logs -f stardew-e2e-steam-auth` | 正在下载（1.5 GB）/ 等待 Steam Guard |
| 报 `LOADED_NO_WORLD` | `docker logs --tail 120 stardew-e2e-server \| grep -iE 'save\|farm\|load'` | 存档未生成或损坏；`/health` 的 `isFrozen` 可确认是否卡住 |
| `e2e-up.sh` 说端口冲突 | 输出里会给占用者与容器名 | 改 `.env.e2e` 的端口，或停掉占用者 |
| 上游退出码 1 且日志提 `API_KEY` | `docker logs stardew-e2e-server` | 上游要求「API 开时必须有关键字」；`.env.e2e` 留空时脚本会自动塞本地占位 key |
| `.local-e2e/` 下的文件属 root | `ls -ln .local-e2e` | `E2E_UID`/`E2E_GID` 与当前用户不一致 |

### 实测记录

| 环境 | 日期 | 结论 |
|---|---|---|
| WSL2 Ubuntu 22.04 / Docker 29.1.3 / Compose 2.40.3 / 3.8 GB 内存 | 2026-10-22 | 前置检查、配置渲染、端口冲突检测、三层状态与冒烟判定的**脚本逻辑**已实测通过（用 `e2e-fake-api.sh` 回放各相位）。**未实拉镜像**（1.5 GB），容器资源占用留待首次真实运行补记到本表。 |
| WSL2 Ubuntu 22.04 / Docker 29.1.3 / 8 GB 内存 | 2026-12-24 | **镜像已真实拉取**（走 `docker.1panel.live`）：`sdvd/steam-service:preview` 242 MB。`sdvd/server:latest` 1.68 GB 也拉到，但实测其为 2026-01-07 构建的旧发布线，与 steam-service 不配套，**未用于运行**。配对版本 `1.5.0-preview.140` 正在拉取。**compose 渲染与 `docker compose config` 校验已通过**。`steam-service` 单独起容器实测 `/health` 返回 200 且自带 healthy 状态。 |

### 本轮实测暴露并修复的问题（2026-12-24）

这几条都是**只看源码/文档永远发现不了**的，记录在此以免复发：

1. **`steam-service` 没有 `latest` 标签** —— 上游 compose 用同一个 `${IMAGE_VERSION}`
   给两个仓库打标签，`IMAGE_VERSION=latest` 时侧车必然 `manifest unknown`。
   部署模板原先默认 `latest`，等于「按默认值部署必然失败」。已改为配对版本标签。
2. **`latest` 与 `preview` 是两条相隔 8 个月的发布线** —— 只修「没有 latest」还不够，
   必须两侧同版本。已在部署模板、`.env.e2e.example`、渲染脚本里统一钉到
   `1.5.0-preview.140`，并在渲染脚本里**硬拒绝** `latest`。
3. **`steam-service` 的 healthcheck 不要自己写，用镜像自带的** —— 镜像内置
   `dotnet SteamService.dll healthcheck`（`--help` 里**看不到**这个子命令，但它确实存在）。
   而该镜像里**没有 curl / wget / nc / busybox**（只有 dotnet 与 bash），
   所以任何 `curl -fsS .../health` 形式的探活都会让容器永远 unhealthy。
   实测：用镜像自带 healthcheck，容器 6 秒转 healthy；改用 curl 则直接 exec 失败。
   compose 里因此**不覆盖** healthcheck，只留注释说明。
4. **沙箱 compose 的 steam-auth 用了 server 镜像** —— `PLACEHOLDER_SERVER_IMAGE`
   被两个服务共用，steam-auth 实际跑的是游戏服务端镜像。已拆成
   `PLACEHOLDER_STEAM_IMAGE`。

## 已知环境坑

- **WSL 默认内存 3GB**，跑两个容器偏紧。档 2 实测占用应记录在此，作为用户最低配置建议的依据。
- **WSL 里的 Node 是 v12**，前端构建需要 18+，需自行安装。
- **WSL 里没有 JDK/.NET SDK**，需要单独安装或在宿主机构建后拷贝产物。
