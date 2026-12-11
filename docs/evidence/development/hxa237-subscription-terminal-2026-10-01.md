# HXA-237：订阅引导、Codex 版本与终端交互

## 实现范围

| 入口 | 当前行为 |
| --- | --- |
| 模型管理的订阅行 | 保留真实账号、连接与具体模型的准入事实；高亮连接测试并提前到账号按钮之后，明确账号→测试→选模型的下一步 |
| 会话/会话设置选模 | 未就绪来源及空选择仍显示配置说明与模型管理入口；具体未测试模型保持禁用，导航先保存草稿，不自动发起测试或生成 |
| Codex 账号页面 | 客户端兼容版本可填写/保存/恢复默认，默认 0.159.3；严格类型/长度/语法校验，保存失败可见，不把更改当连接或能力证明 |
| Codex 目录/连接测试 | 读取同一 Runtime 私有设置，在一次请求/刷新序列固定版本；只设置固定 HTTPS 目录的 client_version 参数，不更改凭据/endpoint、不下载安装官方 CLI |
| 终端帮助 | 静态 Runtime/共享 UID/租期说明和组件许可证进入“帮助”；实时错误、只读、状态与起始目录保留，帮助默认关闭 |
| 字体与输入 | developer 内置未修改 Inconsolata Regular，13sp 起始、支持缩放和系统缺字回退；单击可写正文请求 IME，顶部固定键盘显示/收起，读者不获写权限 |
| 终端补充键 | 默认 Esc/Tab/Ctrl-C/Ctrl-D/方向键；更多键含 Home/End/PgUp/PgDn/Del、Ctrl-A/E/L/R/U/W/Z 与常用 shell 符号；方向键走模拟器/libvterm 模式，文本进入原有界输入队列 |
| 设置→关于 Helix | 从已安装包读版本，显示项目及 dollarser 开发者主页；仅用户点击打开外部网页，无浏览器/被拒绝时反馈错误 |

## 来源与边界

当日核对 [OpenAI Codex 官方稳定版](https://github.com/openai/codex/releases/tag/rust-v0.159.3)，不默认跟随 alpha。该版本是适配器目录兼容参数，不是 Helix 版本或已下载 CLI 的版本。此次选择用户手动设置，而非增加静默检查/更新进程。

Inconsolata 来源 [googlefonts/Inconsolata](https://github.com/googlefonts/Inconsolata)，固定提交 `fc1fc21081558b39a2db43bfd9b65bf9acb50701`；原字体 SHA-256 `ab56ea18c5c24d2b909261f0c63a14f9576dfabaf2e9ebd353062aa4149cefc7`。OFL-1.1 与未修改说明位于 developer 的 terminal-licenses 资产并从帮助可读。没有新增 terminal-renderer 依赖版本或修改其生成源码。

Consumer 不包含订阅 Runtime 或手动终端字体/实现；关于入口和普通模型配置提示两渠道可用。键盘/帮助操作不启动/停止 shell、不改变租期、不自动输入命令；关闭软键盘不是取消原任务。

第一轮发现项目未生成 App BuildConfig，关于页改为读取已安装包身份，与现有诊断相同。修复新 Composer 回调参数影响旧尾随可组合 lambda 的问题，保留既有测试断言；触屏测试使用当前测试 API 的显式 click 扩展。

整合复核补齐“连接已通过但全部所选模型有失败记录”的提示边界，不能显示就绪。拆分终端主体及选模查询判断以保持原复杂度门槛；字体使用配置感知的 LocalResources，避免配置变更后的陈旧读取。

随包 OFL.txt 规范了一处行尾空白，保留完整许可证文字。NOTICE 记录与上游原文的差异。
