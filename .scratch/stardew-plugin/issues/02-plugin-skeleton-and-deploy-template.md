# 02 — 插件骨架与部署模板

**What to build:** 平台里能搜到「星露谷」，在部署向导里选它、填 Steam 账号、点确认，就得到一个正在启动的无头星露谷实例；同时插件自身能被平台加载，manifest 与声明的菜单都能被读到。

这是最小可演示垂直切片：**从「平台没有星露谷」到「平台能创建星露谷实例」**。此时菜单点进去可以是空页，但菜单本身必须出现——菜单不出现说明扩展点没接上。

**Blocked by:** None — can start immediately

**Status:** ready-for-agent

- [x] 插件以单 JAR 形态被平台加载，状态为 STARTED
- [x] manifest 接口返回正确清单，包含由 `getMenus()` 声明的五项菜单
- [x] 部署向导中出现星露谷选项，且只提供 `docker-compose` 一种部署方式
- [x] 部署模板包含 `sdvd/server` 与 `sdvd/steam-service` 两个服务，端口与卷按 ADR-0002 声明
- [x] 变量表包含 Steam 账号、API_KEY（密码型、必填、隐藏）、游戏端口、查询端口、VNC 口令、镜像版本
- [x] 镜像版本默认是具体标签而非 `latest`
- [x] 部署模板**不含** `ALLOW_INSECURE_SETUP`
- [x] 部署向导中对 Steam 账号显示「必须使用专用账号」的警告文案
- [x] 五个菜单项点击后前端子应用能加载（内容可为空壳），路由 path 与 `getMenus()` 声明完全一致
- [x] 所有控制器路径以 `/api/plugin/stardew/` 开头，且不与既有插件冲突
- [x] 插件热部署后菜单与 manifest 立即生效，不需要重启平台

**Notes:** 路由对齐是本仓库最高频的白屏原因，请让「菜单 path」与「前端路由 path」由同一个常量驱动，而不是两处手写。
