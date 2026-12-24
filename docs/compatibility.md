# 兼容矩阵

插件、桥接 mod、上游镜像与游戏版本之间的对应关系必须显式记录（ADR-0003）。**版本必须可声明，不能浮动。**

## 当前基线（2026-12-24 用真实镜像实测）

| 插件版本 | 桥接 mod | 上游镜像 | 游戏版本 | SMAPI | 状态 |
|---|---|---|---|---|---|
| 1.0.0 | 0.1.0（仅语法层编译通过，未在真实实例验证） | `sdvd/server:1.5.0-preview.140` | 由 `steamcmd app_update 413150` 下载，**未固定** | 见下方「SMAPI 版本」 | 开发中 |

镜像内 JunimoServer mod 版本 **1.2.0**（`/data/Mods/JunimoServer/manifest.json`）。

> ⚠️ **`sdvd/server:latest` 不是当前发布线。** 实测该标签的镜像构建于 **2026-01-07**，
> 而 `sdvd/steam-service:preview`（= 1.5.0-preview.140）构建于 **2026-09-21**。
> 两者相差 8 个月，属于不同的发布世代，**放在一起跑会不兼容**。
> 这正是下面「两个服务必须用同一版本标签」规则的由来。

### SMAPI 版本

两条线的 SMAPI **完全不同**，这本身就是必须钉版本的理由：

| 镜像 | SMAPI | 来源 | 构建日期 |
|---|---|---|---|
| `sdvd/server:latest` | **4.1.10** | 环境变量 `SMAPI_VERSION`，启动时联网下载 | 2026-01-07 |
| `sdvd/server:1.5.0-preview.140` | **4.5.2** | 镜像自带 `/opt/smapi/BUILD_ID` = `4.5.2-ec5447482be0` | 2026-09-21 |

> **结论：本项目按 `4.5.2` 对齐是对的**，但只有钉到当前发布线才成立。
> 早期版本的 `compatibility.md` 写「4.5.2」时并没有验证过——它恰好对了，
> 因为当时**没人真的跑过镜像**。现在的值是实测的。
> `bridge/stardew-platform-bridge.csproj` 按 net6.0 + SMAPI 4.5.x 编译，与此一致。

### 目录布局（实测，两代镜像不同）

| 项 | `latest`（旧，2026-01-07） | `1.5.0-preview.140`（当前） |
|---|---|---|
| 游戏目录 `GAME_DEST_DIR` | `/data/Stardew` | **`/data/game`** |
| 用户模组目录 | `/data/Stardew/Mods` | **`/data/game/Mods`** |
| 模组暂存区（每次启动清空重建） | `/data/Mods` | `/data/Mods`（未变） |
| 游戏下载方 | `server` 自己用 steamcmd 下载 | **`steam-auth` 下载，server 等标记文件** |
| 下载完成标记 | 无 | `/data/game/.download-manifest-413150` |

插件代码按**当前发布线**写死：`StardewModService.MODS_DIR = "game/Mods"`
（相对 `workingDir=/data`），部署模板的卷也挂 `/data/game`。
**换回旧镜像会让模组页与存档路径全部失效。**

> ⚠️ 上一版本表写「游戏 1.6.15 / SMAPI 4.5.2」是**错的** —— 那是照抄 JunimoServer README
> 徽章的推断值，不是本镜像的实际值。实测环境变量为 `SMAPI_VERSION=4.1.10`。
> 游戏版本由 steamcmd 在首次启动时下载，镜像里**没有**固定，因此无法只从镜像声明。

## ✅ 关于镜像标签：上游确实发版本标签（推翻旧结论）

上一版本节写「上游不发版本号标签，只能用 `latest`」，**这个结论是错的**。2026-12-24
直连 Docker Hub v2 API 拉到了完整标签列表（不再受本机 DNS 污染影响，走 registry API 的 token 流程即可）：

| 仓库 | 标签总数 | 非 preview 标签 | 共有标签 |
|---|---|---|---|
| `sdvd/server` | 115 | `latest` | — |
| `sdvd/steam-service` | 142 | **无**（只有 `preview` 与 `X.Y.Z-preview.N`） | 110 |

**关键事实：`sdvd/steam-service` 没有 `latest` 标签。**

这意味着上游 `docker-compose.yml` 里
`image: sdvd/steam-service:${IMAGE_VERSION:-latest}` 在 `IMAGE_VERSION=latest` 时
**steam-auth 侧车必然拉取失败**（`manifest unknown`）。本地实测已复现：

```
Error response from daemon: manifest for docker.1panel.live/sdvd/steam-service:latest not found
```

### 当前处置（已修正）

1. **两个服务必须用同一个具体版本标签**，例如 `1.5.0-preview.140`。
   两仓库共有 109 个可解析的 `X.Y.Z-preview.N` 标签，最高为 `1.5.0-preview.140`。
2. **不要用字面量 `preview` 做配对基准**：它在两个仓库里都存在，但 `server:preview`
   与 `steam-service:preview` 未必是同一版本（`latest` 与 `preview` 更是两条相隔 8 个月的线）。
   它只适合「随便跑一个 E2E」，不适合作为发布基线。
3. 存档迁移风险仍由插件侧备份能力兜底（票 10），但这不再是「因为没有标签可钉」。

### 可复现的探测方法

本机 WSL 的 DNS 把 `hub.docker.com` / `registry-1.docker.io` 污染到 `127.0.0.1`，
但 **Docker Hub v2 API 的 token 流程可以正常工作**，因此不必再靠加速源逐个试拉：

```bash
# 1. 取匿名 token
token=$(curl -s "https://auth.docker.io/token?service=registry.docker.io&scope=repository:sdvd/server:pull" \
        | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
# 2. 列标签
curl -s -H "Authorization: Bearer $token" https://registry-1.docker.io/v2/sdvd/server/tags/list
```

> 注意：早期版本本文件提到的 `scripts/query-dockerhub-tags.sh` **并不存在**，已改为上面的内联命令。

### 镜像拉取（本机实测）

直连 registry 仍不可用，需走加速源。实测可用：

```bash
MIRROR=docker.1panel.live   # 唯一同时覆盖 sdvd/server 与 sdvd/steam-service 的源
bash scripts/pull-upstream-images.sh
```

`docker.m.daocloud.io` 对 `sdvd/*` 不可用。`mcr.microsoft.com/dotnet/sdk:6.0` 在所有已测加速源上均拉不到 ——
因此 bridge 的 Docker 版桩编译脚本（`scripts/verify-bridge-compile.sh`）在本机不可用，
改用宿主 dotnet 版 `scripts/verify-bridge-compile-host.ps1`。

## 规则

1. **部署模板的 `IMAGE_VERSION` 默认 `preview`**（见上）；用户可显式改成共有标签或上游发布版本号。
2. **插件与桥接 mod 必须同步发布**。两者之间存在 HTTP 端点契约，跨版本组合未经验证。
3. **升级由用户确认**。插件可以提示有新版本，但不自动升级。
4. 上游镜像发布新版本后，需先在档 2 环境实测（启动、世界加载、备份恢复、踢人），通过后再更新本表的「状态」列。

## 升级时的检查项

- [ ] 上游 26 条 REST 路由是否有删除或字段更名（桩服务的响应夹具会红）
- [ ] 桥接 mod 复用的上游实现体（踢人、封禁、事件、存档）签名是否变化
- [ ] 存档目录结构与文件命名是否变化
- [ ] **SMAPI 版本是否变化**（镜像 `SMAPI_VERSION` 环境变量；桥接 mod 需重新编译）
- [ ] 上游 `API_KEY` 的鉴权 header 形式是否变化
- [ ] **实测目录约定**：`GAME_DEST_DIR` 与 SMAPI 的 mods 路径（见 ADR-0002 修订）
- [ ] **两镜像标签是否仍有交集**（见上方「标签」一节，`latest` 不是一个可共用的值）
