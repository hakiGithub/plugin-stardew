# ADR-0007: gameCode 与「假绿」三级健康判定

日期：2026-10-21 · 状态：已接受

## 背景

两件事在同一条 ADR 里，因为它们都由「实例状态如何被表达」驱动。

**其一，gameCode 命名**：兄弟插件用 LinuxGSM 简称（`plugin-dst` → `dst`，`plugin-7dtd` → `sdtd`）。星露谷不在 LinuxGSM 名单里，没有可依的简称。

**其二，健康判定的教训**：puppy 的 healthcheck 只 `pgrep` 进程，于是**容器起来了但联机层没初始化**时，面板仍显示 healthy——即「假绿」。这是它 README 自己承认、`KNOWN_ISSUES.md:40-97` 记录的限制。

## 决策

### gameCode

定为 **`stardew`**。理由：够短、够明确、不会与未来可能出现的 `sdtd`（7 Days to Die）混淆。`plugin.id=plugin-stardew`，`plugin.basePackage=com.gameplatform.plugin.stardew`。

### 三级健康判定

`InstanceInfoProvider` 与概览页共用同一套判定，**三级全过才是 GREEN**：

| 级别 | 判据 | 失败态 |
|---|---|---|
| ① 进程 | 容器/进程存在 | `DOWN` |
| ② 服务 | JunimoServer `/health` 返回 OK | `STARTING` |
| ③ 世界 | `/status` 中世界名与游戏内时间非空（=存档已加载） | **`LOADED_NO_WORLD`（近似假绿）** |

第 ③ 级是核心：它把 puppy 的「假绿」显式化为一个**独立的、可见的状态**，前端给一键「重新加载存档」按钮（走 REST 或 `attach-cli` 兜底）。

## 后果

- 「假绿」从沉默的显示错误变成可操作的告警。
- 玩家数上报（`InstanceInfoProvider`）只在 ③ 通过时才报真实值，否则返回 `null`，避免平台侧显示「0 人在线」这种同样误导的信息。

## 备选方案（否决）

- `sdv`：与 SDVD（JunimoServer 的镜像组织名）视觉相近，易混。
- `stardewvalley`：过长，且平台路径常量里会显得笨重。
- 只做 ①②两级：否决，正是 puppy 的错误。
