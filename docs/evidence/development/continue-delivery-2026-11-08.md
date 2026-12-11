# 网页、Resources 与有界客户端验收

## 网页与 MCP 文本 Resources

- `web_fetch` 保留 `http.fetch` 原始响应语义。抽查正文时按实时 HTML 核对文字和 hash，保留 BOM 并明确截断。

- 该阶段的 MCP 接口显式拒绝二进制内容。

- 后续测试核验持久本地调用→wire 参数、assistant function、后续 tool wire 及解析后的 owned Delivery callRef，并补路径投影/错误 callRef 反例。

- **日志语义与实际效果：** `tools.read_result` 明确分页仅覆盖结果正文，区分日志流的 inline preview、正文缺失和未知；正文读完或 `logTruncated=false` 不代表 stderr 已读。模型按原 logRef 补读独立日志，不重执行原命令。
