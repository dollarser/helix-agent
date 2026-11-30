# ADR-RUNTIME-003: QuickJS 隔离执行底座

Status: accepted
Date: 2026-09-16
HXA: HXA-050
Deciders: Project owner（当前有效决定；授权按需求合并重编，不新增功能接受范围）

## Context

端上 JavaScript 需要可取消、有资源限制且不继承应用权限的执行域。

## Decision

采用 Cash App Zipline 的 QuickJs 作为解释执行底座，确切版本由依赖清单与锁文件维护，升级必须验证 native/ABI、许可证和执行约束。

- 省略 `access` 时按用户设置选择进程：原生访问开启时使用非导出、非 UI 的应用 UID 私有进程，关闭时使用 isolated UID。显式 `access=isolated` 总是选择隔离进程；显式 `access=native` 仍须原生访问已开启。应用 UID 脚本可直接调用文件、网络和 Java/Android API。
- “脚本调用工具”在未保存设置时默认开启，保留用户显式关闭值；开启时，宿主为符合条件的任务提供 `helix.call`。脚本每次请求都经原 session/Turn 的 Dispatcher 检查会话权限，按需审批并记录审计。这不授予原生访问，不因 Runtime、Skill 或扩展元数据覆盖用户撤销。关闭及重新开启使用新的授权修订，不能复活旧桥。
- 未保存设置时原生总开关默认开启，不覆盖显式关闭；可用性不等于运行授权；现有工具审批和会话策略仍在执行之前生效。执行客户端在绑定前检查用户设置，并在等待中检查授权修订；撤销后旧执行不可因重新打开而恢复。原生进程最终回收，已发生的副作用仍如实保留，不能标记为回滚。
- 原生进程使用独立于主 Looper、Binder 池及脚本执行线程的单次看门狗。绑定时设置 45 秒最大存活期限，合法执行只可缩短到请求截止时间加 2 秒；收到终止通知后由该线程结束自身进程。客户端单向发送终止通知后，必须观察原始 Binder 死亡才能释放当前执行线程的 effect permit；控制回复、发送失败、普通 RemoteException、超时或线程中断都不是退出证据。清理异常在死亡确认后仍传播，资源最后释放。不以 PID 猜测或杀死可能复用的进程，不将进程终止表述为外部副作用回滚。若内核冻结等导致没有死亡证据，外层可超时返回，但许可继续保持；不承诺任意系统故障的固定墙钟结束时间，也不据此关闭宿主进程骤停、跨进程子任务或 OEM 故障矩阵。
- 原生执行与主应用共享 UID，能够访问应用私有数据；总开关不是对恶意原生脚本的凭据隔离边界，只适用于用户授权运行的可信脚本。Android 系统权限仍有效，不提供 root 或隐藏 API 绕过。
- 每次执行创建全新 QuickJs，在专用执行线程上创建、使用和 close，设置 memoryLimit、InterruptHandler 与栈限制。native 线程栈必须满足引擎要求，设备验证确定参数，不能在任意线程初始化后跨线程执行。
- 输入采用严格封装与常量数据，不拼接未转义代码；当前引擎的动态编译禁用行为必须有攻击测试，依赖升级不得默默打开 eval 等路径。
- 取消、预算超限、异常、进程死亡均有明确结算，输出有界且不可信。Code Mode 的文件/网络回调不是现有隔离解释器的隐含能力。

## Alternatives considered

自写 JNI/解释器增加 native 维护；主进程执行或给隔离脚本常驻特权桥破坏边界。不为宿主 Code Mode 预先开放文件/网络回调。

## Consequences

同一主题使用一份有效契约，避免并行实现各自解释权限和生命周期。代价是实现、UI、数据与恢复需要一起验证；accepted 表示决定，不代表相关任务全部完成。

## Verification

本次为现行决策整理，不新增功能通过结论。实现范围与实际命令结果以[实施状态](../../development/status.md)、对应 HXA 及完成记录为准；修改本契约后须覆盖成功、失败、取消、边界和恢复，不能用文档门禁代替设备/功能验收。

### JavaScript 异步执行的验收条件

脚本可在函数体使用 `await`，也可直接返回 Promise。根结果兑现后才编码为 JSON。`helix.call(tool,args)` 保持同步；`helix.callAsync(tool,args)` 返回 Promise，两者使用相同的子工具状态、身份核验、审批、结果收据与审计。多个独立调用可用 `Promise.all` 等待；返回数组遵循提交顺序。单个子工具返回失败状态时，脚本仍需检查该状态。等待期间沿用原墙钟截止时间，撤销后不得重放。根失败时已发起子操作的结果归各自调用记录。

Playwright 的 `browser_evaluate` 等待脚本返回的 Promise；Anthropic 的程序化工具调用在代码内并发发起独立工具请求并等待结果。两者分别为根结果与并发子调用提供同层先例。Helix 在引擎所属线程驱动 QuickJS 的待执行任务，在工作线程等待 Binder 子调用；审批与文件版本证明继续由原会话的宿主处理。[Playwright 工具实现](https://github.com/microsoft/playwright/blob/a804c193562095b0da20e5d4679fa87e4c8e5563/packages/playwright-core/src/tools/backend/evaluate.ts#L49-L64) · [Anthropic 程序化工具调用](https://platform.claude.com/docs/en/agents-and-tools/tool-use/programmatic-tool-calling) · [QuickJS 对照实验](../../../scripts/experiments/quickjs-async/README.md)

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## References

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## Decision history

### 2026-12-01 用户脚本的运行时异常位置

`code_javascript_run` 在错误详情中报告可取得的异常类型和从 1 开始的 `code` 行号。包装层用自身前缀的实际行数换算引擎栈帧，只展示落在用户函数体内的位置。没有可用位置时保留原错误信息。API 36 Developer Debug 使用的 QuickJS 在 `await` 后调用不存在的数组方法时只提供行号。同步抛错、异步恢复后的错误和既有异常边界由 API 36 隔离服务的协议与 ABI 用例验证（37 项通过）。设计依据是让模型能修正失败调用的具体位置。[Anthropic 工具设计实践](https://www.anthropic.com/engineering/writing-tools-for-agents)

- 2026-09-30 Runtime 矩阵修复：原生脚本提交前保留已有 ExecutionOwnership 的持久原身份；宿主重启只能查询/退役原 singleton，不能重新提交脚本；真实退出后 CAS 释放物理 owner，不清除 UNKNOWN 副作用事实。非法/部分 EXECUTE Parcel 和拒绝的 envelope 均关闭已接收 PFD。主机恢复对象重建与实际 Android 进程死亡分别验收，见[故障矩阵](../../evidence/development/runtime-fault-matrix-2026-09-30.md)。

- 2026-09-30 后续优化：将上一轮“等待同步 terminate 调用返回”强化为“单向终止通知 + 独立服务看门狗 + 原始 Binder 死亡确认”。补充实际 effect permit 的中断/控制失败交错单测，以及成功和阻塞原生调用返回前死亡的设备用例；设备用例只编译、未执行。取消意图不依赖中断通知成功，不能把通知失败伪报为已经超过运行期限。

- 2026-09-30 审查修复：原生输出文件在分配前校验可信字节上限，定长读取并检查 EOF；interrupt 改为单向通知，不同步等待中断回复；native terminate 保留终止调用返回前的执行线程所有权，不能仅将终止消息入队就释放 effect permit。控制消息入队不等于执行器已停止，不证明副作用回滚；保留 UNKNOWN 结算。此修改不承诺任意 Binder/内核故障的固定结束时间，设备故障注入本轮未请求。

- 2026-09-30：所有者接受原生总开关方案；默认隔离路径保留，新增用户显式原生授权，不声称网络/文件/Android 三类独立隔离。设备验证推迟至 QuickJS 完成后另行授权，主机验证不代表设备通过。

## Decision history — 2026-11-01：任务内统一工具调用

Owner 要求参考 Mika 的脚本工具桥。新增独立、默认关闭的用户“脚本调用工具”开关；当时还要求模型逐次选择，此要求已于 2026-11-30 移除。隔离 JS 保持原 isolated UID，仅获得按次 Binder 回调 `helix.call(tool,args)`，不切换原生执行、不暴露 `native`；原生开关仍独立。宿主先读取已绑定服务的 PID/UID，再按 Binder 内核调用身份核验。回调绑定原 session/Turn/toolCall、模式、取消和 deadline，经现有 ApplicationToolGateway、调度器、Dispatcher、会话授权、批准与结果审计；脚本只能提供业务参数，不能提供身份或权限事实。

桥不授予工具白名单之外的新能力，实际可调用集合由当前注册表和用户权限决定；不把 cwd 当授权边界。子调用有独立持久结果和原调用关联审计，模型仍消费外层脚本结果；不能用外层成功抹去子调用 UNKNOWN。撤销、任务结束或进程死亡使旧桥失效，不自动重放。任何已进入工具执行的异常、超时、取消均不能凭脚本进程退出声称副作用回滚。版本保持 1。


## Decision history — 2026-11-05：脚本调用工具默认开启

Owner 明确要求设置 → 运行环境中的“脚本调用工具”默认开启，替代 2026-11-01 的默认关闭决定。只改变未保存值时的默认可用性，不覆盖用户显式关闭，不自动创建执行或子调用审批。当时的逐次选择（2026-11-30 移除）、原调用身份、活动任务、工具注册、会话权限和逐次审批/核验审计继续生效；JavaScript 原生访问仍默认关闭并独立授权。格式非法的已保存值继续报错，不静默回退为开启；关闭后旧 revision 即撤销，重新开启不能恢复旧桥。配置、协议和工具版本保持 1，不引入迁移链。

本次改动通过完整双渠道 Debug 门禁和测试 APK 构建。Helix_API_36／API36 Developer 的 3 项设备检查通过：缺省开启、显式关闭跨实例保留、关闭/重开使旧 revision 持续失效；非法保存类型拒绝读取；运行环境开关加载为开启且原生访问保持独立。测试使用自建偏好命名空间并清理，实际脚本/原生访问设置文件逐项核对未改写，语言和原会话启动/模型项保留。源码、安装包身份和原始结果在 ignored `build/script-bridge-default-*`。本轮验证默认值和设置/撤销边界，没有运行真实脚本子调用、远端模型、真机或 Release；未提交、推送或发布。

### 2026-11-30 异步执行的设备验证

API 36 的 QuickJS Debug 运行时测试用同一测试 APK 验证了执行控制、ABI、执行协议和产物核验：4 vCPU / 4 GiB 下四组 48/48 通过；按原 2 vCPU / 2 GiB 配置独立运行执行控制组，8/8 通过。两组均使用原执行期限和状态断言。复测短期限用例时，先结束并行的重型宿主构建，并分别保留绑定结果、执行状态和设备调度记录。历史启动 ANR 的处置结论见[专项收尾记录](../../evidence/development/quickjs-file-processing-closeout-2026-11-30.md#quickjs-冷启动-anr)。

API 36 Developer Debug 的正式应用入口回归 18/18 通过。隔离与原生模式均验证了并发子调用、根 Promise 的结果和子调用审计。隔离模式还验证了异步写入独立审批，以及写入完成后根 Promise 永久等待的情形：父审计为 `TIMEOUT`，原 `write` 子调用仍为 `COMPLETED`，文件保留已写入内容。

## Decision history — 2026-11-30：由宿主提供任务内脚本工具入口

移除模型侧的工具桥参数。用户开关控制入口是否可用，宿主核验原任务身份。批准执行脚本仅覆盖该次执行，每个子调用仍按其工具、参数及原会话权限独立裁决。隔离 JavaScript 不能直接联网；选择原生访问时，审批卡仍提示可使用应用权限直接联网。

本地 API 36 Developer Debug 的 7 项设备检查覆盖隔离 QuickJS、PRoot 中的 Python 与 Node、后台 Job、Skill、关闭后的纯计算、撤销、并发和子写入审批。另一次登录账号模型 `gpt-6-luna` 的脚本旅程完成交付，父子审计确认三种运行环境各自调用一次 `time_now`，Skill 产物已读回。该旅程在提示中指明了三种语言及调用形式，验证的是实际执行与交付。

Anthropic 的工具定义通过 `allowed_callers` 指定可从代码调用的工具，模型在代码内直接调用函数。Mika 的 `runScript` 从宿主获得 `SubActions` 和工具表，`phoneHandler` 校验目标后派发子调用。Helix 沿用宿主提供入口、脚本按需调用的方式，避免模型因遗漏参数而无法使用已开启的能力。Android 进程身份、用户撤销与逐项会话授权沿用本 ADR。[Anthropic 程序化工具调用](https://platform.claude.com/docs/en/agents-and-tools/tool-use/programmatic-tool-calling) · [Mika 固定版本脚本入口与子调用](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/core/src/main/kotlin/com/wangzan101/mika/core/cap/sandbox/SandboxTools.kt#L155-L199)

### 2026-11-30：原生访问设置缺省开启

Owner 授权改变未保存设置的缺省值，不改变调用的 `access=isolated` 缺省值。与 [Codex 的 sandbox 和 approval 分层](../../evidence/research-history/execution-engine-comparison.md) 一样，运行环境可用不等于批准当前命令。Helix 的 app UID 可实际读取私有数据，不能按源码推断脚本无害：缺省会话 `APPROVAL_REQUIRED` 对命令和未确定外部效果要求精确审批，只读模式拒绝；用户明确配置所有相关效果为 ALLOW 时可免卡。显式关闭仍优先于这些规则，重新开启不会续期旧执行。

### 2026-11-30 原生执行默认值

Owner 选择一次授权覆盖脚本直接执行的操作。宿主在聊天工具参数准备时读取原生开关，将具体模式写入原调用参数；审批展示、效果分类、审计和执行使用同一值。新安装缺省开启，显式关闭保留。`helix.call` 仍使用原会话的工具调度。

### 2026-11-30 大文件工具说明

[Claude Code Read](https://code.claude.com/docs/en/tools-reference#read-tool) 向模型说明单次读取预算和分页方式。Helix 脚本桥的每条 JSON 请求和回复各有 256 KiB 预算。处理较大文件时，脚本用 `read(offset,maxBytes)` 分页读取。顺序生成新文件可用 `write` 创建首段，再按[文件工具的追加契约](../workspace/002-manual-files-and-recovery.md#decision-history--2026-11-30向已存在文件追加文本)逐段写到末尾；替换已有内容可用 `edit`。完成后核对落盘文件。脚本返回值另受输出预算约束。

### 2026-11-30 JavaScript 工具的输入与分块操作

`code_javascript_run` 接收必填的函数体 `code`、可选 JSON 值 `input` 和可选执行模式 `access`。每次调用创建新引擎。省略 `input` 或显式传 JSON `null` 时，函数体都读到 `input === null`。`access` 省略时采用运行环境设置，显式值须为 `isolated` 或 `native`。工具描述直接列出分页读、首段创建、后续追加、替换已有文本和读回核验，以便模型在一次调用前选对操作。分页参照 [Claude Code Read](https://code.claude.com/docs/en/tools-reference#read-tool-behavior)，追加和替换的区分参照 [Amazon Q CLI 文件工具](https://github.com/aws/amazon-q-developer-cli/blob/15cc8f3cd18c4272925ce1c7053268eedff1ea0a/crates/chat-cli/src/cli/chat/tools/fs_write.rs)。空值默认行为来自本地 QuickJS 输入封装。

### 2026-12-01 脚本内读取的返回值与分页示例

工具说明直接示范检查 `r.status` 后从 `r.output` 取 `text`、`nextOffset` 和 `eof`。外层工具将脚本返回值编码在 `result`。Claude Code Read 按可用输出预算分页；Anthropic 程序化工具调用建议描述工具的返回格式，并在脚本内处理数据后只返回汇总。Helix 用普通文本的 128 KiB 窗口示范如何给 256 KiB 的 JSON 桥回复留出空间，遇到转义密集内容时缩小窗口。该数值是 Helix 示例，调用方仍按实际内容选取。转换 Skill 对输入和产物读回使用同一分页方式。[Claude Code 大文件读取](https://code.claude.com/docs/en/tools-reference#large-files) · [Anthropic 程序化工具调用](https://platform.claude.com/docs/en/agents-and-tools/tool-use/programmatic-tool-calling)

### 2026-11-30 隔离脚本等待子工具审批的期限（既有契约澄清）

父脚本自己的审批发生在解释器启动前。脚本已经运行后，`helix.call` 等待的是另一个工具的独立决定：批准 `read` 不批准后续 `write`。这段等待占用原脚本的墙钟预算（默认 10 秒），不重置截止时间。客户端和隔离服务均按单调时钟限时；Binder 回调阻塞时宿主无法保存并恢复任意 QuickJS 执行栈。超时或撤销不授予子调用权限，也不证明已发起的操作无效果。子调用按原 ID 结算，仍未确认的效果保留待核查，不重放脚本。

同层对照：[Mika 的 Android 脚本运行器](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/app/src/main/java/com/wangzan101/mika/cap/sandbox/AndroidSandbox.kt#L144-L187) 在打开手机工具桥后，以原超时启动并等待进程；[桥处理函数](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/app/src/main/java/com/wangzan101/mika/cap/sandbox/SandboxBridge.kt#L109-L119) 等待子调用返回，没有为该等待续期。[Anthropic 程序化工具调用示例](https://github.com/anthropics/claude-cookbooks/blob/bfe50e59dbb4f5546a0af9ca36ebb77e637c9ce1/tool_use/programmatic_tool_calling_ptc.ipynb) 检查容器到期时间，不能据此推定人工审批暂停容器计时。相比之下，[OpenAI Agents SDK 的长审批](https://openai.github.io/openai-agents-python/human_in_the_loop/) 可保存外层 `RunState` 并恢复嵌套 agent；它不是恢复运行中的脚本进程。本次未找到要求冻结隔离解释器墙钟的同层先例，不改变运行时或审批规则。
