# HXA-196：跨调用执行占用切片

日期：2026-09-18。基线：`ea60a282`，独立分支 `codex/hxa-196-product`。这是生产接线的前置切片，不是 HXA-196 完成记录。下文执行互斥与占用模型仅描述当时实现；当前并发约束以 [AGENTS](../../../AGENTS.md#product-and-architecture-invariants) 和有效 Runtime ADR 为准，不据此恢复全局写入锁。

## 实现与边界

`ExecutionOwnership` 接入生产 `ToolDispatcher`，在实际 executor 线程内部取得占用。取消或超时先返回时，只要 executor 尚未退出，占用仍保留；普通读之间是否冲突沿用平台效果分类。

异步启动执行器可以在提交 IPC 前将独占许可转为持久 `executionId/generation`。启动调用返回不会清除该身份；只有原执行对账结算才能释放。启动线程尚在运行时不能结算，旧 generation 不能释放新身份。主进程使用原子替换和文件同步持久化身份，损坏或写入失败不会被解释为“空闲”。这个文件不复制 Runtime 状态、日志或结果，也不授予权限。

当前没有生产异步执行器调用转移接口。后台 start/status/cancel、绑定校验后的控制入口、任务投影、结果导入和 Goal 重叠时间结算仍待实现。设备用例以合成身份验证真实 Dispatcher 与 Android 文件系统，不启动 Runtime，也不代表进程死亡、锁屏或 Doze 验收。单个手动 PTY 和会话 JSONL 导出未实现。

## 验证

通过共享主机锁执行以下命令。

```sh
./gradlew spotlessApply
./scripts/check-all.sh --all
./gradlew :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest
```

```sh
python3 scripts/debug/2026-09-18/with-host-slot.py -- bash -c 'set -e
bash scripts/debug/2026-09-18/run-execution-ownership-device.sh hxa196-ownership-v3
python3 scripts/debug/2026-09-18/summarize-execution-ownership.py hxa196-ownership-v3'
```

## 当时的下一切片

优先完成后台 Job 的预算归属和绑定恢复，再接异步工具。Goal heartbeat 与 Job 重叠的时间不得重复计费，Turn 返回后的后台时间不得遗漏；查询不得续租，未知提交不得重放。结果导入完成前仍须保留冲突执行限制。真实物理设备后台验收独立保留。
