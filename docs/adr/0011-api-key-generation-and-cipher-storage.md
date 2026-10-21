# ADR-0011: `API_KEY` 的生成、注入与密文存储

日期：2026-10-21 · 状态：已接受

## 背景

上游 `API_KEY` 的鉴权事实（`docs/research/2026-10-21-junimoserver-rest-coverage.md`）：

- header 形式为 `Authorization: Bearer <key>`；`Env.cs:111` 注释里的 `X-API-Key` 是**过时错误**，不可信。
- **`API_KEY` 为空 = 全部接口无鉴权放开**。
- 镜像在「`API_ENABLED=true` 且无 `API_KEY`」时**拒绝启动**（除非 `ALLOW_INSECURE_SETUP=true`）。
- **没有只读 key 的概念**——一个 key 等于全部权限。
- `API_ENABLED=false` 时模块根本不监听端口。

因此 key 是**必需项**，且**权限极大**（含踢人、改时间、读存档名等）。

**平台侧存储事实**（核实 `backend/core/` 与 `backend/plugin/`）：

- `ExtensionClient` 的 `spec` 是 `TEXT NOT NULL` 明文列（`DdlTemplate.java:49/73`），**框架本身不加密**。
- 平台业务层用 `spec.setSettingsCipher(AesUtil.encrypt(...))`（`CloudAccountService.java:99`）。
- **但是 `AesUtil` 位于 core 模块 `com.gameplatform.util`**，而插件 SDK（`game-platform-plugin`，`backend/plugin/pom.xml`）只依赖 `game-platform-api` + pf4j + jackson，**插件拿不到 `AesUtil`**，除非把 core 加进插件依赖——那会违反 ADR-0002 的范围隔离。
- 旁证：平台自身的 `SshTunnelService.SshEndpoint` 记录里**直接持明文密码**，只对 `toString()` 做 `***` 掩码。也就是说平台并未把「插件侧加密」当成硬约束。

## 决策

1. **生成**：插件在实例首次配置时生成高熵 key（≥32 字节，`SecureRandom`）。**不用 `latest` 式的宽松默认、绝不允许空值**。
2. **注入**：`getDeployConfigs()` 的变量表里声明 `API_KEY`（`type: password`、`hidden: true`、`required: true`），由平台部署向导传给 compose。部署模板**不设 `ALLOW_INSECURE_SETUP`**，让「无 key 即启动失败」成为正向保护。
3. **存储**：**插件自持加密**——不依赖 `AesUtil`（插件拿不到，见背景）。做法：
   - 插件内置一个私有 `SecretCipher` 组件（JDK 自带 `javax.crypto` AES-GCM，**不引入新依赖**）。
   - 密钥来源优先级：① 平台环境变量 `STARDEW_PLUGIN_SECRET`（若平台支持为插件注入 env）→ ② 插件数据目录下首次生成的随机密钥文件（权限 0600）。
   - 密文存入 `ExtensionClient` 的 spec 字段 **`apiKeyCipher`**；另存 `apiKeyHint`（前 4 位 + 长度）用于人工识别。
   - **任何地方不落明文**——不写日志、不回传前端、不写宿主文件。
   - 若密钥丢失（env 变更或密钥文件被删），插件**拒绝启动并要求重置所有实例 key**，而不是静默降级为明文——这与 puppy 的反面教训一致（其 `panel.json` 损坏后静默重置为「待首设」，见 §6 H-5）。
4. **前端不回显**：配置页显示 `••••`，只有「重置 key」动作（生成新 key → 更新实例配置 → 需重启实例生效）。
5. **bridge mod 复用同一 key**（ADR-0010），避免第二个密钥面。
6. **接受「一个 key 全权限」的现状**：不在插件侧伪造只读语义。需要「只读」时靠平台的菜单权限位控制可见性，而不是靠 key 分级。

## 后果

- 与平台既定模式**不同**（自持加密而非 `AesUtil`），原因是插件类加载隔离。这是 ADR-0002 范围隔离的必然后果，已在此记录以免后人误改。
- `apiKeyHint` 让人能确认「这是哪把 key」而不泄露它。
- 代价：`API_KEY` 轮换必须重启实例（上游在启动时读取），运维上是可见的中断。
- 代价：多一个密钥管理面（插件自己的 `SecretCipher` 密钥），丢失即需重置。

## 备选方案（否决）

- **用户自填**：否决。填错即插件全 500，且部署多一步无谓摩擦。
- **每次调用时从容器内读 key 文件**：否决。key 是 compose env 注入的，容器内没有可依赖的独立文件；为此加一条 exec 通道不值。
- **把 core 模块加进插件依赖以复用 `AesUtil`**：否决。违反范围隔离（ADR-0002），且会把插件绑死在宿主的内部实现上。
- **明文存 spec**：否决。`API_KEY` 等于全部权限（含踢人、改时间、读存档），明文存储与 puppy 的 `panel.json` 同级风险。
