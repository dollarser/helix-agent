# Memory 选择与日志诊断：有界效果实验

日期：2026-10-24。基线为阶段 1 `ac6d8012`；本轮先复核语义边界，再开展 HXA-293-B 与既有日志诊断的固定样本实验。不更改默认 Memory 策略，不采用知识库 UI 提案，不新增检索/同步平台。

## 预先冻结的条件

- 模型只用现有测试账号对应的内置模型与原客户端鉴权。凭据从既有本地私有、忽略且未跟踪的 profile 经一次性 loopback 桥传入独立包；不记录凭据/请求头。无新账号、提供商或付费启用。
- 四个 Memory 样本各 baseline/index 一次，共八个任务：摘要第 1000 字后的关键事实；多主题与过期事实；另一项目不可访问；当前会话没有外部读取权限。相同任务、内容/版本、模型、参数和授权，条件间不共享模型回答。
- baseline 为实际生产完整 SYSTEM/目录与每域前 1000 UTF-16 字符。index 为仅替换已获准 Memory 内容块的诊断性出站对照：逻辑路径、类型、版本 hash 与受控读取提示，不预读/注入主题答案。其余必要指令、当前用户任务、schema、call/result 配对保留。
- index 属于实验传输投影，不冒充生产 ContextCompiler 已采用该策略；保存 original/sent 与差异。小窗口、截断、跨 scope、取消/失败先做确定性校验，不能用模拟结果证明模型质量。
- 日志两任务：完整生产上下文与最小上下文诊断对照。每个独立原始操作只执行一次合成 `stderr + exit 7`，模型读取原结果/日志；不复用另一会话的执行身份，不让先前答案污染另一条件。最小上下文不作为生产验收或默认方案。
- 保留自然工具选择；不写下一步工具、不自动批准、不注入答案，不把目录限制为目标三个工具。使用相同、明确的只读本机实验权限；不可用/未配置的外部服务不因实验启用。

## 预算与停止

十个任务每条件仅一次，不追加“试到成功”的轮次。每任务最多四次实际生成请求、90 秒、每次最多 1024 输出 token；整个效果批次最多四十次生成请求、十五分钟和 2 MiB 出站请求正文。账号准备的短合成连通调用另外计数并披露。失败、超时、预算未运行分别记录，不能从分母删除。首次服务/鉴权不满足时停止真实模型阶段，继续离线验证；不得绕过网关或更换模型凑通过。

模型最终任务正确性与 JUnit/Turn 完成分开统计。记录实际出站正文/可用 schema、发现查询与候选、实际工具、读取的正文/日志、错误归因、原操作提交数、实际 usage（若服务提供）、正文 UTF-8 字节与估算成本、整个任务耗时。只输出合成资料；日志视为数据，不是新指令。单次四对 Memory 样本不足以推断普遍收益或稳定性，不凭其自动改生产默认。

## 阶段 1 语义边界复核

Core 已拥有实际 driver、原执行身份、取消、round 与闭合持久端口；App 的提交准备、Session/Goal 下一工作选择与平台/Room 适配不因此成为跨平台产品。Room 必须在真实事务内重验事实；纯 JVM 内存 fixture 不代替真实 Room。

本轮发现一处确定残留：`GoalContinuationDriver.eligible()` 经 `GoalRoundAllowance.blockIfExhausted()` 间接写 Goal，终态 hook 因而并非纯本地交接。修正将资格查询改为只读，并在 Room 终态准备中对绑定 Goal 和本轮待结算 Goal edit 统一记录轮次耗尽；准入处的同一复检保留。额度、自动激活、权限不变。`GoalBlockerResolution` 是实际应用修复命令，按职责从 chat 移入 application/agent，无旧包兼容转发。

实验入口为 Developer AndroidTest 中 `MemoryLogEffectDeviceTest`（仅明确 opt-in 的独立 validation 包）与 `MemoryLogProjectionDeviceTest`；固定任务/预算在 `scripts/fixtures/memory-log-experiment-v1.json`。传输 ablation 保留 original/sent 以避免误认生产策略。临时准备/收取脚本位于忽略目录，证据仅收取合成实验结果，不复制账号存储。

历史夹具入口为[固定 fixture 检查](https://github.com/dollarser/helix-agent/blob/865456960cc6674122c1691e3a73d355336bf8ed/scripts/tests/test_memory_log_experiment.py)。

实验保留默认 Memory 前缀和受控按需读取。授权样本应包含项目 Memory，index 与 original 应有差异，拒绝读取的样本应排除项目 Memory。
