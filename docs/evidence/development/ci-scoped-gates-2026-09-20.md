# CI 分层验证（2026-09-20）

实现提交：`eeb5f04d`。设计与使用见 [CI 分层](../../development/verification-matrix.md#history-ci)，当前能力与验证边界见[当前状态](../../development/status.md)；后续任务由当前用户授权确定。不修改应用行为，不重新声明任何 HXA 设备或发行验收。

重型命令经现有 `with-host-slot.py` 串行运行。缓存损坏、错误下载与网络失败由合成 fixture 检查，真实资产补验使用固定锁；没有使用账号或模型调用。

早期验证发现仓库不存在 Release unit-test task；已移除不适用的排除参数。最终 Debug 命令保留全部既有 `test`，只减少 Release lint/assemble；不是删除或跳过测试。`--all` 的测试、完整构建与分析语义保留。

<a id="history-ci-parallel-gates-2026-09-18"></a>

## 远端 CI 收尾与并行门禁

日期：2026-09-18。范围是现有主机 CI 的调度与诊断，不关闭设备、账号或发行验收。

### 优化实现

先在 Ubuntu 执行源码契约、Wrapper 与变更范围空白检查；失败即不启动资产或 macOS 构建。资产仍由固定 arm64 构建流程准备并核对哈希，不更改锁定内容。

两个 macOS job 并行：`analysis` 执行 Spotless、detekt、所有模块 Debug/Release lint 及双 flavor lint；`tests-build` 在一个 Gradle 图中执行所有单测及双 flavor/Runtime Debug/Release 构建，然后检查依赖锁和原 APK 边界。`fail-fast: false` 让另一半继续产出诊断。并行上限为两份 macOS 作业；这可能增加编译和 runner 总用量，优化目标是反馈等待时间，不声称计算成本下降。

保留名为 `verify` 的统一门禁，只有 source、runtime-assets、两个 Android 分片全部成功才成功；依赖失败、取消或跳过均不能变成绿灯。`check-all.sh --all/--build` 继续覆盖原完整集合，新增两个模式供 CI 分片复用，没有删减检查。

每阶段使用 `ci-run-gate.sh` 保留真实退出码，生成独立日志、秒数与状态；即使失败也上传日志和测试/lint 诊断，保留一天。push 的 whitespace 检查覆盖 `event.before..HEAD`，修正旧实现只检查最后一个提交的缺口。

### 验证

```sh
python3 scripts/debug/2026-09-18/verify-ci-gates.py
bash -n scripts/check-all.sh scripts/ci-run-gate.sh
./scripts/ci-run-gate.sh --source
```

工作流改动见 [PR #2](https://github.com/dollarser/helix-agent/pull/2)。
