> 证据快照：本页的状态、分工、命令结果和设备仅对应记录时点，不作为当前开发指令；当前入口为[实施状态](../../development/status.md)。

# Resolved normal-path gap: CLI result durability before acknowledgement

Date: 2026-09-07
Related HXA: HXA-102
Affected modules: CLI Runtime Binder, CLI client, subscription result recovery

## Problem

CliRuntimeServiceBinder.writeReconcile calls finishReconcile after CliPfdChannel.write succeeds. CodexPayloadJobStore.finishReconcile deletes request/output payloads and records reconciledAtEpochMillis. A successful pipe write does not prove that the main App has verified and durably imported the result. Process death between those boundaries can leave only terminal metadata.

## Impact

A successful original Job can become impossible to recover without a new request. Resubmission is not an acceptable recovery strategy. Existing state/query/stop tests do not prove result durability.

## Root cause

The existing transaction couples reading bytes to acknowledging their durable receipt. Runtime transport completion is used as a substitute for the main App's persistence confirmation required by ADR-RUNTIME-001.

## Fix and invariants

First prerequisite: additive JOB_FETCH_RESULT transaction 6 and CliModelJobClient.fetchResult use the existing bounded PFD and output SHA-256 decoder while retaining payloads and the unreconciled record. Repeated fetch does not submit, cancel, acknowledge or delete. Unknown transactions on an older Runtime fail through the existing unavailable result path; this is not an automatic fallback to destructive reconcile.

The current subscription await path now fetches without deletion. For owned successful calls, SubscriptionResultStore verifies the Turn/modelCall/Job/request binding and output hash, atomically stores the encoded event bytes under the private workspace, registers a session-owned artifact and verifies its contents before acknowledgement. Transaction 7 checks both request and output hashes and only clears terminal records; repeated valid acknowledgement retains the original receipt. Probe outputs are intentionally ephemeral. The legacy reconcile transaction remains available for old callers and test cleanup; current normal subscription calls no longer use it. Crash-window and recovery UI validation are recorded in the dated evidence below.

## Alternatives considered

A pipe-write success, delay before deletion, or UI confirmation before durable storage cannot prove receipt. Automatically repeating the model request changes the original Job and may duplicate cost or effects.

## Regression verification

CliResultFetchDeviceTest submits account-free helix-fixture requests through production Binder, waits for terminal state, fetches each result twice and compares the full record/events while checking reconciledAtEpochMillis remains null.。

## Residual risk

The deletion window remains for legacy reconcile callers. The current owned normal path has durable storage before acknowledgement; the dated evidence below covers process-kill windows and user-facing readback. Historical pending statements describe their earlier checkpoints. No account credentials were read or reset.

## Related records

- [Runtime lifecycle decision](../../adr/runtime/001-execution-domains.md)
- [Historical TODO snapshot](main-optimization-todo.md)
- [HXA-102](../../completion-records/HXA-102.md)

## 2026-09-07 CLI 结果交接三窗口强杀与本地回读

SubscriptionResultStore增加按原Turn/modelCall/Job/request绑定回读，校验artifact归属、size上限及输出SHA-256后解码，保存时也核对modelCall归属。CliResultOwnerKillDeviceTest使用生产Runtime与真实私有结果存储，在已fetch未持久化、已持久化未确认、已确认三阶段由宿主SIGKILL主App，恢复时从Runtime或本地取回同一结果，持久化/确认可重复，保持一个modelCall和一条job_prepared记录。测试种入调用绑定而非完整Goal运行，不能替代生产Goal预算/UI矩阵。

## 2026-09-07 CLI 结果恢复界面与启动刷新修复

显式“取回模型回复”经ChatService串行请求、developer恢复服务核对原Turn/modelCall/Job绑定；优先回读已验证本地artifact，否则fetch后持久保存再精确确认。UI只展示TextDelta/Refusal正文，分页保留全部文字并支持选择，分页不拆开emoji代理对；不执行事件中的工具、不回填Agent上下文、不将中断Turn/Goal完成。consumer接口默认无Runtime操作。

API36首次恢复发现数据库已INTERRUPTED而页面条目未更新，已修复启动恢复提交后的ChatService刷新通知，见 [缺陷记录](../../bug-fixes/2026-09-07-recovery-open-conversation-stale.md)。

## 2026-09-07 Runtime 不可用时读取已保存回复

本地artifact发现现在独立于Runtime状态，首次打开会话即可显示“查看已保存回复”。未查询到Runtime成功状态时，该入口只调用本地回读：核对原modelCall/Turn与job_prepared绑定、合法Job ID、artifact归属、大小和SHA-256，不执行Runtime query/fetch/ack。用户先显式查询成功状态再取回时仍走原持久化后确认链路；本地读取不隐式确认待处理的Runtime记录。

## 2026-09-07 完整 Goal 成功回复恢复与 CLI journal 容量修复

CliGoalProcessKillDeviceTest 新增成功模式：通过生产 Goal/Chat/订阅适配器执行真实跨 UID Runtime 的 helix-fixture，在私有结果已持久化并精确 ACK、首个模型事件尚未交回时，由测试包装器暂停并由宿主 SIGKILL 主 App。恢复经生产 ChatScreen 会话导航、查询和回复入口显示 HELIX_OK；Goal 保持 PAUSED，run/Turn 中断，modelCall/job_prepared 不增加，预算结算不重复。测试包装器仅在测试 APK 中，无生产暂停钩子。

已确认终态堆积会使新请求永久被拒。仅在过期或容量压力下清理最旧的已确认终态，保留活动、未确认和损坏记录。

## 2026-09-07 CLI 未确认结果到期标记实现

按 ADR-RUNTIME-001 为未确认终态增加30天到期处理：启动恢复、新任务容量检查、显式查询和结果取回触发维护。先写入 EVIDENCE_EXPIRED，保留原Job ID、request SHA和终态时间，移除成功证明，再删除request/events及其临时文件。删除失败向上传播；重启看到marker后重试清理，不重新执行。marker不被已确认记录的容量回收清除，也不被legacy reconcile改写为已确认。活动任务不因创建时间较早而直接过期，墙钟回拨不会触发提前清理。

客户端codec可往返该终态，恢复服务映射到明确页面文案；本地已有artifact仍可走独立回读。旧客户端遇到新枚举不能解码，保持不可用边界；未新增破坏性兼容回退。
