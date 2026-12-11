# HXA-234：纯 Core Loop 与上下文等价迁移验证

## 生产接线与修复

唯一 `AgentLoop` 已迁到 `core:agent`，经中立模型、日志、预算、执行、输入和事件端口运行。`AgentLoopHost` 仅保留 Android 装配与 Goal 计时，原 App Loop 删除。Core 无 App R、ProviderService、Room Entity 或 UI；协议继续复用 ModelProvider，没有另一条 Loop、权限系统或持久数据库。

`AgentToolGateway` 接收 session/Turn、调用及冻结配置，不接收 TurnEntity/TurnCoordinator。ChatToolCalls 复用原调度/授权/结算；ChatToolMessages 独立承接原消息编码。结果核对原本地调用顺序，再使用原协议 ID 回填。

终态 AgentTurnStore 命令进入原 Room 事务，一次处理正文、Turn、ModelCall、GoalRun；区分 Applied/AlreadyApplied/Conflict/Unavailable，存储异常不伪装成功。Steer/最终回答的父事务、用户停止优先级及 UNKNOWN 不变。修复了写正文前缺少显式 session/Turn/ModelCall、phase/step/活跃调用校验的边界；重复返回原持久结果，错归属/旧步骤不更新任何行。

首个及后续 ModelCall 发布时，数据库步骤原本可能落后于内存直到流开始。现将调用身份与步骤同事务发布，避免发送前取消被新严格校验误拒绝。

上下文采用宿主有界快照 → 纯 ContextCompiler 选择/容量 → Core 压缩周期 → 原日志事务。保留来源、恢复过滤、工具配对；正常请求的权限/附件/存储 I/O 仍在宿主。原 Prompt、预算、保留顺序和收益阈值未调整，App 旧选择算法已删除。迁移中补上解码失败事实：选中的损坏行仍拒绝，恢复规则排除的前序执行协议不会因提前解析阻断有效请求。

八组原纯逻辑测试完整迁入 Core；包含 App 历史编解码的 LocalToolCallBatchTest 保留在 App。评测清单四处类名迁移，八个 case 与方法断言保留。十一处历史源码链接固定到迁移前 Git 文件，未改写旧结论。Core JSON 直接依赖仅补齐已有 1.9.0 锁记录，没有升级依赖或放宽全局规则。

## 主机验证

```bash
python3 scripts/with-host-slot.py -- ./gradlew spotlessCheck test detekt \
  :app:lintConsumerDebug :app:lintDeveloperDebug \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest \
  --continue --console=plain
bash scripts/check-all.sh --source
bash scripts/check-all.sh --artifacts
git diff --check
python3 scripts/with-host-slot.py -- ./gradlew spotlessCheck --console=plain
```

`TurnCommitStoreDeviceTest` 用真实 Room 检查错归属、步骤与 phase、活跃调用冲突、重复提交、取消、事务回滚和下一步骤身份；压缩和分叉使用相应回归。编译 AndroidTest APK 与执行这些断言分别验证。

R2-A 验证迁移前后的行为等价。token、延迟、真实模型轨迹及资源压力需独立测量。后续任务见[开发状态](../../development/status.md)。

2026-10-01 核对官方 [Codex App Server](https://openai.com/index/unlocking-the-codex-harness/)、[Anthropic 长任务 Harness](https://www.anthropic.com/engineering/effective-harnesses-for-long-running-agents)、[上下文工程](https://www.anthropic.com/engineering/effective-context-engineering-for-ai-agents)。采用共享核心/宿主适配、持久真实结果、分阶段回归和有界上下文方法；未复制外部代码，未据此引入桌面服务部署或强制业务流程。
