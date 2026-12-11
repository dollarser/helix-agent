# 会话应用状态职责与设备回归（2026-10-10）

HXA-257，起点 `0ac99b71`。所有者要求继续架构/历史测试维护，逐项提交并允许自有模拟器/现有模型验证。当前切片没有改变 Engine/Core、预算或授权契约，没有安装日常 APK 或操作真实手机。

## 状态与调用归属

SessionDirectoryService 持有会话行、检索状态、200ms 防抖和搜索 Job，IO/当前查询语义保持；取消之后即使旧后端继续返回，也必须在同步发布边界 ensureActive。历史页面接 SessionDirectory 与 SessionHistoryActions，归档/恢复/重命名仍经原应用入口，不直接访问持久实现。历史页和仅被它使用的列表迁到 chat/ui；共享导航、标签和对话框仍保留共享 UI 归属。

ComposerInputState 持有同一 ChatDraftStore、分享预填、附件不可变快照与同一准入锁。导入容量、迟到会话核对、恢复、移除及接受回执消费一起迁移；恢复复制输入列表，消息编辑恢复在锁内再次核对会话。Facade 的 getter 是兼容投影，不持第二份状态。原 SessionActionQueue、正式消息/回执和 Room Queue/Steer 事实不变。

TaskDashboardProjection 持有后台任务、PRoot Job、前台运输、Goal、计划和产物六类 Flow；查询、50 个产物上限、原 Job 动作刷新和 turnGate 保持。延迟创建用于保留原初始化依赖次序，不额外启动观察者、模型循环或执行 Job。ChatService KDoc 改为当前真实 Engine 权威；本轮不是把剩余所有应用协调搬进 Engine，也不以行数推导性能。

依据 accepted ADR-AGENT-001 并追加 Decision history。采用[Android 状态持有者/UDF](https://developer.android.com/topic/architecture/recommendations)、[OpenCode Client 与持久准入边界](https://raw.githubusercontent.com/anomalyco/opencode/dev/AGENTS.md)、[RikkaHub 会话状态集中管理](https://raw.githubusercontent.com/rikkahub/rikkahub/master/app/src/main/java/me/rerere/rikkahub/service/ConversationSessionManager.kt)的职责原则；Room/权限/取消边界以 Helix 为准，未复制竞品代码或引入新依赖框架。
按照所有者明确批准的新 DSH 契约更新6处测试名/断言；所有测试仍保留。人工首轮加一自动轮的夹具配置 maxGoalRounds=1，并供给全部有限脚本响应，检查精确轮数/停止原因；累计模型/工具数量不拒绝已获准调用，每个批次槽和结果必须结算；旧 wake duration 不停流，显式 Stop 仍结算原用量、时间和预留；请求输出不扣累计输入，实际超长响应必须 OUTPUT_TOKEN_LIMIT。附件确认用例同时等待有限后续轮终结并核对所有原 Goal 归属，避免瞬间 PAUSED 被误当全部完成。
复现入口为稳定scripts/run-owned-emulator.py，avd=Helix_Main_Verify_API36、raw-results、4GiB、对应渠道APK/Test/runner、当轮明确授权且空闲port、新build输出。r3 classes=PinyinComposer/SessionSearch/SessionDraft/ShareDraftUi/TasksDashboard（com.helix.app.ui）、AttachmentE2e/ChatServiceAttachmentRetry/GoalRoundAllowance（com.helix.app.chat）；r4 classes=PinyinComposer与com.helix.app.test.TurnLifecycleFixtureDeviceTest。恢复使用原日期composer/revision脚本的seed+实际PID kill/verify协议、稳定run-goal-deletion-process-kill.py，以及TaskJourney/SessionSearch精确单方法recoveryPhase=setup/verify；不能用常规单次JUnit冒充进程死亡。
