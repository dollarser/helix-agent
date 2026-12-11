# 官方 MCP 撤销与浏览器收尾

`OfficialMcpRevocationDeviceTest` 需显式启用，旧凭据只保留在 App 内存。先用旧凭据对同一官方 MCP 端点执行 `initialize`，以 HTTP 200 确认可用。调用 `PluginService.revokeOAuth` 后分别核对本地凭据清除、工具停用、已保存客户端保留及厂商回执；最后用同一旧凭据再次探测端点。

## 浏览器回调的验收边界

所有者已从固定 OAuth 旅程与 HXA-126/282 门禁中移除浏览器拒绝回调验收。保留显式 opt-in 的撤销探测与生产安全校验。

所有者随后结束 Notion 与 Linear 测试范围。

## 外部参考

- [Linear官方OAuth文档](https://linear.app/developers/oauth-2-0-authentication)
