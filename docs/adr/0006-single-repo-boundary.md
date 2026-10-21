# ADR-0006: 项目边界 — 单仓库（后端 + 前端 + 文档）

日期：2026-10-21 · 状态：已接受

## 背景

工作区 `D:\program\ai\plugin-stardew` 起步为空。原议题是「一个仓库装三样（Java + Vue + 镜像定义）还是插件与镜像分仓」。

依据 ADR-0001/0003，**镜像定义不再由本项目持有**（用上游 `sdvd/server`）。所以问题简化为「插件后端与前端是否分仓」。

## 决策

**单仓库，两样**：

```
plugin-stardew/
├── pom.xml                 # Maven 模块
├── src/main/java/...       # Java 后端（PF4J 插件）
├── src/main/resources/
│   ├── ui/                 # 前端构建产物（打包进 jar）
│   └── plugin.properties
├── frontend/               # Vue3 + Vite（Wujie 子应用）
├── docs/
│   ├── adr/                # 本目录
│   ├── agents/             # 工程技能配置
│   └── research/           # 一手证据
├── .scratch/               # 本地 markdown issue tracker
├── CONTEXT.md
└── AGENTS.md
```

**`image/` 目录不建**——见 ADR-0003。

## 后果

- 与 `plugin-dst` 的既有布局一致（后端 + 前端 + docs 同居），团队无需适应新结构。
- 避免了「插件版本 ↔ 镜像版本」这一额外的跨仓契约（镜像版本改由 ADR-0003 的兼容矩阵管理）。
- 若将来确需自建镜像（上游停更），再拆独立仓库不迟。

## 备选方案（否决）

- **插件 / 镜像双仓**：否决。镜像不由我们维护了，分仓只留下空壳。
