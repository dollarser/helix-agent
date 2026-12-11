# HXA-200 整体验收复核（2026-09-15）

以下记录对应 `397608fc` 时发现的缺口。后续修复见 [HXA-200 完成记录](../../completion-records/HXA-200.md)。

## 原审计缺口

ADR-PERMISSIONS-003第8条要求记录生效偏好、来源、规则/修订及实际决定与原因。当前偏好持久表有ID和revision，但 `ToolApprovalPreferenceRepository.toRecord()` 输出的 `ToolApprovalPreferenceRecord` 只有偏好、scope和contractHash；ID、revision、scopeRef没有传至决策快照。

`DispatchAuditEvent` 与 `StorageAuditSink` 的持久payload未包含这些偏好来源信息。`DecisionSource.USER` 不能区分明确ASK、失效ALLOW、默认ASK以及命中的规则版本；审批卡说明文字也不能代替持久结构化证据。

修复要求保留命中记录身份、范围和修订，分别记录呈现审批卡时与最终执行开始时的决策快照，避免重验覆盖旧卡含义。采用脱敏、白名单字段并兼容历史payload；先评估现有payload承载能力，不预设必须升级Room。真实Room回归须覆盖偏好翻转、失效ALLOW、UNSET/NEW_DEFAULT、删除/重置与重启后可读性。

## JGit 是否需要修复

当时锁定的 JGit 6.10.0.202406032230-r 含 `NoCheckX509TrustManager` 和 `TransportHttp.disableSslVerify` 分支。审查只读 Git 时需分别核查打包内容、传输入口与从用户仓库配置可达的调用路径。



历史 R1 的工作范围见 [HXA-206](../../completion-records/HXA-206.md)。恶意配置和 filter/transport 边界的局部修复见[Git filter 修复](../../bug-fixes/2026-09-21-readonly-git-filter.md)。未使用全局 TrustAll suppression 或未经验证的依赖升级替代修复。

## 复现与交接

在工作树根目录、项目支持的JDK17和Android SDK环境执行：

```sh
./gradlew spotlessApply :core:policy:test --console=plain
python3 scripts/debug/2026-09-15/verify-apref-closeout.py --storage
./gradlew spotlessCheck detekt --console=plain
./scripts/check-all.sh --source
git diff --check
```
