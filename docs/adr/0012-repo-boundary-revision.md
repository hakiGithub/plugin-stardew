# ADR-0012: 仓库边界修订 — 引入 bridge 目录与双工具链

日期：2026-10-21 · 状态：已接受 · **修订 ADR-0006**

## 背景

ADR-0006 定的边界是「单仓库两样：`src/`（Java）+ `frontend/`（Vue3），不建 `image/`」。ADR-0010 决定自研 `stardew-platform-bridge` SMAPI mod，仓库因此多出**第三套工具链（.NET 6）**。

核实结果：`plugin-dst` / `plugin-7dtd` / `plugin-dnf-tw` **均不含游戏侧源码**——dst 处理游戏内 Lua 的方式是 JVM 内嵌 luaj，而不是携带 `.lua` 文件。本插件是插件家族里第一个带游戏侧编译产物的。

## 决策

```
plugin-stardew/
├── pom.xml
├── src/main/java/...              # Java 后端（PF4J 插件）
├── src/main/resources/
│   ├── ui/                        # 前端构建产物
│   ├── plugin.properties
│   └── mods/stardew-platform-bridge/   # bridge mod 的 dll + manifest.json（随 jar 投放）
├── frontend/                      # Vue3 + Vite
├── bridge/                        # C# SMAPI mod（独立 .csproj，.NET 6）
├── docs/{adr,research,agents,compatibility.md}
├── .scratch/
├── CONTEXT.md
└── AGENTS.md
```

要点：

1. **`bridge/` 是独立构建单元**，有自己的 `.csproj`，**不被 Maven 聚合**——Java 与 C# 的构建生命周期不同，强行统一会让 CI 脆弱。构建顺序在 `docs/build.md` 里以文档形式约束（先 `dotnet publish bridge` → 产物拷进 `src/main/resources/mods/` → 再 `mvn package`）。
2. **`src/main/resources/mods/` 只放编译产物**（dll + `manifest.json`），不放 `.pdb`——puppy 把 `.pdb` 提交进仓库被列为仓库卫生问题（其分析 §7.3）。
3. **`.work/`（上游仓库快照）永久 gitignore**：它是一次性证据，不是依赖。
4. **版本三元组同发布**：`plugin.version` ↔ `bridge` mod 版本 ↔ 上游镜像版本，登记在 `docs/compatibility.md`（ADR-0003）。

## 后果

- 构建需要 JDK + .NET SDK + Node 三套，本地开发门槛上升；用 `docs/build.md` + 脚本（`scripts/build-bridge.sh`）压低它。
- 收益：bridge 的源码与它的 Java 调用方同仓，改端点时**一次提交同时改两侧**，这是分仓最痛的地方。

## 备选方案（否决）

- **bridge 独立仓库**：否决。端点契约横跨两侧，分仓会把每次改动变成两次提交 + 一个跨仓版本契约。
- **用 Maven 插件（`exec-maven-plugin`）串起 dotnet 构建**：暂不采用。平台环境是否装有 .NET SDK 未知，构建可复现性差；先以文档约束，若 CI 需要再评估。
