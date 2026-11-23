# 用自然语言设置 Helix

用户可以在会话里说「把后续对话切到这个模型」或「帮我开无障碍」。两者的最终决定分别落在会话配置和 Android 的系统授权记录。沿用 Helix 的原生工具，可以让界面和 Agent 读取同一份事实。

## 主流实现和取舍

- Codex App Server 的 `config/read` 返回生效配置。写入与受管理配置重叠的字段时会被拒绝。可借鉴之处是通过宿主服务读写，并区分可改字段和受管理字段。[官方 App Server 文档](https://github.com/openai/codex/blob/main/codex-rs/app-server/README.md)
- Gemini CLI 区分用户、项目、系统设置来源并定义覆盖顺序。Helix 应告诉用户一次修改影响「当前会话后续输入」还是「整个应用」。没有必要为了仿照 CLI 再加项目配置文件。[官方配置参考](https://geminicli.com/docs/reference/configuration/)

## 可执行路径

| 用户目标 | Agent 动作 | 认定完成的依据 |
| --- | --- | --- |
| 查看当前模型，修改后续输入的模式、模型或思考强度 | 用 `settings_inspect` 读取选项，再让 `settings_apply` 在当前调用身份和已有审批策略下写入 | 保存结果与回读一致。进行中的 Turn 保留原配置 |
| 修改 Agent 操作规则 | `device_open_page` 的 `permissions` 打开「权限与安全」 | 用户在管理页保存后的状态 |
| 申请无障碍或 Shizuku | 查当前能力，用 `device_open_page` 的 `systemPermissions` 打开「授权管理」。由用户选择对应卡片并完成系统或管理器的确认 | 回到前台后重新读取系统启用状态、服务连接或 Binder 授权。`navigation-requested` 只证明已经排队 |
| 切换 Helix 界面语言（扩展建议） | 新增显式的应用偏好字段，复用已有语言存储，限定为跟随系统、简体中文或英文，并声明全应用生效 | 持久偏好和重建后的界面语言均与请求相符 |

应用偏好建议按真实设置逐项增加。每项声明作用域、允许值、所需权限、回读方式和取消语义，经原有 Dispatcher 执行。工具输出只返回必要字段。凭据、任意设置键、任意 Intent 及扩大自身权限的操作不进入这套写入协议。

## 没有账号的设备与 Shizuku

官方手册给出了 Android 11 及以上非 Root 设备通过无线调试配对并启动服务的流程，未列出账号前提。首次使用分别处理安装应用、启动服务、管理器授权 Helix 三个步骤；重启后还要重新启动服务。安装包从官方发行渠道取得。Helix 可说明当前缺哪一步，打开已有前台入口，并在用户操作后复查。用户本人处理安装确认、调试配对及向 Helix 授权，配对码不进入模型上下文或操作经验。[官方指南](https://shizuku.rikka.app/guide/setup/) · [官方下载](https://shizuku.rikka.app/download.html) · [客户端 API](https://github.com/RikkaApps/Shizuku-API)

接入时可以复用 Shizuku 客户端的 Binder 到达／死亡监听判断服务状态，用 `checkSelfPermission()` 读取当前应用的授权。需要请求时由前台卡片调用 `requestPermission(code)`；监听结果后再按当前 Binder 和包身份回读。Helix 与 Helix 验证有各自的包身份和授权。[官方客户端 API](https://github.com/RikkaApps/Shizuku-API)

本次没有查到 RikkaApps 发布的官方 MCP。第三方 `shizzgar/shizuku-mcp` 描述了 Termux、`rish` 和 shell 工具，这类适配器需要已有的后端和授权，无法作为初始授权的依据。Helix 已有原生 Shizuku 客户端，设置导航无需接入外部 MCP。[第三方项目自述](https://github.com/shizzgar/shizuku-mcp) · [Android 特殊权限流程](https://developer.android.com/training/permissions/requesting-special)

## 验收边界

分别验证导航入队、正确页面显示、用户拒绝或返回、用户授予、授予后断连和撤销。Standard 与 Developer 按实际声明的能力测试。用户确认前，设置助手应停在交接点；更新指导文字或打开设置页不构成对其他输入后端的强制隔离。对未核实的状态报告「待核实」，避免因重新进入界面或重启而重放安装与其他有外部效果的操作。
