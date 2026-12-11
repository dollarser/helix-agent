# 通用工具发现提示与验证（HXA-252）

2026-10-10，基于 `5d3f89e0` 工作树。本轮所有者要求按工具发现建议优化，并明确授权 API36 与现有 Qwen 有界对照。

## 实现候选与主机结果

候选在 `prompts/base.md` 和 `McpToolDiscovery` 的模型可见描述中说明：缺少能力时组合检索、精确名称仅返回单工具、命中替换会话窗口、不在同一批并行多次搜索、下一请求实际 schema 才是调用依据、未曝光拒绝先重新发现、发现不授予权限、UNKNOWN 副作用先核查。没有加入固定 `linux job time await` 查询或固定 limit；没有修改搜索算法、窗口大小、授权或运行所有权。

新增跨模式装配/权限边界断言和真实组合搜索/分别替换/跨会话回归。新增 opt-in 文件归档模型旅程，独立核查一次归档、最终 Turn、ZIP 成员和原始内容，cleanup 不吞掉主失败。原手动/AUTO Job 旅程及其严格一次 start、原句柄、产物/结算断言保留。

参考 [QEMU qcow2 格式](https://www.qemu.org/docs/master/interop/qcow2.html) 在本地副本上只读检查映射。

恢复脚本已增加 fail-closed 前置条件：同哈希 APK、实际即时 inventory/无在途任务、冻结版本不得 downgrade、成功保存唯一具名 live checkpoint 后才能停止，恢复使用该具名 checkpoint，不再默认加载旧快照。
