# ADR-0010: 自研 `stardew-platform-bridge` mod

日期：2026-10-21 · 状态：已接受 · **部分推翻 ADR-0001**

## 背景

ADR-0001 的立场是「不自建镜像、不 fork 上游、运行时只依赖上游」。一手核实发现该立场**无法覆盖三类能力**：踢人/封禁/事件介入（上游只有**游戏内聊天命令**，外部任何通道都调不到）、备份（无 REST 端点）、强制存档（`/test/force_save` 生产 404）。

若不补，一期 5 项菜单里**玩家页半残、存档与备份页没有编排能力**（ADR-0005 的前提被推翻）。

研究给出的最小成本路径：SMAPI mod 运行在**同一个游戏进程内**，因此第二个 mod 完全可以复用上游的实现体。

## 决策

1. **自研一个 SMAPI mod：`stardew-platform-bridge`**，在 mod 内开**独立的** `HttpListener`（不与上游 8080 抢端口，默认 `8081`），**只绑定 `127.0.0.1`**，鉴权复用同一 `API_KEY`。
2. **端点集（复用上游实现体，不重写逻辑）**：

   | 端点 | 复用来源 |
   |---|---|
   | `POST /platform/kick` | 上游 `KickCommand.cs` |
   | `POST /platform/ban`、`DELETE /platform/ban` | 上游 `BanCommand.cs` |
   | `POST /platform/event` | 上游 `AlwaysOnFestivals.StartEventCommand` |
   | `POST /platform/save` | 上游 `SaveNow.TrySave` |
   | `POST /platform/backup`、`GET /platform/backup`、`POST /platform/backup/restore` | 进程内打包/还原存档目录 |

3. **写操作一律经 `GameThreadDispatcher` 排到 `UpdateTicked`**（照上游做法；星露谷 API 非线程安全）。
4. **投放方式**：编译产物 `dll` 作为插件 jar 的资源；插件在实例首次配置时经 `InstanceFileService` 写入游戏 `Mods/` 目录，并提示需重启实例生效。
5. **版本绑定**：SMAPI 4.5.2 / 星露谷 1.6.15，登记进 ADR-0003 的兼容矩阵。**mod 与插件版本必须同步发布**。
6. **不 fork 上游**：bridge 是**独立 mod**，不改动上游源码，只调用其公开可访问的实现。

## 后果（必须承认的代价）

- **仓库引入第二套工具链**：`.NET 6` + SMAPI 构建依赖（见 ADR-0012 的边界修订）。
- **ADR-0001 的「零自研游戏侧代码」立场不再成立**——本 ADR 明确将其范围收窄为「**不自建镜像、不 fork 上游**」，允许一个薄 mod。
- 游戏或 SMAPI 大版本升级时，bridge mod 需要跟进；跟进失败时**三项能力降级**（回退为「提示用户去 VNC / 游戏内操作」），不影响其余功能。
- **无先例**：兄弟插件 `plugin-dst` / `plugin-7dtd` / `plugin-dnf-tw` 均不含游戏侧源码（dst 用 JVM 内嵌 luaj 解释 Lua，而非携带 `.lua`）。本插件是第一例，需自行确立构建与发布约定。

## 备选方案（否决）

- **A. 不做 mod，接受三项能力缺失**：否决。存档是「所有玩家的共同财产」，无备份编排的面板在运维价值上不成立。
- **D. 只做 kick/ban/event/save，备份走容器外 `docker exec tar`**：否决。备份包格式与上游存档目录的兼容性需要进程内知识，容器外 tar 容易打包出不一致的状态。
- **直接 fork 上游补端点**：否决。维护成本远高于一个独立薄 mod，且丢掉上游更新。
