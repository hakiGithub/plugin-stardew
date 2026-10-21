# ADR-0001: 项目范围与参考实现的关系

日期：2026-10-21 · 状态：已接受

## 背景

用户提供了 `puppy-stardew-server` 的完整代码级分析（569 行，含 §6 六项高危安全问题、§7 文档漂移与死代码、§10 已知限制）。直觉做法是「把 puppy 移植成 GamePlatform 插件」。但同一时期发现 **JunimoServer**（`stardew-valley-dedicated-server/server`，MIT，369★）已经是一个成熟得多的同类实现：官方 Docker 镜像、steam-auth 侧车、HTTP API + WS、自动备份、tmux 控制台、reverse-proxy 方案、版本与 SMAPI 4.5.2 / 游戏 1.6.15 对齐。

## 决策

1. **本项目 = GamePlatform 插件（`plugin-stardew`），不是 puppy 的移植。**
2. **运行时依赖 JunimoServer 的上游镜像**（`sdvd/server`），不自建镜像、不 fork 上游。
3. **puppy-stardew-server 仅作参考实现与反例库**，不进入运行路径。它提供的是：
   - 值得抄的：无头 GUI 自动化的分层思路（§4）、Steam Guard 的 stdin+tty+attach 通道（§4.7）。
   - 必须避开的：§6 的六项高危（重复实现的安全边界、路由层鉴权遗漏、明文回显凭据）、§7 的文档漂移、§7.2 的死代码堆、§10 的「假绿」healthcheck。
4. **本项目自建的部分只有**：`stardew.yml` 部署模板（经 `getDeployConfigs()` 提供）+ 插件后端（Java）+ 插件前端（Vue3）。

## 后果

- 优点：工作量从「重写一个无头游戏服务器」压缩到「平台适配」。上游的 Steam 登录态保活、备份、VNC、API 都不需要自研。
- 代价：**耦合上游**。上游改 API 或停更会波及我们（缓解见 ADR-0004 的 adapter 隔离层）。
- 代价：**版本必须钉死而非浮动**（ADR-0006）。

## 备选方案（否决）

- **移植 puppy**：否决。它的核心价值（分层无头自动化）已被 JunimoServer 更好地实现，移植等于重写，且会继承它的安全债。
- **自研镜像 + 自己写 entrypoint**：否决。见 ADR-0001 决策 2；这意味着自己维护 steam-auth 侧车、SMAPI 版本、备份，等于重造 JunimoServer。
