# HXA-245：全量模拟器验证与修复

## 已定位问题

- QuickJS 真实竞争：EXECUTE 收到 `DeadObjectException` 可能早于原 Binder 的死亡回调。原实现抢先返回 `UNKNOWN`。修复增加有界等待，只有收到原死亡回调才报告 `CRASHED`；超时仍 UNKNOWN，不把传输失败当作进程退出或释放原生物理执行权限的证据。新增主机测试覆盖超时无退出证据及原回调到达。
- PRoot 产物发布真实缺陷：Android 私有目录的祖先别名与首次安全解析返回的规范路径混用，二次 containment 检查误拒绝合法文件。先用既有安全解析获得规范根，再维持同一根检查；新增祖先别名/重复发布/直接根符号链接拒绝回归。
- MCP stdio 停止分支原先把 StopRequested 的即时回包直接返回，未走后续终态等待与结算。合并为有界等待原 Job 终态、核实后 reconcile 的路径；无终态证据仍保留空 record，不虚构取消完成。
- PRoot 输入准备到期原先抛普通 IOException，落入 FAILED；用明确的停止异常进入既有取消/超时结算，保留未启动、零退出码/输出的断言。
- Android SELinux 实测拒绝 app_data_file 硬链接，导致已验证产物无法发布。改用 CREATE_NEW 独占创建最终文件名、写入校验后的临时内容并 fsync，再校验和登记；绝不覆盖已有文件。中断遗留的部分文件不登记、重试摘要不符即拒绝，不能宣称文件系统回滚或原子完整发布。
- 终端尚保留原工作区时，旧清理准入误以为普通执行准入仍是全局互斥。清理现在与终端启动共享短期控制锁，查询原持久终端记录并拒绝删除其目录；记录不可用时保留目录。不对普通工具、无关工作区施加全局执行锁。
- 设备验收覆盖后台 Job 的工具发现和调用计数、恢复时原 Turn 的 step、设置及订阅导航、Composer 输入和重试投影。CLI 使用本地服务验证 metadata 与缺服务拒绝，PRoot 检查私有宿主边界；独立执行仍核对 ownership、CAS 释放及逐调用 audit。

- CLI 真实账号测试的 ActivityScenario Rule 在 opt-in 检查前启动跨进程页面。移除未使用的 Rule，使未授权账号测试按原 opt-in 跳过。四个匿名公开订阅端点测试新增显式 `publicSubscriptionEndpoints=true`；缺失/false 跳过，非法值失败。

## 扩展恢复夹具修正

- 按现行 ADR 校验原 Turn、原 GoalRun、原调用和原账本不被重放/重复结算，允许至多一个带 `auto-recovery:<原 Turn>` 身份的 PLAN 核查后继；核查不是原外部动作成功。未知副作用对应原 run 的 `BLOCKED(NEEDS_REVIEW)`，不再断言所有 run 都是 INTERRUPTED。
- 合成模型在恢复阶段返回只读核查结论；原远端请求数、脚本 worker、文件/UI 实际副作用仍单独检查。没有放宽生产授权或删除原执行身份断言。
- Browser/A2A/PRoot 故障夹具显式准备当前工具发现窗口；PRoot 使用已内置 RootFS 的安装步骤，不把服务可绑定误当作 guest 已安装。
- 订阅夹具只替换账号就绪事实，保留真实 ChatService、原 Job、私有 Runtime 与回收链路；禁止访问外部 Wire/凭证。离线等待模型不持有网络前台租约，因此测试显式保留连接直到取消终态证据读取。真实账号边界仍由独立 opt-in 测试负责。
- `run-owned-emulator.py` 将准备阶段参数置于共享参数之后，保证 setup 不被 verify 覆盖。连续新实例使用不同端口，遇到残留 ADB 记录时拒绝借用。
- 悬浮窗口挂载后才分配 windowId；事件回调重新读取本插件窗口身份并保留隐藏窗口 ID，避免初次事件因身份尚未刷新而影响节点代次。新增真实可交互窗口归属断言；被动状态窗明确退出无障碍树，不以可访问窗口数证明像素是否存在。

PRoot 持久化/ACK cutpoint 使用既有 AndroidJUnitRunner 的显式测试断点分支暂不启动正常 AppContainer，以便对真实 Room/IPC 原结果精确暂停；之后用正常 runner 验证启动恢复。该人工暂停阶段不是正常启动性能或后台存活证明。工具详情滚出 LazyColumn 后展开状态丢失已修复为 rememberSaveable，新增真实滚动移出/返回回归。

### 改动文件

悬浮层的权限与生命周期见[插件设计](hxa245-plugin-overlay-host-2026-10-03.md)。

- 插件展示与通用宿主接口：`extensions/mobile-use/.../MobileUseOverlay{,State,Windows}.kt`、三语言资源、`extensions/plugin/.../PluginTaskHost.kt`/`PluginRegistry.kt`；App 的 `plugin/PluginTaskHostAdapter.kt`、`PluginTaskNavigation.kt`、两渠道 `AutomationModule.kt` 和 `MainActivity.kt` 接线。
- 自动化边界：`tools/automation/.../AutomationRuntimePresentation.kt`、`HelixAccessibilityService.kt`、`AutomationServiceController.kt`、`AutomationScreenshotCapture.kt`、`AutomationGestureDispatch.kt`。
- 设备发现的生产修复：QuickJS `JsExecutionClient.kt`/`JsProcessDeath.kt`；PRoot `ProotJobInput.kt`/`JobInputStoppedException.kt`/`ProotJobRunner.kt`；App `ProotProducedFiles.kt`、`McpStdioJobBridge.kt`、`ManualTerminal.kt`/`DeveloperManualTerminal.kt`、`DefaultAppContainer.kt`、`ui/ToolTimelineItem.kt`。后者用可保存状态保留滚出列表后的展开选择。
- 对应 JVM/AndroidTest、分阶段驱动及 `scripts/run-owned-emulator.py`；修改前读取当前内容，保留初始并行 Provider/恢复工作。本记录生成时未提交；后续所有者授权全仓收口后，HXA-245 相关改动分别进入 `22afd418`、`6612319f`、`510b625e`、`9e57a1e4`，未推送。完整初始/结束差异仅保存在忽略目录，不将全工作树归属本次功能。

- Android 会在结束 `setup-running` instrumentation 时一并强停私有 Runtime。`background-final` 在普通进程中用 SIGKILL 触发恢复，以正常启动入口核查原执行状态。
