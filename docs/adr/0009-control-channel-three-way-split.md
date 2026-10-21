# ADR-0009: 控制通道三分法 — REST / bridge mod / exec-file

日期：2026-10-21 · 状态：已接受 · **修订 ADR-0004**

## 背景

ADR-0004 假定「REST 为主 + tmux send-keys 兜底」。一手核实（`docs/research/2026-10-21-junimoserver-rest-coverage.md`，源码 commit `4e4e4eb`，mod 1.4.1）给出三处硬缺口，且 tmux 假设本身是错的。

**26 条生产路由（25 HTTP + WS `/ws`）覆盖良好**：`/status`（世界是否加载、日期时间、TPS、是否暂停）、`/players`、`/farmhands`、`/stats`、`/settings`（只读）、`POST /time`、`/clock-speed`、`POST /reload`、`POST /newgame`、`DELETE /farmhands`、WS `chat_send`。另有 31 条 `/test/*` 被 `Env.IsTest` 门禁，生产返回 404（`ApiService.cs:2198-2207`）。

**三类缺口**：
1. **上游只有聊天命令、连控制台命令都不是**：踢人/封禁/解封（`!kick`/`!ban`/`!unban`）、节日与事件卡死介入（`!event`，`AlwaysOnFestivals.cs:83-88`）。**REST、FIFO、tmux 全都调不到**。
2. **无 REST，但可由容器外解决**：备份的创建/列表/恢复、mod 上传删除、改设置（改 `server-settings.json` + `POST /reload`）、优雅启停、读日志。
3. **可由 SMAPI 控制台命令解决**：`saves import`、`cabins migrate`、`farmhand release/rebind`。

**tmux 假设被推翻**：`attach-cli` 本身就是往 FIFO 追加一行；FIFO 与 tmux 等价，且 **tmux 非必需**。

## 决策：按能力分三条通道

| 通道 | 承载 | 用于 |
|---|---|---|
| **① 上游 REST**（`Authorization: Bearer <API_KEY>`） | 只读状态 + 已有写端点 | 概览、玩家读、时间控制、settings 读、`/reload`、新档、farmhand 删槽、WS 聊天 |
| **② `stardew-platform-bridge` 自研 mod** | 见 ADR-0010 | 踢人、封禁/解封、事件介入、强制存档、备份创建/列表/恢复 |
| **③ `FileAccessService.executeCommand` / `InstanceFileService`** | 容器外文件与命令 | 改 `server-settings.json`、mod 文件投放、备份大文件传输、启停、日志读取、FIFO 追加（受限命令） |

**明确不做**：tmux 会话管理（FIFO 等价）、`/proc/<pid>/fd/0` 直写（puppy 的脆弱做法）、自建 RCON（星露谷无 RCON）。

**通道 ③ 的 FIFO 追加受 ADR-0008 白名单约束**——不在白名单内的命令不下发。

## 隔离层不变

ADR-0004 的 `StardewGameClient` 接口继续作为唯一业务入口，其下有**三个 adapter**：`JunimoRestAdapter`、`PlatformBridgeAdapter`、`ContainerExecAdapter`。业务代码不知通道差异。

## 后果

- 平台不再依赖「日志正则解析」这条 puppy 式的脆弱路径；能力缺口用**结构化端点**补，而不是用更脆的注入补。
- 代价：引入自研 mod（ADR-0010），并承担 SMAPI 版本绑定。
- 修正了一个会导致返工的错误前提：不必在容器内维护 tmux socket 名与用户（plugin-dst 的 ADR-0002 为此做过 `-u linuxgsm` + `-L <socket>` 的实测修正——我们绕开了整类问题）。
