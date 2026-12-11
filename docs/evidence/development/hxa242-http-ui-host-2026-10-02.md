# HXA-242：HTTP 仅提示、交互反馈与主机验收（2026-10-02）

## HTTP 最终行为

用户填写并选择 HTTP API / 自建服务时，可保存、发现模型、运行连接/能力/上下文检测、发送消息、执行已授权 Plan 和投递已接受队列；HTTP 本身不再是拒绝理由。服务端错误、不存在的模型、资源不足和工具权限仍如实反馈，不把传输风险提示当作另一份权限。

| 层次 | 当前处理 |
| --- | --- |
| 表单 | 移除额外明文确认框、确认字段和保存/发现门槛；保留 `provider-cleartext-warning` |
| Provider | `CleartextWarning` 只描述 host / port；删除 `CleartextAuthorization`、`CleartextBindingStore` 及 `isCleartextPermitted()` |
| 发送 / Plan / Queue | 移除旧明文拒绝分支；保留原目标、内容、模型绑定和工具权限校验 |
| 当前会话 | `chat-cleartext-warning` 提醒消息、附件和 API Key 未加密，建议 HTTPS，不增加确认弹窗 |
| Android 两渠道 | 共用 `app/src/main/res/xml/network_security_config.xml`，允许用户选择 HTTP；不再只有 developer 放行 |
| TLS | 保留默认系统 CA / 主机名验证；Provider 默认传输禁用 HTTP/HTTPS 间自动重定向，不把 HTTPS 失败改成 HTTP 重试 |
| 旧偏好 | 旧 `cleartext_bindings` 不再读取或约束请求，不删除用户的 Provider 或其他设置 |

HTTP/HTTPS 协议间的自动重定向均由 `.followSslRedirects(false)` 关闭，遇此类响应应使用服务端正确地址；同协议重定向行为未改变。模型下载、订阅登录和工具网络授权不由本次改动扩权。动态用户地址无法通过静态 XML 域名表枚举，因此 Android 传输配置属于应用级支持，并非声称它在系统层只对 Provider 生效。当前决定见 [ADR-PROVIDER-001](../../adr/provider/001-models-and-connection.md)。

## 现有交互与 Mobile Use 收口

共享滚条覆盖普通纵向表单、LazyColumn 管理列表和横向溢出内容，包括 Provider 模型管理、模型选择、本地模型、设置、插件/文件/产物与长内容弹窗。复用原滚动状态、列表 key、焦点和滚动语义；只有溢出才绘制，主机测试覆盖短列表、边界、超高单项和窗口变化。AndroidTest 保留滚动与 BringIntoView 检查。

Composer 显示恢复、模式切换、权限保存和提交等不可发送原因。附件恢复不再锁住纯文本编辑；失败时保留未确认的附件身份，显式移除后才发送，不悄悄丢弃用户附件。缓存保存失败不成为发送前置条件。附件改为有界横向条；紧凑输入布局使用实际 `LocalWindowInfo.containerSize` 和键盘状态，而非旧 Configuration 屏幕高度。旧会话的模式切换回执不能改写新会话输入。

Mobile Use 对目标包名整体验证后才修改选择，处理空目标、非法包名、服务未连接和启动失败，并展示剩余许可时间/动作数。进入平台动作调用后的异常返回 `ACTION_OUTCOME_UNKNOWN`；动作失败或不确定结果不再标为确定无副作用，不能触发基于该标记的盲目技术重试。执行前拒绝与已发出动作的结果仍分开。

## 验收期间发现并修复的问题

除原任务外，全模块 lint 发现既有 FFmpeg 包装脚本使用全员可读/可执行权限。PRoot Runtime 与应用共享 UID，无需其他用户访问；改为 POSIX `rwx------`，并新增从宽权限收紧到仅 owner 的实际文件测试。未更改 FFmpeg 候选或增加另一个执行通道。

格式与静态检查还定位了滚条复合条件、旧测试 helper 的无用参数、紧凑布局使用旧屏幕高度和 AndroidTest 遗留的 Provider 更新参数，均修复后重跑。HTTP 测试的资源关闭接口和规范 URL 端口断言也修正。既有任务/权限断言没有为通过测试而删除；已废弃的 HTTP 许可断言迁移为 warning-only 行为回归。

APK 校验首次失败是工具输出形态差异：编译 Manifest 返回 `@ref/0x...`，不是源码符号名。现在通过该 APK 的资源表解析精确 ID，再检查实际 XML；缺失、错误或重复映射仍失败，并添加相应反例，不只是接受任意 `@ref`。

自动化许可上限、敏感动作政策、屏幕截图和坐标操作不在此次实现范围。
