> 证据快照：本页的状态、分工、命令结果和设备仅对应记录时点，不作为当前开发指令；当前入口为[实施状态](../../development/status.md)。

# HXA-146 Copilot Provider 进展

日期：2026-09-06。本文记录 HXA-146 的 Provider 范围、参考插件与验证方法。

## 范围与事实

依照 accepted ADR-PROVIDER-002/0026/0027，加入 developer 受管理 Copilot Provider、固定登录入口、Runtime Chat Completions 文本 adapter、短期 token 预刷新。复用现有 Chat encoder/decoder、共享 HTTP 限额与错误、v2 PFD 路由和 job journal。没有新增外部依赖或复制第三方代码；只增加既有内部 `provider:openai-chat` 模块依赖。consumer 不包含订阅，工具和图片仍关闭。

参考插件 `dsh-plugin-subscriptions@0.7.0`（MIT）仅作协议证据。它支持动态模型目录、Chat/Responses 按模型选择及动态 editor version；本次只接 Chat Completions 固定端点，尚未声称任意 Copilot 模型可用。保留既有 Device Flow identity 和固定 editor headers；旧 editor identity 可能被服务拒绝，不动态换身份或自动重发模型 POST。

2026-09-06 访问：

- [GitHub 套餐](https://docs.github.com/en/copilot/get-started/plans)：当前 Free 有有限 AI credits，模型仅 auto selection，不能沿用旧固定模型免费或每月 50 次的假设。
- [GitHub SDK 认证](https://docs.github.com/en/copilot/how-tos/copilot-sdk/auth/authenticate)：仅作认证背景，不重新引入已停止的 Android CLI 路线。
- [参考插件](https://github.com/V1ki/dsh-plugin-subscriptions)：本地当前 `lib/providers/copilot.js` 记录固定 internal token exchange 与 `/chat/completions`。不是供应商对 Helix 的支持保证。

配置默认 `auto` 是待真实服务验证的 wire 候选，不把官方 UI 自动选模说明当成此非公开端点接受 `model=auto` 的证据。若服务拒绝，必须先核对实际目录/错误后修正，不能宣称免费用户不可用。

- 修复 Copilot 登录页遗漏的设备码/URL 复制按钮，复用 `DeviceCodeClipboard` 敏感剪贴板标记；状态文字支持选择。仅当前授权有效时可复制，结束后清空并禁用；不为验证按钮而删除已成功登录的凭据。

真实 smoke 命令（需用户在同一专属模拟器登录，默认测试不会消费额度）：

```sh
adb -s <专属serial> shell am instrument -w -r -e realSubscription true -e realProvider copilot -e class com.helix.app.provider.CodexSubscriptionProviderRealAccountDeviceTest com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner
```
