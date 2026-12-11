# 提交快检与 199/206 验收分支整合

日期：2026-09-21。所有者授权先优化本地/CI 分工，再合并验收分支、推送并验证远端。

## 优化取舍

- pre-commit 只做 index 中新增/修改 blob 的已知密钥模式和空白/冲突标记检查，不运行 Gradle、网络或完整仓库契约。常规 3 秒是反馈目标；超时不静默跳过，扫描器/读取错误不放行。部分暂存、二进制、符号链接和特殊路径都有回归。
- i18n/ADR/跨文件一致性继续由完整 source 门禁验证，不将它们称为不可逆失误；本地定向验证、HXA 完整主机/设备验收仍保留。
- CI 保留既有 source/debug/full 分层。补齐 full 的实际 Release APK 边界检查，不把“构建 Release”误认为“扫描过 Release”。本地 `--all` 同步包含该检查。
- 可选 `.githooks/pre-commit` 已入库，本轮 commit 通过 `git -c core.hooksPath=.githooks commit` 实际执行；未覆盖可能被其他 worktree 使用的共享 hooks 配置。远端不信任本地 hook 作为通过证明。

实现与用法见[CI 分层](../../development/verification-matrix.md#history-ci)。本轮没有改变 Android runner 平台、删除 JVM 测试或放宽 lint/制品断言。

## Git 与远端

main 从 `215b7d81` 快进到 `995c9baf`，包含验收提交 `b84d38d1` 与快检/CI 修正提交 `995c9baf`；已正常 push，`ls-remote` 确认远端 main 与本地相同。没有 force push，也未合并独立的 HXA-126 OAuth 工作。

随后仅提交状态与复核文档；该文档提交由独立 source CI 验证，不冒充重复执行 full。HXA-126 候选的合并阻塞另见[复核记录](hxa-126-merge-review-2026-09-21.md)。
