# ADR-0005: 一期交付的五项菜单

日期：2026-10-21 · 状态：已接受

## 背景

puppy 的面板有 7 页（仪表盘 / 日志 / 终端 / 玩家 / 存档与备份 / 配置 / 模组）。JunimoServer 自带 Web UI（5800 VNC）与 8080 API。若全盘照抄 puppy，会出现「平台在重画一个上游已经有的界面」。

## 决策

一期交付 **5 项菜单**，数据来源如下：

| 菜单 | 主数据来源 | 说明 |
|---|---|---|
| **概览 Dashboard** | JunimoServer `/status` + `InstanceInfoProvider` | 状态、玩家数、uptime、CPU/内存、世界名与游戏内时间。含「假绿」三级健康判定（ADR-0007）。 |
| **玩家 Players** | JunimoServer players API | 在线列表、farmhand 槽位、踢人/封禁入口。 |
| **存档与备份 Saves** | JunimoServer backup API + `InstanceFileService` | 列表 / 创建 / 下载 / **恢复**（上游有 restore，不走 puppy 的上传覆盖法）。 |
| **模组 Mods** | `InstanceFileService` | 列出 / 上传 / 删除 / 读改 `config.json`。 |
| **日志与控制台 Console** | 日志文件 + REST（或 `attach-cli` 兜底） | 日志分类与过滤；命令输入受白名单约束（ADR-0008）。 |

**VNC 不做成独立菜单**，做成实例详情里的「打开 VNC」外链按钮（5800 端口）。原因：它是对上游能力的最薄封装，且是人工救火入口，不该被平台自己的 UI 遮蔽。

**刻意不做**（相对 puppy 的差异）：
- 不做「配置页」的整体重画——JunimoServer 的 settings 走 API 读写，平台的配置表单只暴露少数平台关心的项（见 ADR-0006 的变量表）。
- 不做终端「任意命令注入」——改为白名单（ADR-0008）。

## 后果

- 一期规模可控（5 个菜单 ≈ 5 组控制器 + 5 个 Vue 页面）。
- 不重画上游已有能力，避免「两个面板」。
- 用户仍需 VNC 处理节日卡死——这是架构级限制，不隐藏它。

## 未决

- 是否需要「多实例总览」聚合页（跨实例）——一期不做，留待插件在其他游戏上验证模式后再议。
