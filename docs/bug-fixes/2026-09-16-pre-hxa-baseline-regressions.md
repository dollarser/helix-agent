# Bug Fix: 下一HXA前的基线回归修复

Status: fixed
Date: 2026-09-16
Related HXA: HXA-201
Affected modules: app, core/workspace, config/jgit, dependency configuration

## Problem

基线：`1cd1c137` 加保留的并行工作树。所有者明确要求先清理已知必过失败再进入下一HXA，并允许依赖升级。

## Impact

图片发送会错误阻断或使用旧能力快照，会话切换可能被旧刷新覆盖；API29 Git不可用，手动存储的可用状态未覆盖AppOp撤销。

## Root cause

生产读路径把异步UI快照当作执行依据，异步刷新缺少当前会话身份复查；JGit依赖的Java API集合超出API29，平台权限检查缺少AppOp层。

## Fix and invariants

| 原失败 | 处理 |
| --- | --- |
| 4个图片发送/历史/撤销测试 | 生产`ProviderService.capabilitiesFor(provider, model)`误用异步UI行快照；改从当前持久配置读取能力，保留模型匹配与模型元数据约束。发送前与确认发送时都经过既有检查；缓存未刷新不会误挡，旧测试状态也不覆盖新持久快照的撤销 |
| 手动共享文件 | 测试显式取得平台手动文件权限；API30+由宿主分阶段变更AppOp，API29恢复有效AppOp访问状态（直接撤销runtime permission会杀死instrumentation，安装由独占runner清理）。生产读取同时检查AppOp，撤销后不再展示可读源。继续验证手动权限不授予Agent scope及删除确认 |
| JGit API29 | 升级至7.8.0及其POM依赖；开启NIO desugaring2.1.5。新版仍调用API29缺失的Java输入流方法，增加有校验的局部调用适配和自有helper，保留TLS fail-closed修复。helper覆盖部分读取、EOF、零进度、边界和IO错误；从实际 Git stage/status/diff 设备路径检查适配 |

- 会话查询：旧无效ID解析失败不得清空新选择；原子比较清除，界面刷新发布前复查当前ID。新增连续无效/有效会话切换回归。
- 共享文件：临时shell身份能通过权限检查却不改变文件系统访问，实测mkdir失败，因此不采用它。最终使用真实runtime grant与AppOp有效状态恢复；新增真实AppOp撤销测试。

没有删除失败场景，没有用ignore/assume隐藏本地失败。默认条件跳过仅用于明确的外部Goal、Ollama/sglang模型profile；它们不属于离线必过门禁，不能在未选择profile时探测宿主服务。

订阅专项随后实证两处生产遗漏并修复：会话删除与刷新之间的check/read竞态改为同一Room事务快照；`PrivacyDeletionService`按v16完整引用解析scope，不再拼到app根下。受管PRoot结果目录加入明确的私有产物清理集合，元数据、目录、相近前缀和符号链接越界仍拒绝。

API36持续logcat进一步确认`MANAGE_EXTERNAL_STORAGE changed`会由系统结束instrumentation进程。完整本地门禁因此按平台拆分：将默认拒绝、已授权与撤权后新进程分开运行；是同一门禁的分阶段执行，不删除/跳过这些测试。撤权用例持久保存前一PID并校验新进程、真实权限和文件入口拒绝。

## Alternatives considered

没有通过删除用例、忽略本地失败或放宽审批解决门禁。JGit升级本身不能补齐旧Android缺失的方法，因此采用当前稳定版加局部API适配；不降级至过时依赖、不放开TrustAll。shell身份不能提供实际文件系统访问，已由设备证据排除。API29直接撤销runtime permission会结束测试进程，因此测试恢复有效AppOp状态，独占安装随后清理。

## Regression verification

API 36 将强制存储权限变更拆为独立阶段，因为系统可能结束 instrumentation 进程。对 JGit 变换前后比较制品和 class 的哈希、原许可证、未修改的 class 及失效签名清理；设备上检查附件、Provider、产物、JGit 和手动共享文件。

```bash
python3 scripts/debug/2026-09-16/run-pre-hxa-regressions.py --api29 --full
python3 scripts/debug/2026-09-16/run-isolated-api36-baseline.py
```

## Residual risk

2026-09-16所有者随后授权接手剩余WIP，Runtime标题修正已随所属测试收口，见[接手记录](../evidence/development/wip-takeover-2026-09-16.md)。真实账号、物理设备、长稳和单独的重启协议仍按各自profile记录，条件跳过不代表通过。

## Related records

审批建议与新增工作的边界见[审批体验复核](../evidence/development/approval-experience-review-2026-09-16.md)。该方案不扩大ALLOW或Plan批准的执行授权。
