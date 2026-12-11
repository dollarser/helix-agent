# 两家官方MCP指定对象读取

`OfficialMcpReadDeviceTest` 需显式启用并使用 Helix 自身已有的 OAuth 凭据。由 instrumentation 参数 `officialOAuthService` 和 `officialOAuthObject` 指定服务与对象，仅调用 Linear 官方 `/mcp` 的 `get_issue` 或 Notion 官方 `/mcp` 的 `notion-fetch`。

## 主机门禁与设备检查

主机门禁使用 `python3 scripts/with-host-slot.py -- ./scripts/check-all.sh --all`。设备上的指定对象读取由 `OfficialMcpReadDeviceTest.suppliedObjectReadAndApprovalDenial` 执行。

同一对象先拒绝精确工具审批，再批准读取。拒绝时断言持久状态为 `DENIED` 且业务发送数为零；批准时断言 `APPROVED`、恰好一次发送、MCP `isError=false`，并核对返回对象标识。工具审批、OAuth 回调、自然刷新和厂商撤销分别核查。

测试恢复原工具选择，等待实际 worker 退出后才清理自建会话。
