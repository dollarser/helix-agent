# HXA-236：J1 基础观察与有界等待阶段验证

本页记录基础等待阶段的设计。后续上下文投影和进展判定见[统一观察上下文](hxa236-context-progress-2026-10-01.md)。

## 已接入的生产范围

`DetachedJobRegistration` 将原 Linux start/status/cancel/collect 与 `jobs.await` 注册到同一 ToolRegistry；status/await 使用 `JobObservationService`，cancel/collect 保留原控制、授权和结算路径。模型只传原调用句柄，`LinuxJobObservationPort` 校验会话、Turn、执行、Job 和输入指纹；fork 不因此取得原执行控制权。

`ToolDispatcher.dispatchCompletion` 仅对可信宿主创建的观察执行器走异步完成路径，仍经过原 schema、能力、权限、审批、准入、输出校验和审计。`ToolScheduler` 在观察期间释放业务槽，按原调用顺序回填。普通工具不因名字包含 await 获得无副作用超时待遇。

`JobObservationWait` 区分 ANY/ALL 满足、等待到期、来源不可用、需核查、资源饱和和取消；`JobQueryLane` 保留尚未实际返回的物理查询占用。观察逻辑结束不取消原任务、不续租、不导入输出、不释放原 execution owner。`BackgroundJobActions` 分离一个查询槽和一个控制槽，晚到查询不覆盖新控制回执。

生产边界沿用 HXA-236：最多 16 个观察者、每会话 4 个、每次 8 个句柄、最多两路无排队物理 query、内部等待 15 秒、单 query 观察上限 2 秒、外层收尾预留 250ms。参数及权限来源仍由宿主控制。

## 复核与回归范围

本次直接复核 `ToolDispatcher`、`ToolScheduler`、`JobObservationService/Wait/Executor`、`JobQueryLane`、`LinuxJobObservationPort`、`BackgroundJobActions` 及 PluginRegistry/PluginService 的相关接线。对照测试检查单次结算、发布前原绑定/权限重验、共享查询的观察者取消隔离、IPC 占用与控制容量隔离、插件停用及重新启用不复活旧 binding。

前期已修复的共享查询取消误伤、发布前复核缺失、查询阻塞取消入口、迟到回执覆盖及配置上界仍由原测试保护；本次未重新计作新代码交付。没有修改生产代码、放宽权限或增加执行管线。这是有界集成复核，不是整个工作树逐行审计或所有并发时序正确性的证明。

## 基础阶段的后续工作

1. **J1-3 统一观察候选。** 当前等待结果通过普通 ToolResult 持久回填；`ContextCompiler` 仍是有界历史压缩选择，没有独立 JobObservation 候选、变化摘要和 revision/resultRef 的自动纳入。按 Harness 第 8.6 节、第 16 节、第 18 节 接同一上下文端口，不新建第二历史；自动纳入不能自行激活新 ModelCall。
2. **可信类型的无进展判定。** `DurableToolLoopProgress` 仍有 `LIVE_OBSERVATIONS` 名称白名单，尚未完成按受信任观察类型处理 RUNNING 的契约。后续覆盖稳定 RUNNING、WAIT_EXPIRED、真正停滞和普通同名工具，不能仅添加 `jobs.await` 名称豁免，也不能把变化的时间戳当实际任务进展。这是实现契约缺口，本次未复现或宣称已修复用户任务误停止。
3. **联合反例与设备旅程。** `JobAwaitLoopDeviceTest.loopAwaitsOriginalExecutionThenCollectsVerifiedOutput` 以脚本模型连接 Provider、Core Loop、Dispatcher 和 Runtime，核对原调用身份与输出哈希。联合路径还需覆盖 fork、换目录、插件停用、重开、取消和迟到回包。

## 实践参照

2026-10-01 重新读取官方 [Codex App Server](https://developers.openai.com/codex/app-server) 的原进程身份与独立查询/终止入口、[Claude 后台命令](https://code.claude.com/docs/en/interactive-mode#background-bash-commands) 的任务 ID/结果观察，以及 [Anthropic 长任务 Harness](https://www.anthropic.com/engineering/effective-harnesses-for-long-running-agents) 的逐项推进和明确交接。采用职责和验证方法，不复制桌面超时/续期政策，不把外部文档当作 Android 设备验证。
