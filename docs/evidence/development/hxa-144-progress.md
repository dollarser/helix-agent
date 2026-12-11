> 证据快照：本页的状态、分工、命令结果和设备仅对应记录时点，不作为当前开发指令；当前入口为[实施状态](../../development/status.md)。

# HXA-144 实施过程记录

2026-09-06。本文记录 HXA-144 的实现、外部来源与历史交接边界。

## 实现

Claude 注册为 developer 受管理 Provider，通过普通 ProviderService/ChatService 选择；固定账号入口指向 ClaudeLoginActivity。v1 请求仍为 Codex，v2 明确平台且 hash 覆盖平台字段；未知或未实现平台不回退 Codex。Claude 凭据只在 Runtime 读取，发送前过期刷新，不自动重放模型 POST。复用 `provider:anthropic` encoder/decoder 与共享有界响应读取，保留原 Job journal、取消/恢复和 PFD 对账。

设备首轮发现配置 endpoint 不允许 query，已将主 App endpoint 修正为 `https://api.anthropic.com/v1`；`?beta=true` 仅由 Runtime 固定网络请求使用。

## 外部证据

访问日期均为 2026-09-06：

- [Anthropic 官方 streaming](https://platform.claude.com/docs/en/build-with-claude/streaming)：Messages SSE 事件形态；不能据此证明消费订阅 OAuth 可用。
- [Claude Code setup](https://code.claude.com/docs/en/setup)：认证/订阅背景，不作为 Android CLI 打包可行证据。
- [参考插件](https://github.com/V1ki/dsh-plugin-subscriptions)、[Claude adapter](https://github.com/V1ki/dsh-plugin-subscriptions/blob/main/src/providers/claude.ts)：本地包元数据 0.7.0/MIT，当前 `lib/providers/claude.js` 使用 Messages beta URL、Bearer 和 OAuth beta；`lib/index.js` catalog 包含 `claude-sonnet-5`，本次作为待真实验证默认模型。

未复制插件代码或导入其凭据。Helix 采用现有自主 Anthropic 编解码；不添加插件的 CLI User-Agent 伪装、凭据导入或额外平台能力。服务是否接受该最小请求头组合仍需真实付费账号验证，不能声称与插件实测等价。官方 Messages 主 API 页读取因响应过大失败，流式文档读取成功。

```sh
adb -s <dedicated-serial> shell am instrument -w -r -e class 'com.helix.app.provider.CodexSubscriptionProviderE2eDeviceTest#developerProviderUsesTheNormalModelContract,com.helix.app.provider.CodexSubscriptionProviderE2eDeviceTest#claudeProviderUsesTheNormalModelContract,com.helix.app.provider.CliRuntimeHandshakeE2eDeviceTest#claudePayloadSurvivesDisconnectAndIsDeletedAfterReconcile,com.helix.app.provider.CliRuntimeHandshakeE2eDeviceTest#modelPayloadUsesPfdAndIsDeletedAfterReconcile' com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner
```

## 剩余验收

解决或同步共享 diagnostics lint 修复；旧 Runtime/new App 混合版本设备拒绝；运行中断连/取消与账号入口专项设备覆盖；最新源码专项 R8/license 审计与完成记录。Claude 真实付费模型调用按所有者决定保持未核实，不能因此伪造外部成功。Grok/Copilot Provider 尚未实施。
