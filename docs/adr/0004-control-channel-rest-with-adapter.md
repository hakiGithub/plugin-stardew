# ADR-0004: 控制通道 — REST 为主，adapter 隔离上游

日期：2026-10-21 · 状态：已接受（待 ADR-0009 补充：REST 覆盖度核实后决定是否保留 CLI 通道）

## 背景

平台同类先例 plugin-dst（饥荒）的控制通道是 `docker exec tmux send-keys` + 日志解析（其 ADR-0002），因为 **DST 没有 RCON**。星露谷同样没有 RCON，直觉是抄同一条路。

但 JunimoServer 提供了**结构化的 HTTP REST API**（`API_ENABLED` / `API_PORT` / `API_KEY` Bearer），文档声明覆盖：服务状态、玩家列表、farmhand 槽位、设置读写、小屋状态、游戏内时间控制、备份、`/ws` 聊天。这比「往控制台打字 + 正则解析日志」可靠一个量级——后者正是 puppy 的脆弱点（§5.4 的 `/proc/<pid>/fd/0` 注入、issue #6 的 EACCES、§7.2 的日志格式依赖）。

## 决策

1. **主通道 = JunimoServer REST API**。所有能经 REST 完成的读写都走 REST。
2. **隔离层**：插件内部定义 `StardewGameClient` 接口（`getStatus()` / `listPlayers()` / `sendCommand()` / `createBackup()` / `restoreBackup()` / `saveNow()` 等业务语义方法），底层实现为 `JunimoRestAdapter`。**业务代码只依赖接口，不直接拼 HTTP**。
   - 目的：上游改 API 时只改一个 adapter；同时让业务层可单测（mock 接口，不起容器）。
3. **残留通道 = `attach-cli`（tmux send-keys）**。仅当 REST 确实覆盖不到时启用（如需要向 SMAPI 控制台发送任意命令、或人工介入节日卡死）。此时代码形态与 plugin-dst 的 ADR-0002 同构：`FileAccessService.executeCommand(hostId, "docker exec ... tmux send-keys ...", timeoutMs)`。
4. **不使用的通道**：`/proc/<pid>/fd/0` 写 stdin（puppy 的做法，脆弱且有 EACCES 历史）、自建 RCON 连接（星露谷无 RCON）。

## 后果

- 优点：结构化数据、有回执、无日志正则依赖；业务层可测试。
- 代价：**接受上游耦合**——已在决策 2 加了 adapter 隔离层作为缓解。
- 风险：`API_KEY` 的生成与存储未定（待 ADR-0010）。

## 备选方案（否决）

- **完全照抄 plugin-dst 的 tmux + 日志解析**：否决。星露谷有更好的现成通道，照抄等于主动选择脆弱方案。
- **完全不用 REST，只走 CLI**：否决。会丢掉结构化状态与玩家数据，且命令无回执。

## 相关

- ADR-0009：REST 覆盖度核实结果（决定决策 3 是否真的需要）。
- `docs/research/2026-10-21-smapi-server-control-channel.md`：通道一手证据。
