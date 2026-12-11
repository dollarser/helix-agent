# J2 同执行等待与任务身份（2026-10-09）

范围：[HXA-248](../../completion-records/HXA-248.md)。

## 实现与身份

`code.linux.job.start` v2 增加 BACKGROUND（兼容默认）与 AUTO。AUTO 最多观察 15 秒，快速完成经原控制准入/输出授权收取，慢任务返回同一 originalCallId。Dispatcher 先执行原 schema、权限、审批、deadline/物理资源路径，随后逻辑等待释放 Scheduler worker；观察结果经唯一验证/审计发布，不获得纯观察工具的权限。收取进入同宿主 control runner，防止越过原执行 admission；取消、权限/Binding 变化与失败保留已启动副作用事实。原 Runtime lease 不续期，UNKNOWN 不重放。

用户后台释放只停止原启动等待，不取消进程或其他等待。资格检查结合 Room 原调用与当前观察注册；UI 不授予权限，USER 服务再次验证原 Binding。按钮隐藏、重复操作和终态竞争不得假装重启或延长执行。

参考与取舍在 HXA-248 / Runtime ADR 中：固定 Codex `2351d9e1` unified_exec 及 Claude Code 后台任务文档；采用稳定执行身份与回复等待分离，独立实现，保留 Android lease、持久状态与容量边界。

诊断 AUTO 时需关联原调用与实际 Runtime 状态。单凭 PROTOCOL 分类无法区分 HTTP 拒绝与 SSE 解码异常；可用合成夹具点查状态、用量与搜索参数。
