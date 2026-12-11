# MCP连接体验收尾

连接体验的设计范围见 [HXA-126](../../development/tasks/HXA-126.md) 和 [OAuth 决策](../../adr/connectors/002-oauth.md)。

## 改动与参考

常规入口改为“连接账号”，Client ID、scope、精确回调默认折叠于高级连接设置。用户点击后发现元数据并复用已保存的客户端，再打开系统浏览器；无身份时显示配置方式，不自动POST。手动身份从原SecretStore服务选择记录复用，显式选择优先于共享注册；issuer/redirect变化拒绝，断开账号保留客户端，明确忘记才删除配置。Linear官方主端点默认read，不枚举全部服务scope。

参考[Codex MCP](https://developers.openai.com/codex/mcp)、[Claude Code MCP](https://code.claude.com/docs/en/mcp)、[OpenCode MCP](https://opencode.ai/docs/mcp-servers/)的独立登录、自动发现与特殊配置入口；未复制实现。Helix保留Android精确回调、显式兼容注册确认及原工具选择/Dispatcher审批，不采用桌面loopback或厂商托管身份。

账号授权、MCP 连接和工具启用分别核对。自有 CIMD 托管与发行签名/App Link 另行验证。
