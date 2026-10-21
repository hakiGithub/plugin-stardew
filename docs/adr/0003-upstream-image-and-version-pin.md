# ADR-0003: 使用上游镜像并钉死版本

日期：2026-10-21 · 状态：已接受

## 背景

原议题「镜像从哪来」有三个选项：自建推 registry、本地 build、用 ubuntu 基础镜像自己装。核实 JunimoServer 后发现它有官方 Docker Hub 镜像 `sdvd/server`，且 `docker-compose.yml` 里 `image: sdvd/server:${IMAGE_VERSION:-latest}`。同时，星露谷**存档格式跨版本有迁移风险**（1.6 的存档 XML 结构变动过），`latest` 会在用户不知情时把存档带上新版本，且回退困难。

## 决策

1. **镜像坐标**：`sdvd/server`（主）+ `sdvd/steam-service`（Steam 登录态侧车）。
2. **版本钉死**：部署模板里的 `IMAGE_VERSION` 默认写**具体版本标签**，不用 `latest`。`latest` 只作为显式选项给愿意承担风险的用户。
3. **兼容矩阵**：插件维护「插件版本 ↔ 镜像版本 ↔ 游戏版本 ↔ SMAPI 版本」的对照表，写在 `docs/compatibility.md`。当前基线：游戏 1.6.15 / SMAPI 4.5.2（对齐 JunimoServer README 徽章）。
4. **升级由用户确认**：插件可提示有新版本，但不自动升级。

## 后果

- 存档迁移是可控的、可回退的。
- 响应了 puppy 分析 §7.1 的教训：**版本必须可声明，不能浮动**。
- 代价：需要人工跟进上游 release，维护兼容矩阵。

## 备选方案（否决）

- 跟 `latest`：否决，理由如上。
- 自建镜像推自有 registry：否决。这会让我们承担 JunimoServer 的全部维护面（steam-auth、SMAPI 版本、备份），而这些正是它已解决得比 puppy 好的部分。
