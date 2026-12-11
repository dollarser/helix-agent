# MCP OAuth客户端配置收尾

配置与注册的归属见 [HXA-126](../../development/tasks/HXA-126.md) 和 [ADR-CONNECTORS-002](../../adr/connectors/002-oauth.md)。

## 问题及选择

Notion 和 Linear 同时声明 CIMD 与 DCR。原 UI 只显示 CIMD，注册层也会在 CIMD 可用时拒绝 DCR。缺少自有 HTTPS 元数据文档的用户因此只能手动注册公共客户端。

参考[当前MCP客户端注册规范](https://modelcontextprotocol.io/specification/draft/basic/authorization/client-registration)、[Notion官方客户端接入](https://developers.notion.com/guides/mcp/build-mcp-client)和[Linear官方MCP](https://linear.app/docs/mcp)。指定历史日期的规范URL本轮浏览不可达，因此引用本轮实际读取的draft；保留CIMD优先及DCR已弃用的边界，不将兼容后备说成新客户端首选。未复制参考代码。

默认仍只显示CIMD。无自有文档的用户明确选择“使用兼容注册”，才出现注册按钮；之后再次确认issuer、注册URL与精确redirect才POST。没有registration_endpoint时不显示后备。传输/持久化层新增默认false的显式后备参数；普通调用仍拒绝在CIMD可用时注册，文档读取失败不自动降级。已有/未知注册仍拒绝覆盖或重试，元数据重新核对、native/public/PKCE、SSRF、取消及迟到发布保护保留。
