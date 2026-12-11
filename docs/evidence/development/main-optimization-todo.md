# main 功能、测试与体验优化方法

M0～M11 合并收尾按功能恢复、交互、长稳分阶段验证。以下保留各阶段的检查方法；当前任务与实现范围见[实施状态](../../development/status.md)。

## 功能与非长稳测试

| 场景 | 验证方法 |
| --- | --- |
| PRoot 与 CLI 结果交接 | 从会话列表进入原会话，定位原调用，依次检查查询、停止、结果保存、回读和精确 ACK。在保存及 ACK 前后终止进程，覆盖 Runtime 离线、归属错配、归档篡改及响应丢失。检查恢复提交后已打开页面也刷新。[PRoot 恢复设计](proot-result-durable-recovery-gap.md) · [CLI 恢复设计](cli-result-durable-recovery-gap.md) · [会话刷新修复](../../bug-fixes/2026-09-07-recovery-open-conversation-stale.md) |
| CLI 日志与 IPC | 分别检查已确认记录回收容量、未确认记录到期先保存标记再清理载荷。覆盖 Binder 死亡、空绑定、PFD 读取失败、管道提前关闭、上传不完整即返回 ACCEPTED、等待中断；按原 Job 取消并检查事务未重发。[容量回收](../../bug-fixes/2026-09-07-cli-journal-acknowledged-capacity.md) · [到期标记](../../bug-fixes/2026-09-07-cli-unacknowledged-evidence-expiry.md) |
| 执行与恢复 | 区分提交前超时和执行后效果未知。在写入发布后注入 I/O 失败，在实际动作后注入取消、超时或无效输出，核对待复核状态与中断审批时间线。PRoot 覆盖 forced idle 与 owner 死亡，QuickJS 覆盖 Android 深层 JSON。[取消与执行边界](../../bug-fixes/2026-09-07-cancelled-execution-review.md) · [发布后失败](../../bug-fixes/2026-09-07-write-post-publication-failure.md) · [后端阶段对应表](hxa102-boundary-audit.md) |
| Goal 预算 | 创建或显式 Continue 时同事务绑定 Goal/run/Turn，拒绝跨会话与已关闭 run。模型和工具调用前持久预留，按实际用量结算，旧 checkpoint 不得回退计数。覆盖剩余输出不足、批次部分准入、运行时长续约、阻塞取消与进程恢复。扩充预算后核对尚未创建新 run。[HXA-102](../../completion-records/HXA-102.md) |
| Goal 提醒与删除 | 检查每个 Goal 的通知身份、点击导航与 Activity 重建，覆盖替换、取消、重复点击及队列恢复。删除前检查活动 run；分别在提醒取消后、删除提交前后中断，核对提醒幂等重建或撤回、会话 Turn 保留、失败可重试。[提醒身份与取消](../../bug-fixes/2026-09-06-goal-reminder-identity-and-cancel.md) |
| Goal 完成与交互 | 核对证据绑定、来源、快照、人工复核、失效提示和原子结算。预算编辑从 UI 检查非法输入、放弃、保存与重试，再读取持久状态。模型 Stop 覆盖等待响应头和阻塞读取正文。[Goal 完成契约](../../adr/goal/001-lifecycle-and-completion.md) · [合并验证方法](main-merged-verification.md) |
| Provider 与订阅 | 切换会话后核对首轮与工具回填使用的模型，覆盖未绑定模型的会话。重复协议调用 ID 按本地执行身份持久化，回填仍用原协议 ID。订阅夹具覆盖平台路由、模型流、取消、Runtime 重绑、OAuth 解析与凭据错误。Codex 探测检查明确的 completed 终态和固定输出，模型目录验证条目类型。[调用身份修复](../../bug-fixes/2026-09-07-provider-tool-id-local-identity.md) · [会话模型选择](../../bug-fixes/2026-09-07-session-selected-model-request.md) |

在仓库根目录复跑应用双 flavor 与 CLI 模块宿主测试：

```bash
./gradlew :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest \
  :runtime:cli-client:test :runtime:cli-app:testDebugUnitTest \
  --rerun-tasks --no-build-cache --no-configuration-cache
```

## 交互与界面

- 从会话列表走到任务、Provider 设置、审批和工具结果，检查每一步能否找到当前状态与主要动作。长目标与模型标识收起后仍可查看全文。
- 新回复到达时分别检查视口位于底部和用户正在上翻阅读两种状态。前者跟随最新内容，后者保持位置并提供回到底部入口。
- 检查首次使用与发送确认文案是否符合实际行为，长确认明细能否单列滚动。用停止、失败重试、暂停恢复、空状态和加载场景核对按钮可用性，再以小屏、大字体、中英文布局和无障碍导航走通关键任务。[交互调研](hxa147-interaction-research.md) · [HXA-147](../../completion-records/HXA-147.md)

## 长稳与原生资源

- 用原生 WebView 和无 WebView 的 Autofill 对照，分离 JNI 双映射释放与系统 Binder 代理累积。分别观察生产本地路径、真实网络及后台窗口；修复后以相同条件重跑，保持 GC 策略和门限一致。[释放路径](native-reference-release-trace.md) · [浏览器控制器](browser-controller-reference-verification.md) · [WebView 原生对照调查](webview-native-reference-investigation.md)
- API 29 浏览器与 API 36 应用的连续 24 小时场景先检查宿主休眠、模拟器存活、采样和进程生命周期。绑定候选 APK、系统与 WebView 版本，按连续运行窗口评估资源趋势，中断后重新计时。[模拟器验证总计划](verification-plans/emulator-verification-master-plan-2026-09-09.md) · [浏览器与 Autofill 长稳方案](verification-plans/browser-autofill-soak-plan-2026-09-09.md)
