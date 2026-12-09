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
- “脚本调用工具”在未保存设置时默认开启，保留用户显式关闭值；开启时，宿主为符合条件的任务提供 `hilex.call`。脚本每次请求都经原 session/Turn 的 Dispatcher 检查会话权限，按需审批并记录审计。这不授予原生访问，不因 Runtime、Skill 或扩展元数据覆盖用户撤销。关闭及重新开启使用新的授权修订，不能复活旧桥。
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

历次实测范围见[QuickJS 与模型评测验收](../../evidence/development/quickjs-and-agent-eval-closeout.md)及[异步执行专项结果](../../evidence/development/quickjs-file-processing-closeout-2026-11-30.md#quickjs-真正异步执行)。

### JavaScript 异步执行的验收条件

脚本可在函数体使用 `await`，也可直接返回 Promise。根结果兑现后才编码为 JSON。`hilex.call(tool,args)` 保持同步；`hilex.callAsync(tool,args)` 返回 Promise，两者使用相同的子工具状态、身份核验、审批、结果收据与审计。多个独立调用可用 `Promise.all` 等待；返回数组遵循提交顺序。单个子工具返回失败状态时，脚本仍需检查该状态。等待期间沿用原墙钟截止时间，撤销后不得重放。根失败时已发起子操作的结果归各自调用记录。

Playwright 的 `browser_evaluate` 等待脚本返回的 Promise；Anthropic 的程序化工具调用在代码内并发发起独立工具请求并等待结果。两者分别为根结果与并发子调用提供同层先例。Helix 在引擎所属线程驱动 QuickJS 的待执行任务，在工作线程等待 Binder 子调用；审批与文件版本证明继续由原会话的宿主处理。[Playwright 工具实现](https://github.com/microsoft/playwright/blob/a804c193562095b0da20e5d4679fa87e4c8e5563/packages/playwright-core/src/tools/backend/evaluate.ts#L49-L64) · [Anthropic 程序化工具调用](https://platform.claude.com/docs/en/agents-and-tools/tool-use/programmatic-tool-calling) · [QuickJS 对照实验](../../../scripts/experiments/quickjs-async/README.md)

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## References

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## Decision history

### 2026-12-01 用户脚本的运行时异常位置

`code_javascript_run` 在错误详情中报告可取得的异常类型和从 1 开始的 `code` 行号。包装层用自身前缀的实际行数换算引擎栈帧，只展示落在用户函数体内的位置。没有可用位置时保留原错误信息。API 36 Developer Debug 使用的 QuickJS 在 `await` 后调用不存在的数组方法时只提供行号。设计依据是让模型能修正失败调用的具体位置。[Anthropic 工具设计实践](https://www.anthropic.com/engineering/writing-tools-for-agents)

- 2026-09-30 Runtime 矩阵修复：原生脚本提交前保留已有 ExecutionOwnership 的持久原身份；宿主重启只能查询/退役原 singleton，不能重新提交脚本；真实退出后 CAS 释放物理 owner，不清除 UNKNOWN 副作用事实。非法/部分 EXECUTE Parcel 和拒绝的 envelope 均关闭已接收 PFD。主机恢复对象重建与实际 Android 进程死亡分别验收，见[故障矩阵](../../evidence/development/runtime-fault-matrix-2026-09-30.md)。

- 2026-09-30 后续优化：将上一轮“等待同步 terminate 调用返回”强化为“单向终止通知 + 独立服务看门狗 + 原始 Binder 死亡确认”。补充实际 effect permit 的中断/控制失败交错单测，以及成功和阻塞原生调用返回前死亡的设备用例；设备用例只编译、未执行。取消意图不依赖中断通知成功，不能把通知失败伪报为已经超过运行期限。

- 2026-09-30 审查修复：原生输出文件在分配前校验可信字节上限，定长读取并检查 EOF；interrupt 改为单向通知，不同步等待中断回复；native terminate 保留终止调用返回前的执行线程所有权，不能仅将终止消息入队就释放 effect permit。控制消息入队不等于执行器已停止，不证明副作用回滚；保留 UNKNOWN 结算。此修改不承诺任意 Binder/内核故障的固定结束时间，设备故障注入本轮未请求。

- 2026-09-30：所有者接受原生总开关方案；默认隔离路径保留，新增用户显式原生授权，不声称网络/文件/Android 三类独立隔离。设备验证推迟至 QuickJS 完成后另行授权，主机验证不代表设备通过。

## Decision history — 2026-11-01：任务内统一工具调用

Owner 要求参考 Mika 的脚本工具桥。新增独立、默认关闭的用户“脚本调用工具”开关；当时还要求模型逐次选择，此要求已于 2026-11-30 移除。隔离 JS 保持原 isolated UID，仅获得按次 Binder 回调 `hilex.call(tool,args)`，不切换原生执行、不暴露 `native`；原生开关仍独立。宿主先读取已绑定服务的 PID/UID，再按 Binder 内核调用身份核验。回调绑定原 session/Turn/toolCall、模式、取消和 deadline，经现有 ApplicationToolGateway、调度器、Dispatcher、会话授权、批准与结果审计；脚本只能提供业务参数，不能提供身份或权限事实。

桥不授予工具白名单之外的新能力，实际可调用集合由当前注册表和用户权限决定；不把 cwd 当授权边界。子调用有独立持久结果和原调用关联审计，模型仍消费外层脚本结果；不能用外层成功抹去子调用 UNKNOWN。撤销、任务结束或进程死亡使旧桥失效，不自动重放。任何已进入工具执行的异常、超时、取消均不能凭脚本进程退出声称副作用回滚。版本保持 1。


## Decision history — 2026-11-05：脚本调用工具默认开启

Owner 明确要求设置 → 运行环境中的“脚本调用工具”默认开启，替代 2026-11-01 的默认关闭决定。只改变未保存值时的默认可用性，不覆盖用户显式关闭，不自动创建执行或子调用审批。当时的逐次选择（2026-11-30 移除）、原调用身份、活动任务、工具注册、会话权限和逐次审批/核验审计继续生效；JavaScript 原生访问仍默认关闭并独立授权。格式非法的已保存值继续报错，不静默回退为开启；关闭后旧 revision 即撤销，重新开启不能恢复旧桥。配置、协议和工具版本保持 1，不引入迁移链。

## Decision history — 2026-11-30：由宿主提供任务内脚本工具入口

移除模型侧的工具桥参数。用户开关控制入口是否可用，宿主核验原任务身份。批准执行脚本仅覆盖该次执行，每个子调用仍按其工具、参数及原会话权限独立裁决。隔离 JavaScript 不能直接联网；选择原生访问时，审批卡仍提示可使用应用权限直接联网。

Anthropic 的工具定义通过 `allowed_callers` 指定可从代码调用的工具，模型在代码内直接调用函数。Mika 的 `runScript` 从宿主获得 `SubActions` 和工具表，`phoneHandler` 校验目标后派发子调用。Helix 沿用宿主提供入口、脚本按需调用的方式，避免模型因遗漏参数而无法使用已开启的能力。Android 进程身份、用户撤销与逐项会话授权沿用本 ADR。[Anthropic 程序化工具调用](https://platform.claude.com/docs/en/agents-and-tools/tool-use/programmatic-tool-calling) · [Mika 固定版本脚本入口与子调用](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/core/src/main/kotlin/com/wangzan101/mika/core/cap/sandbox/SandboxTools.kt#L155-L199)

### 2026-11-30：原生访问设置缺省开启

Owner 授权改变未保存设置的缺省值，不改变调用的 `access=isolated` 缺省值。与 [Codex 的 sandbox 和 approval 分层](../../evidence/research-history/execution-engine-comparison.md) 一样，运行环境可用不等于批准当前命令。Helix 的 app UID 可实际读取私有数据，不能按源码推断脚本无害：缺省会话 `APPROVAL_REQUIRED` 对命令和未确定外部效果要求精确审批，只读模式拒绝；用户明确配置所有相关效果为 ALLOW 时可免卡。显式关闭仍优先于这些规则，重新开启不会续期旧执行。

### 2026-11-30 原生执行默认值

Owner 选择一次授权覆盖脚本直接执行的操作。宿主在聊天工具参数准备时读取原生开关，将具体模式写入原调用参数；审批展示、效果分类、审计和执行使用同一值。新安装缺省开启，显式关闭保留。`hilex.call` 仍使用原会话的工具调度。

### 2026-11-30 大文件工具说明

[Claude Code Read](https://code.claude.com/docs/en/tools-reference#read-tool) 向模型说明单次读取预算和分页方式。Helix 脚本桥的每条 JSON 请求和回复各有 256 KiB 预算。处理较大文件时，脚本用 `read(offset,maxBytes)` 分页读取。顺序生成新文件可用 `write` 创建首段，再按[文件工具的追加契约](../workspace/002-manual-files-and-recovery.md#decision-history--2026-11-30向已存在文件追加文本)逐段写到末尾；替换已有内容可用 `edit`。完成后核对落盘文件。脚本返回值另受输出预算约束。

### 2026-11-30 JavaScript 工具的输入与分块操作

`code_javascript_run` 接收必填的函数体 `code`、可选 JSON 值 `input` 和可选执行模式 `access`。每次调用创建新引擎。省略 `input` 或显式传 JSON `null` 时，函数体都读到 `input === null`。`access` 省略时采用运行环境设置，显式值须为 `isolated` 或 `native`。工具描述直接列出分页读、首段创建、后续追加、替换已有文本和读回核验，以便模型在一次调用前选对操作。分页参照 [Claude Code Read](https://code.claude.com/docs/en/tools-reference#read-tool-behavior)，追加和替换的区分参照 [Amazon Q CLI 文件工具](https://github.com/aws/amazon-q-developer-cli/blob/15cc8f3cd18c4272925ce1c7053268eedff1ea0a/crates/chat-cli/src/cli/chat/tools/fs_write.rs)。空值默认行为来自本地 QuickJS 输入封装。

### 2026-12-01 脚本内读取的返回值与分页示例

工具说明直接示范检查 `r.status` 后从 `r.output` 取 `text`、`nextOffset` 和 `eof`。外层工具将脚本返回值编码在 `result`。Claude Code Read 按可用输出预算分页；Anthropic 程序化工具调用建议描述工具的返回格式，并在脚本内处理数据后只返回汇总。Helix 用普通文本的 128 KiB 窗口示范如何给 256 KiB 的 JSON 桥回复留出空间，遇到转义密集内容时缩小窗口。该数值是 Helix 示例，调用方仍按实际内容选取。转换 Skill 对输入和产物读回使用同一分页方式。[Claude Code 大文件读取](https://code.claude.com/docs/en/tools-reference#large-files) · [Anthropic 程序化工具调用](https://platform.claude.com/docs/en/agents-and-tools/tool-use/programmatic-tool-calling)

### 2026-11-30 隔离脚本等待子工具审批的期限（既有契约澄清）

父脚本自己的审批发生在解释器启动前。脚本已经运行后，`hilex.call` 等待的是另一个工具的独立决定：批准 `read` 不批准后续 `write`。这段等待占用原脚本的墙钟预算（默认 10 秒），不重置截止时间。客户端和隔离服务均按单调时钟限时；Binder 回调阻塞时宿主无法保存并恢复任意 QuickJS 执行栈。超时或撤销不授予子调用权限，也不证明已发起的操作无效果。子调用按原 ID 结算，仍未确认的效果保留待核查，不重放脚本。

同层对照：[Mika 的 Android 脚本运行器](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/app/src/main/java/com/wangzan101/mika/cap/sandbox/AndroidSandbox.kt#L144-L187) 在打开手机工具桥后，以原超时启动并等待进程；[桥处理函数](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/app/src/main/java/com/wangzan101/mika/cap/sandbox/SandboxBridge.kt#L109-L119) 等待子调用返回，没有为该等待续期。[Anthropic 程序化工具调用示例](https://github.com/anthropics/claude-cookbooks/blob/bfe50e59dbb4f5546a0af9ca36ebb77e637c9ce1/tool_use/programmatic_tool_calling_ptc.ipynb) 检查容器到期时间，不能据此推定人工审批暂停容器计时。相比之下，[OpenAI Agents SDK 的长审批](https://openai.github.io/openai-agents-python/human_in_the_loop/) 可保存外层 `RunState` 并恢复嵌套 agent；它不是恢复运行中的脚本进程。本次未找到要求冻结隔离解释器墙钟的同层先例，不改变运行时或审批规则。

## Decision history — 2026-12-01 共享登记损坏后的原生执行

用户主动发起的新脚本仍经原有工具授权。共享登记保留无法辨认的旧记录；此时由原生服务在接收脚本前原子认领本次执行。已有脚本占用实例时，新调用报告忙碌并释放自己的连接，旧脚本可继续完成。实例空闲时，新脚本可在同一次开机内运行。已登记的具名执行仍按原身份协调控制与清理；原脚本的未知效果不会被重放。整套备份恢复继续单独检查所有执行是否空闲。

Codex app-server 分开处理新建 Turn 与针对已有 Turn 的中断。Helix 在 Android 上还需处理多个连接取得同一个服务 Binder 的情况，因此在服务实例内判定占用。该认领属于运行时内部协议，工具调用参数和会话授权保持原样。[Codex app-server](https://github.com/openai/codex/tree/main/codex-rs/app-server) · [Android 绑定服务生命周期](https://developer.android.com/develop/background-work/services/bound-services)

## Decision history — 2026-12-01 按执行身份观察 QuickJS 求值

宿主通过 `JsExecutionClient.executionState(executionId)` 向本次执行已绑定的服务读取瞬时状态。内部 Binder 事务 `CODE_STATE` 使用 `FIRST_CALL_TRANSACTION + 6`，协议版本保持 1。服务对匹配的执行返回 `PREPARING`（准备中）、`EVALUATING`（已进入求值阶段）或 `FINISHED`（工作线程已退出，或请求在创建线程前结束）。绑定已释放、执行身份不匹配或无法取得有效回复时返回 `null`，表示当前状态未知。调用方可能错过短暂阶段。

设备控制测试与 `js-004` 在观察到同一执行的 `EVALUATING` 后发出停止，以覆盖脚本已经进入求值的竞态窗口。工具记录进入 `RUNNING` 只能证明调度已开始。停止是否生效仍按执行结果与持久化审计判定，`FINISHED` 本身不说明脚本如何结束。

聊天层的 Stop 沿用 [Codex App Server](https://developers.openai.com/codex/app-server/) 显式请求 `turn/interrupt`、另行接收 `turn/completed`，以及 [Claude Code 交互模式](https://code.claude.com/docs/en/interactive-mode#keyboard-shortcuts) 用 Esc 中断当前操作的先例。`CODE_STATE` 是 Helix 在 Android 上辨认执行阶段的内部证据，不是模型参数，也不要求其他产品提供相同的运行时查询。

## Decision history — 2026-12-04 原生 API 与委托工具的说明

`code_javascript_run` 的工具说明分别示范两种调用。在已启用原生访问时，脚本可用 `native.java.staticField` 读取静态字段，用 `native.java.call` 调用不透明 Java 句柄的方法。需要另一个 Helix 工具时，用 `hilex.call` 或 `hilex.callAsync` 委托宿主调度，并检查返回状态。文件读取示例保留分页与结果检查。这样模型可以按所需操作选择调用方式；只有委托工具才会产生子工具回执。[工具说明](../../../runtime/quickjs/src/main/kotlin/com/hilex/runtime/quickjs/tool/CodeJavascriptRunTool.kt) · [Anthropic 程序化工具调用](https://platform.claude.com/docs/en/agents-and-tools/tool-use/programmatic-tool-calling)

Developer Debug 在 API 36 的设备回归直接读取示例以外的 `Build.HARDWARE`，返回值与同设备 Android API 一致。完整 Debug 门禁和 Developer AndroidTest 构建通过。[设备回归](../../../app/src/androidTest/kotlin/com/hilex/app/chat/NativeJavascriptDeviceTest.kt)

同一候选在日常 API 36 上另开两个完全访问会话，发送前及入库后逐字核对英文问题。询问手机型号和 Android 版本时模型搜索三次，询问硬件平台时搜索四次，两轮均回答无法读取。七份搜索结果和两轮逐次模型请求的工具清单均未出现 `code_javascript_run`。这两个问题均停在工具发现阶段，无法据此判断新示例对模型编写脚本的效果。

## Decision history — 2026-12-04 脚本权限的设置入口

“脚本调用工具”和“JavaScript 原生访问”统一位于设置 → 权限与安全，而非通用偏好或终端。前者控制脚本能否委托当前会话的工具，不替代逐次授权；后者允许在应用权限内访问原生 API、文件和网络，且影响省略 `access` 时的执行方式。两者独立保存，均保留原有默认值、显式关闭、撤销和原生开启确认。此分类沿用[执行与审批分层的先例](../../evidence/research-history/execution-engine-comparison.md)及[设置导航评审](../../../reviews/2026-09-24/helix-ui-navigation-settings-review-2026-09-24.md)，不新增执行能力。旧页没有纯偏好项；Linux 维护只归 Pro 终端。

## Decision history — 2026-12-09：脚本接口统一使用 Hilex 名称

QuickJS 向脚本公开 `hilex.call` 与 `hilex.callAsync`，沿用原会话的调度、授权、审计和超时规则。
