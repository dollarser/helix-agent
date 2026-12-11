# HXA-193 收口证据：升级恢复验证与完整本地验收（2026-09-18）

本记录属于 HXA-193 收口轮（第二个执行者，worktree `Helix-runtime-search`，分支 `codex/runtime-closeout-session-search`，基线 `c33cb893`）。前序 CI 现场复核见 [ci-runtime-assets-2026-09-17](ci-runtime-assets-2026-09-17.md)；本轮聚焦该记录留下的两项开放项中的可执行部分：**升级后已有用户数据/配置/结果/旧验证锚的恢复验证**，并补齐实际 CI 最终状态与本地全门禁。

- 不降低任何 hash/ELF/许可证门禁；未修改 lock；未做依赖升级（现有锁定固定归档路径已验证，升级不满足"真正需要"）。
- 开放边界（外部、既有、明确记录）：默认滚动镜像 Docker 重建仍无法取到锁定的 `xz-libs 5.8.3-r0`（上游镜像状态）；设计上的持久路径是锁定固定归档（CI `runtime-assets` 与本地均按其验证），详见[边界](#边界与外部事实)。

## 本轮新增测试（实现要求，非既有证据）

`app/src/androidTestDeveloper/kotlin/com/helix/app/proot/UpgradeRecoveryDeviceTest.kt`，通过 `scripts/verify-integrated-runtimes.py` 的 CASES 并入规范套件（该脚本 docstring 32→35）。设计依据真实源码核对：journal 位于 `<app filesDir>/provider-v1/codex-model-jobs/<jobId>/record.json`（`CodexPayloadJobStore` → `CodexModelJobStore(File(root,"provider-v1"))`），`recoverInterrupted` 仅在 `:subscriptions` 冷启动（runner init）结算非终态记录，终态记录原样保留，重复提交只返回 Duplicate 不重跑。

1. `priorVersionSucceededJobKeepsResultAndReconcilesExactlyOnce`：种入上一版本的 SUCCEEDED 记录与 `events.json` 结果字节（经真实 codec 编码、sha256 自洽）→ `debugKillRuntime` 强杀 → 冷启动后 `fetchResult` 原样取回结果（服务端 `require(sha256==outputSha256)` 与客户端再校验双层通过）→ `query` 仍未 reconcile → `reconcile` 恰好投递一次并结算 `reconciledAtEpochMillis` → 二次 `reconcile` 无事件；全程状态保持 SUCCEEDED，无重放。
2. `priorVersionHalfDoneJobSettlesInterruptedWithoutReplay`：种入上一版本的 PENDING 记录与部分 `request.json` → 冷启动 `recoverInterrupted` 结算为 INTERRUPTED（`terminalAtEpochMillis` 置位）→ `reconcile` 事件为 null → 状态不再变化，未重新执行。
3. `existingConfigAndUserDataSurviveRuntimeRecoveryCycle`：宿主 SharedPreferences 配置与用户数据文件在强杀+冷启动恢复周期后逐字节可读且内容不变；服务对未知 job 返回 Unknown（恢复后仍正常应答）。

旧验证锚（`proot-runtime/verified-runtime.json`）不激活新环境的断言由套件内既有 `IntegratedRuntimeDeviceTest` 覆盖，本轮不重复实现。

## 边界与外部事实

- **默认滚动镜像重建（外部、既有、未闭合）**：上游 Alpine 滚动镜像已不提供锁定的 `xz-libs 5.8.3-r0`，默认 Docker 重建路径 exit 2（本轮现测复现）。`build-proot-assets.sh` 的设计即以此为界：可变镜像不是持久归档，锁定固定归档 + 最终 raw-tar hash 是权威，CI `runtime-assets` 与设备安装路径均走锁定归档并已验证。不修改 lock、不降低校验、不做"为过而升级"。
- 真实订阅行为归 HXA-190；签名身份与发行归 HXA-122/121；本轮不覆盖。

## 复现入口

```bash
# 资产（锁定归档路径）
HELIX_ROOTFS_ARCHIVE=<已验证锁定 tar> scripts/build-proot-assets.sh
# 35 例设备矩阵（独占 AVD/端口）
bash scripts/debug/2026-09-18/run-193-integrated.sh <AVD> <port> <output-dir>
# APK 边界
python3 scripts/verify-integrated-runtime-apks.py [--build-type release]
# 门禁
bash scripts/check-all.sh --source
bash scripts/check-all.sh --artifacts
git diff --check
```
