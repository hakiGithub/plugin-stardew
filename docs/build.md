# 构建与测试

本仓库有三套工具链。它们的构建生命周期互不相同，**不要试图用一个命令串起全部**。

| 工具链 | 用途 | 版本 |
|---|---|---|
| JDK | 插件后端（PF4J 插件 JAR） | 17+ |
| Maven | 后端打包 | 3.9+ |
| Node | 前端子应用（Vue 3 + Vite） | 18+（WSL 自带的 12 太旧） |
| .NET SDK | 桥接 mod（C# SMAPI 插件） | 6.0（票 06/07 起需要） |

## 一次性准备：安装平台 SDK 到本地仓库

插件以独立仓库形态构建（无平台父 pom），因此**必须先**把平台的 `api` 与 `plugin` 两个模块装进本地 Maven 仓库，否则 `provided` 依赖解析不到。

```bash
cd <平台仓库>/backend
mvn -pl api,plugin install -DskipTests
```

安装后本地仓库（本机为 `D:\dev\maven_repo`）应出现 `com/gameplatform/game-platform-api` 与 `game-platform-plugin`。

> 平台升级后需重跑此命令，再 `mvn clean package` 本插件，否则会用到旧的 API 面。

## 后端：构建与测试

```bash
mvn clean package          # 跑测试并打包
mvn test                   # 只跑测试
```

产物：`target/plugin-stardew-1.0.0.jar`（约 10 KB —— 框架依赖全为 `provided`，不进 JAR）。

独立仓库构建的四个坑（已在 `pom.xml` 里处理，改动时勿回退）：

1. `maven-compiler-plugin` 必须带 `<parameters>true</parameters>`，否则子容器注入宿主服务会报双候选 bean 二义性。
2. 改完 pom 或编译配置后要 `clean package`，否则增量编译会把旧 class 打进 JAR。
3. `plugin.properties` 必须在 JAR 根目录。
4. `<scope>provided</scope>` 的依赖仍是**编译期**依赖，运行时不打包——这正是我们要的效果。

### 关于 Lombok

平台文档建议插件自带 `lombok`（provided），但实测在本仓库的 JDK 17 + Maven 3.9 组合下注解处理器不生效（`getter/setter` 找不到），即便显式配置 `annotationProcessorPaths` 也一样。

**本项目不使用 Lombok**：数据类手写访问器。数量很少，稳定性优先。`pom.xml` 里不声明 lombok 依赖。若要重新引入，请先验证 `mvn clean compile` 能生成访问器。

### 平台 SDK 的注意事项（实测）

- `ExtensionModel.Strategy` 是**同包顶层枚举** `com.gameplatform.plugin.extension.Strategy`，不是注解的嵌套成员。写成 `@ExtensionModel(strategy = ExtensionModel.Strategy.X)` 会编译失败。
- `ExtensionClient` 的完整方法集：`create` / `update` / `delete` / `updateStatus` / `get` / `deleteById` / `updateStatusById` / `getById` / `list(Class, ListOptions)` / `listAll` / `count(Class, ListOptions)` / `getManagedTables`。

## 前端：构建与开发

```bash
cd frontend
npm install
npm run build              # 产物输出到 src/main/resources/ui/
npm run dev                # 开发模式，proxy 转发 /api 到后端 8080
```

前端产物必须先构建再 `mvn package`，才会被打进 JAR。

## 桥接 mod（票 06 起）

```bash
dotnet publish bridge -c Release
# 将产物 dll + manifest.json 拷入 src/main/resources/mods/stardew-platform-bridge/
```

**构建顺序：先 mod，后 Maven。** 因为 mod 产物是插件 JAR 的资源。

只提交 dll 与 manifest.json，**不提交 `.pdb`** 与 `bin/`、`obj/`。

## 部署

```bash
PLUGIN_ID=plugin-stardew JAR_NAME=plugin-stardew-1.0.0 \
  bash <平台仓库>/scripts/deploy-plugin.sh --skip-build --jar target/plugin-stardew-1.0.0.jar
```

外部仓库必须用 `--skip-build --jar` 组合：`deploy-plugin.sh` 的默认构建流程绑定平台内的 `plugin-l4d2` 模块。

热部署会卸载再加载插件，**不需要重启平台**。卸载时保持 `purgeTasks=false`（脚本默认），否则会丢任务历史。

## 测试策略（三档）

| 档 | 内容 | 前置 | 何时跑 |
|---|---|---|---|
| 档 1 | 桩服务 + 真 HTTP，走 controller → service → adapter | 仅 JDK | **每票必须通过**（`mvn test`） |
| 档 2 | 真实容器（`sdvd/server` + `sdvd/steam-service`） | Linux + Docker + Compose V2 + Steam 账号 | 发布前 |
| 档 3 | 桥接 mod 的逻辑单测 | .NET SDK | 相关票 |

### 档 2 的环境要求（不绑定特定机器）

需要**任意**满足以下条件的 Linux + Docker 环境：

- Docker Engine 20+ 与 `docker compose`（V2，不是 V1 的 `docker-compose`）
- 内存 ≥ 2 GB（官方最低；推荐 4 GB）
- 磁盘 ≥ 2 GB（游戏文件约 1.5 GB）
- 一个**拥有星露谷的专用 Steam 账号**

当前可用的执行环境是 WSL2 Ubuntu 22.04（Docker 29.1.3 / Compose V2 / 3GB 内存）。**换成独立 Linux 主机、CI runner 或容器化 runner 同样成立**——档 2 的验收标准不依赖具体机器。

### 专用 Steam 账号是硬限制

**服务器的 Steam 账号不能与任何玩家的游戏客户端共用。** Steam 同一账号只允许一个活跃会话：一旦客户端登录，服务器会被登出，之后所有重连都会失败（即使邀请码没变、且看起来一切正常）。

部署时务必使用独立账号，并确保该账号也拥有星露谷。

### 首次启动的人工步骤

第一次启动会下载游戏文件，期间可能需要 Steam Guard 验证码：

1. `docker attach <容器名>` 输入验证码（**输入时不回显是正常的**）。
2. 离开用 `Ctrl+P Ctrl+Q`，**绝不能用 `Ctrl+C`** —— 那会杀掉下载进程。
3. 等待下载完成（约 1.5 GB）。

后续重启不需要重过 Steam Guard：登录态保存在 `sdv-steam-session` 卷里。

### 档 2 的重建

环境损坏时（容器残留、卷状态异常）：

```bash
docker compose -p <实例名> down -v
docker compose -p <实例名> up -d
```

`-v` 会删除卷——**只有在确认可以丢弃存档时才这么做**。保留存档的重建去掉 `-v`。

## 已知环境坑

- **WSL 默认内存 3GB**，跑两个容器偏紧。档 2 实测占用应记录在此，作为用户最低配置建议的依据。
- **WSL 里的 Node 是 v12**，前端构建需要 18+，需自行安装。
- **WSL 里没有 JDK/.NET SDK**，需要单独安装或在宿主机构建后拷贝产物。
