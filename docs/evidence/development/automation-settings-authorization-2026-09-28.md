# 系统设置自动化：显式会话授权与复测

日期：2026-09-28。所有者在 AndroidWorld 系统设置被固定策略拒绝后，明确选择“增加正式产品授权入口”。本轮修改权限契约及正式 UI，不把 benchmark 夹具当作生产授权来源。

自动化搜索、恢复与滑块的后续修改见[实现记录](automation-recovery-progress-2026-09-28.md)。

## 实现范围

Advanced 的“设置 → 权限与安全 → Accessibility 自动化”增加默认关闭的系统设置/快捷设置选项。只有用户启动会话时的选择才写入 `ActiveAutomationSession`；活动会话显示实际授权且不可中途修改，停止、到期、服务断开及进程重建后不继承。此授权不持久化，也没有对应模型工具。

授权只对 `com.android.settings` / `com.android.systemui` 的 package 默认拒绝作例外；二者仍必须在用户填写的目标包白名单中。snapshot 和实际节点动作均复检。其他敏感包、password/accessibilityDataSensitive、敏感动作语义、token/generation、锁屏、时间/动作限制及 Dispatcher 审批保持。它允许设备设置更改，不保证识别 Settings 内每个安全页面；OEM 自定义包不通配放行。

不新增坐标、手势或 slider set-progress 工具。旧会话调用默认参数仍保持原拒绝行为。未修改另一端 Plugin、Dispatcher 或 effect owner。
