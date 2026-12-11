# 真机与真实内置模型追加验收

旧域名与单独 Client ID 是本页日期的历史协议；现行账号 Bearer 与固定客户端标识见 [Provider ADR](../../adr/provider/001-models-and-connection.md)，不按本记录恢复旧入口。

`LinuxJobExecution`、`ProotJobBindingStore` 与 `ProotJobStore` 将准备审计与原生 Job journal 作为持久契约。核对原 call/Turn/session、job/execution/input manifest 及终态提交哈希，不能以通用 `executions` 表的行作为退出证明。

在 APatch 环境用 `su -c` 包装只读 SQLite 元数据查询，避免 `su` 消费 `-readonly` 参数。
