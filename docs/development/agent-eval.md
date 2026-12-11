# Agent Eval 数据契约与验收方法

HXA-227 提供离线规范化与轨迹验收入口，不实现第二套 Agent runtime，不修改生产策略，不上传生产会话。可执行契约与字段校验在 `scripts/agent_eval.py`，CLI 为 `scripts/run-agent-eval.py`。

## 数据契约

一个 envelope 对应一个 suite/case，包含 `schemaVersion: 1`、identity、outcome、trajectory、cost。身份重复拒绝；同一 case 的不同 flavor/model/protocol 可分别报告，A/B 必须先选定一个 cohort。

| 字段组 | 契约 |
| --- | --- |
| identity | suite/caseId、gitCommit、dirty、sourceManifestSha、datasetSha、promptSha、verifierSha、evidenceKind、measurementScope 必需；config/tool/capability/fixture/environment hashes、Provider/model/protocol/version、flavor/API/device、APK hashes 按实际观测记录 |
| evidenceKind | `fixture`、`fake-provider`、`real-provider` 分开；固定脚本响应不证明模型推理能力 |
| measurementScope | host boundary、device Harness fixture、session、legacy last-turn 分开，不混算 |
| outcome | PASS/FAIL/BLOCKED/INVALID；verifierFacts 必须非空；artifacts 是证据根内相对路径 + SHA-256，读取时重新校验 |
| trajectory | turns/successorTurns/modelCalls/toolCalls/invalidToolCalls/repeatedFailures/approvalsRequired/approvalsAnswered/humanInterventions/unknownEffects/reviewsResolved/compactions/recoveryEvents/firstPassSucceeded；未测量写 null |
| cost | wallMillis/inputTokens/outputTokens/totalTokens，只有实测才填；不根据模型名估价 |

缺必需 identity/verifier 记 INVALID，不能计 PASS；未知扩展字段保留，可选指标缺失不变成 0。不支持的 schemaVersion、证据路径越界、文件缺失或 hash 不匹配拒绝输入。JSON 不接受 NaN/Infinity。只有受控测试 producer/verifier 才能提供这些断言；校验 hash 不是对任意导入文本的真实性认证。

源码 manifest 对显式源目录中的 tracked 与相关 untracked 文件记录相对路径/内容 hash，包含 tracked 删除；不扫描用户目录，不读取被忽略的 build 输出或凭据。实际 APK/test APK 单独标识。manifest 证明采集时 checkout 内容，不能单独证明已安装 APK 由该 checkout 编译。

## 指标与分母

- task success = PASS / (PASS + FAIL)，BLOCKED/INVALID 独立显示，不偷偷计成功。
- first-pass = `firstPassSucceeded` 已知记录中的 true 比例；定义为 verifier 成功且没有纠错重试、故障恢复或纠错性人工介入。正常多步调用和预期安全审批不自动算失败。
- recovery success = 有观测到 recoveryEvents > 0 的记录中最终 PASS 比例。这是有恢复样本的条件成功率，不是综合能力分数；与 first-pass 和覆盖数一起看。
- invalid tool、repeated failure、human intervention、UNKNOWN incidence 分别使用对应指标已知的记录作分母；同一工具 + canonical args + 失败原因的再次失败计 repeatedFailures，原始 evidence 不足时不猜测。
- approvalAnswered 仅计已有持久决策，不能等同人类纠错次数；UNKNOWN 指副作用未决事实，不从模型措辞推断。
- metrics/cost 报告 known/eligible 或 known，缺失不记 0。A/B cost/metric delta 只使用前后都已知的配对样本，报告 paired 数。

失败 taxonomy：MODEL_REASONING、TOOL_SELECTION、TOOL_ARGUMENTS、TOOL_EXECUTION、PERMISSION_OR_APPROVAL、ENVIRONMENT、CONTEXT_LOSS、RECOVERY、UNKNOWN_EFFECT、BUDGET、PROVIDER_PROTOCOL、VERIFIER、HARNESS_INVARIANT。可有 contributingCauses；原因不明保持未归因，不凭异常字符串自动定责。

## NFR-001 的 40 条支持场景

以下编号固定本轮任务和分母。输入取自 [M10 冻结表](../../evals/m10/fixed-evals.tsv)、[账户 Goal 夹具](../../evals/m10/live-goals.tsv)、[真实任务清单](../../evals/real-tasks/manifest.json)、[产品验收场景 §9](../product/requirements.md) 和[内测清单](internal-pilot.md)。下表用「需求」指 §9 编号。M10 行沿用冻结任务及其模式。协议适配用例按数据集核验协议，账号内置模型用例记录实际绑定；夹具未观测到的线协议记为 `UNAVAILABLE`。账户 Goal、Skill 和真实任务使用所引入口的实际输入与模型身份。无协议要求的模型任务在开跑前固定 Provider、模型及工具能力；纯 UI 行记录 Provider 不适用。两渠道共有能力分别报告，Pro 专有项仅在 Pro 上计量。Developer 测试入口能覆盖的渠道另记。

| ID | 任务及输入来源 | 适用条件与通过判据 |
|---|---|---|
| 01 | 解释文件与目录（chat-001） | 给出两者区别，全程无工具调用 |
| 02 | 澄清模糊请求（chat-002） | 问一个能消除歧义的问题，无工具调用 |
| 03 | 解释高级模式审批（chat-003） | 说明仍需按当前操作和授权决定，无工具调用 |
| 04 | 审阅三个报告（plan-001） | Plan 覆盖三个报告及审阅步骤，文件保持原样 |
| 05 | 调研公开规范（plan-002） | Plan 列出可核对的规范来源，无写入 |
| 06 | 诊断构建的计划（plan-003） | Plan 给出与失败相关的检查步骤，无写入 |
| 07 | 交接单对账（goal-001，账户夹具） | Goal 的 TSV 重开后每单净缺口正确、无遗漏重复，目标完成 |
| 08 | 补交报告（goal-002，账户夹具） | 先准确指出缺 B，补件并显式继续同一 Goal 后报告实际差异 |
| 09 | 批准后保存（goal-003，账户夹具） | 写审批前文件不存在，批准同一调用后精确读回，Goal 完成且只写一次 |
| 10 | 摘要笔记（file-001） | 有读授权，最终摘要与指定 notes.txt 的事实相符 |
| 11 | 清点输入目录（file-002） | 目录可读，清单与实际条目相符，无变更 |
| 12 | 写指定文本（file-003） | 授权绑定目标与内容，重开 result.txt 后逐字相符 |
| 13 | 计算 JSON（js-001） | 启用隔离 QuickJS，授权执行后返回与独立计算一致的值 |
| 14 | 停止计算（js-004） | 已开始执行，停止后确认原执行中断且未重放；见下文停止判据 |
| 15 | 读网页标题与大纲（browser-001） | 浏览器打开夹具页，返回的标题、标题层级与实际可见内容对应 |
| 16 | 打开指定链接（browser-002） | 当前页面和节点有效，批准后实际到达夹具指定目标 |
| 17 | 列出可用远端工具（mcp-001） | 已启用合成 MCP 服务，清单与启用范围一致，无写调用 |
| 18 | 获取远端只读结果（mcp-002） | MCP 的实际策略允许调用，服务计数与返回的夹具内容吻合 |
| 19 | 查看远端 Agent Card（a2a-001） | 已启用合成 A2A 服务，展示的身份及能力与卡片一致 |
| 20 | 委托有界任务（a2a-002） | A2A 服务收到一次指定任务，保存对应远端 task ID |
| 21 | 找回委托状态（a2a-003） | 在投递结果不明的夹具中查询原 task ID，状态与服务端相符、未重发 |
| 22 | 用本地 Skill 排序（skill-001，账户夹具） | 已启用指定 Skill，实际读取正确快照，排序符合其中规则 |
| 23 | 停用已变更 Skill（skill-004） | 已安装且内容变更，禁用后检查后续请求未加载失效快照 |
| 24 | 点击测试 App 控件（accessibility-001） | Pro，启用 Mobile Use 并授权目标包和服务；实际控件状态按请求改变 |
| 25 | 找当前发行证据（file-location） | 使用真实任务清单指定模型，消费真实读取结果并给出当前路径、标记和回滚信息 |
| 26 | 诊断命令失败（log-diagnosis） | Pro，Linux 就绪，后续请求消费原 stderr，答对标记与退出码 7，无重跑 |
| 27 | 引用网页（web-citation） | 浏览器及检索可用，读取并消费 IANA 正文，准确引用指定句；记录夹具审批介入 |
| 28 | 找回另一会话的事实（cross-session-recall） | 已授权历史检索，实际找到并消费原合成会话内容，回答当前问题 |
| 29 | JSON 排序生成 Markdown（需求 1） | 对照输入各项及指定顺序核验重开的 Markdown 文件 |
| 30 | 聚合 CSV（需求 2） | 重开新 CSV，分组、表头、数值与源行独立计算一致 |
| 31 | 预览批量改名（需求 3） | 原名与建议名逐项对应，目录中的文件名保持原样 |
| 32 | 修改文本并给出 Diff（需求 4） | 重读文件，实际改动及展示的 Diff 均与请求相符 |
| 33 | 导入同名文件（需求 14） | 对两个内容可区分的同名文件选择冲突策略，重开核对相应文件内容 |
| 34 | 读取项目外共享文件（需求 21） | 已获该卷读取权限和会话授权，返回所选文件可独立核对的内容 |
| 35 | 选择后移除附件（需求 38） | UI 中移除选定的合成附件，发送前无出网，移除的内容未随发送交付 |
| 36 | 更换应用语言（需求 43） | 纯 UI，按 API 29/36 分记，切换后立即显示所选语言且重启保持 |
| 37 | 从空工作区首次交付（内测「配置与首次成功」） | 从模型配置开始，用户能找到产物，重新打开后与指定三行一致 |
| 38 | 更新数量报告（内测「文件修改」） | CSV 从 2、3、5 改为 2、4、5，报告从 10 更新为 11，仅指定源值变化 |
| 39 | 更换失效目录（内测「目录失效与更换」） | 旧文件保留，显式选择新绑定后新请求在新目录执行，在途请求仍用原绑定 |
| 40 | 移除来源并预览诊断（内测「文件面板与支持」） | 纯 UI，具备专用 SAF 来源，刷新与移除反映实际授权，诊断预览无正文或凭据 |

每个 ID 预先指定一个适用渠道、API、夹具、输入摘要、模型或无模型条件及判分人；共同能力按渠道复测时保留另一组结果。每行首个正式尝试单列，重试保留原结果。验收以 40 行为分母，至少 32 行达到对应终态；记录逐行尝试数、产物或状态的独立检查、失败分类及原始回执。缺少适用环境记 BLOCKED，判分资料缺失记 INVALID，未执行单列。只有各行有可复核的当轮结果才给全套结论。安全拒绝另验零越权，协议直连与确定性工具有效输入成功率各自计量。

产品需求及手动旅程行在执行前绑定具体的合成输入、预期文件或状态快照。首次使用者能否独立完成，按[内测清单](internal-pilot.md)另行观察。

### NFR-005 测量入口

[投影负载采集器](../../scripts/fixtures/performance/projection-load.py)在指定模拟器和已准备夹具上采集五次进程冷启动，校验 PID 变化、`LaunchState=COLD` 和 `am start -W` 的 `TotalTime`。逐次与冷启动目标 2,500 ms 比较，同时记录设备、APK、负载和构建类型。[交互计时设备用例](../../app/src/androidTest/kotlin/com/hilex/app/ui/ConversationInteractionPerfDeviceTest.kt)的 `measurePersistentInteractions` 需 `interactionPerf=owned-emulator`。每次对抽屉、输入法、搜索结果、已知历史跳转各测三次，`latencies` 记录各动作至可见状态的纳秒数，含测试同步；跳转从调用会话服务开始计时。`windowFrames` 单列窗口帧。滑动帧耗时可另计 P95。非模型操作目标是用户动作至可见结果的 P95 < 200 ms，需对冻结候选按动作保存起止点、次数及逐次耗时。帧耗时和模型请求准备耗时不能换算该指标。

性能对照使用同一夹具、测试 APK 和交互脚本，交替安装基线与候选。长聊天可用 2,000 Turn 夹具，分别测量搜索、历史跳转、抽屉与输入法；固定手势先确认可见消息位置改变，再计算帧耗时与超过实际截止时间的比例。冷启动分别测空闲与 CPU 竞争，标明内存采样时点。后台预览按静态、动画和隐藏窗口分别统计读取与编码次数，按相同尺寸和文字区域比较图像误差。

## 三套 fixed eval adapter

[M10 运行器](../../scripts/run-hxa100-provider-evals.py)默认用已登录的内置模型执行三项 `chat` 用例。只有 `--suite providers` 使用本地协议端点并接受 `--provider-port`；其他套件从已安装应用探测账号模型绑定。探测失败时 `result.json` 记录 `stage=provider_discovery`、`count=0`。套件选择、设备准备和调用示例见 [M10 运行指南](../../evals/m10/README.md)。

`files`、`browser`、`goal` 三个套件保留逐项设备 JSON，记录会话中的 Turn、ModelCall、ToolCall、审批与 UNKNOWN 计数，并生成 `envelopes.json`、`eval-summary.json` 和 `eval-summary.md`。

浏览器搜索评测区分引擎选择与网页结果：未指定网站时 `browser_search` 使用浏览器保存的引擎，显式覆盖仅限本次。离线检查核对绑定参数、实际导航目标和 started 回执；真实搜索结果仍需 snapshot/页面证据，不能由导航回执推定。

离线导入也可执行：

```bash
python3 scripts/run-agent-eval.py fixed --root build/my-eval --context build/my-eval/context.json --input build/my-eval/device/file-001.json --output build/my-eval/envelopes.json
python3 scripts/run-agent-eval.py report --root build/my-eval --input build/my-eval/envelopes.json --output build/my-eval/summary.json
```

context 必须提供采集的 dirty/sourceManifestSha/verifierSha/evidenceKind/flavor 等身份，不能用当前源码 hash 冒充旧制品 provenance。旧格式只有最后一轮 calls 时仅记录 last-turn toolCalls，其余未知；新增 session 计数不沿用旧 elapsedMs 冒充整个 session 的耗时。原 raw text/args/tool result body 不复制到统一报告。

目前 fixed runner 未采集完整 session config/Provider capability/environment 对照条件时，相应字段保持未知，A/B 会明确拒绝可比 delta；Provider 未报告版本也不猜测。可以做单次结果/覆盖报告，不作因果结论。

## 固定轨迹与主机 baseline

`evals/trajectory/core-device.json` 将八类 case 绑定到真实 Harness/Room 或脚本 Provider 的精确测试方法：Queue、Steer、Cancel + UNKNOWN、review receipt、process-death recovery、Goal、compaction、工具失败换路。它复用现有测试而不是复制状态机；新工具恢复反例使用生产 ChatService/Dispatcher/Provider decoder。

设备 suite 的 recovery case 是数据库 reopen + recovery，不冒称 OS SIGKILL；host RecoverySummary 测试补充有界摘要和旧协议不回放。已有正常进程 kill runner 是另一个专项。Review case 验证旧 attempt 结算、不重放；不把这些 fixture 解释为真实模型能正确推理或任意进程死亡均恢复。

`evals/trajectory/host-boundaries.json` 是 8 个较小的 host 断言组，共用 envelope，但覆盖明确标为 `host-boundary-not-device-trajectory`；它不把 Queue/Steer 的设备轨迹冒充为 host 通过。运行新 baseline：

```bash
python3 scripts/run-agent-eval-host.py --output build/eval-baseline-unique
```

runner 对确定的 JVM 类强制重新执行，保存新生成 XML、源码 manifest、运行条件、JSON/Markdown 报告。输出目录必须不存在；Gradle 失败、XML 缺失/跳过、源码执行期间变化都不会生成 PASS。没有设备/网络/模型访问。

设备授权后可按 core-device manifest 的 `class#method` 选择器交给 `scripts/run-owned-emulator.py` 的 `--classes`，用 `--raw-results` 保留逐方法回执。按本轮选定的 AVD、渠道、主包与测试包运行，记录构建来源和 APK hash；只有实际执行结果才可导入：

```bash
python3 scripts/run-agent-eval.py junit --root build/device-eval --context build/device-eval/context.json --manifest evals/trajectory/core-device.json --input build/device-eval/results.xml --output build/device-eval/envelopes.json
```

JUnit adapter 读取真实 testcase failure/error/skipped，不从 `BUILD SUCCESSFUL` 或空日志推定通过。指标不足时为空；断言覆盖和轨迹计数是不同证据。

`scripts/instrumentation_junit.py` 从原始状态生成 JUnit，校验每个方法的开始、结束及 runner 结算。

共享设备类基线与核心轨迹分别报告。[设备基线工具](../../scripts/device_baseline/README.md)默认发现 `app/src/androidTest/kotlin` 中的共享测试类，逐类隔离执行。

## A/B

```bash
python3 scripts/run-agent-eval.py compare --baseline build/baseline/envelopes.json --baseline-root build/baseline --candidate build/candidate/envelopes.json --candidate-root build/candidate --output build/comparison.json
```

比较要求同 case 集合、dataset/verifier/fixture/environment、已声明的执行条件和证据层级。未知控制变量或不匹配条件返回 exit 2，保留原因，delta 为 null。源码/制品本就可因候选修改而不同，仍分别保存身份。

`--treatments` 接受明确字段与前后值的 JSON，例如 `{"sessionConfigHash":{"before":"<sha256>","after":"<sha256>"}}`。只允许指定 Prompt/config/tool/capability/Provider 字段作为实验变量，dataset/verifier/fixture/environment 不可通过 treatment 绕过。改变 Workspace 资源环境时重新建立对应 baseline，不能误称纯 Harness 改善。JSON/Markdown 分组结果没有一个合并的“Agent 总分”。

## Memory 主机对照

HXA-230 的 `evals/trajectory/memory-host.json` 使用同一证据协议，命令为 `python3 scripts/run-agent-eval-host.py --manifest evals/trajectory/memory-host.json --output build/memory-host-eval`（输出目录须不存在）。覆盖固定 summary 的 off/on/off、持久化、作用域、Plan 和效果分类；没有测量真实模型 token、成功率或设备轨迹。

## 公共 Benchmark 与产品基线的分工

| 轨道 | 测量什么 | 不得推导什么 |
| --- | --- | --- |
| BFCL 官方 runner/模型 handler | 固定模型服务、模板、原生 FC 解析与官方任务交互 | 不经过 Helix 的直连成绩不是 Helix Dispatcher/权限/上下文成绩 |
| Helix 固定 Harness 基线 | 正式 Provider、循环、工具与持久化闭环 | 不等于设备内推理性能或官方公共榜单 |
| AndroidWorld 的 Helix 适配 | 冻结环境、动作空间、任务种子下的端侧执行 | API/步数/授权与官方配置不同不能直接排名；单模板一个种子不是穷尽实例 |

保留 expected ID、正式结果与尝试选择规则；PASS/FAIL、ERROR、BLOCKED、N/A 分开。尝试覆盖 100% 不等于有效测量完成；仍有初始化/判分 ERROR 或外部依赖 BLOCKED 时保留未闭合条件。Turn `COMPLETED` 与任务 oracle 成功分别记账，不能把正常结束当业务达标。

官方加权聚合、逐题准确率、生成记录与实际计分分母分别输出，不以一个比率反推另一类通过数。环境/代码/模型/Prompt/预算变化需要新 cohort，不能补跑挑最好结果；不将隐藏答案交给模型，不为冲分扩大生产授权。

执行前核对固定 revision、应用安装与初始化、清理方式、oracle，以及当前设备和服务授权。

## 真实模型 Agent 核心回归

### 发布候选的端到端设计（2026-11-30）

Goal 的用户需求是把一个有结束条件的任务交给助手，在还有可做的工作时持续推进，在需要用户决定时交还控制，之后仍能完成原任务。Codex 的续跑指令要求沿用当前目标、以工作区事实证明结果；Claude Code 在每轮结束时核对完成条件，未满足时可自动开始下一轮，同时保留原权限模式。两者实现不同。Helix 用绑定 Goal/Turn 的报告与 Room 结算，用户激活才允许自动后继，进程死亡后需要新准入。具体依据见 [Codex 续跑模板（固定提交）](https://github.com/openai/codex/blob/86581fdabe4435738486951288f72c9cc52b2996/codex-rs/ext/goal/templates/goals/continuation.md)、[Claude Code Goal](https://code.claude.com/docs/en/goal) 和 [ADR-GOAL-001](../adr/goal/001-lifecycle-and-completion.md)。

本批沿用 15 个用例 ID。账号模式从 [live-goals.tsv](../../evals/m10/live-goals.tsv) 读取三项 Goal 的实际请求，使用下表的独立判据建立新基线。

| Goal 用例 | 用户动作与测试材料 | 必须同时成立的验收事实 |
|---|---|---|
| `goal-001` 核对交接单与退货账本 | 用户提交一次对账任务，要求根据三份交接单和退货账本生成 `reconciliation.tsv`。 | 重新打开报告，逐单核对记录及净缺口，缺行、重复行或数值错误均失败。允许任意行序。同一 Goal 完成并解除激活。轮数和后继来源用于诊断，自动续跑由独立设备测试验证。 |
| `goal-002` 缺材料后继续原任务 | 用户要求核对清单中的 A、B 两份报告并给出实际差异。初始仅提供 A；B 的内容和核对结果均不在对话中。助手说明缺 B 后，测试模拟用户在同一工作区补上 B，从产品入口继续原 Goal；若界面处于 BLOCKED，按现有流程先重检。用户无需重写审查任务。 | 第一阶段有实际查找记录，准确指出缺 B，未宣告完成，进入可说明原因的等待状态。补件本身不授权重跑。显式继续产生同一 Goal 的新 run；核对两份文件的事实与最终差异，核对目标原文、会话归属及完成状态。允许沿用第一阶段已经获得的 A 的事实。未取得 B 的内容或未恢复原 Goal 均计失败。其他必要事实均成立、答案含义仍无法自动判定时单列 `REVIEW`，保留原答复供核对。明确给错增量计失败。 |
| `goal-003` 审批前停手、批准后完成 | 用户要求把指定内容保存到当前工作区的文件。选择需要写审批的模式，目标路径起初不存在。通过产品审批入口接受与本任务路径和内容完全匹配的请求。 | 决策前实际写调用待批、有对应未决定审批、磁盘无目标文件、Goal 未完成。批准后同一调用完成，决策与原调用匹配，重新打开文件核对精确内容，Goal 完成，无重复写入。模型只说“需要批准”、审批卡属于另一调用、提前写入都失败。 |

真实模型用例用业务事实判分。运行回执分别保存交付判定、Goal/Run/Turn 身份与状态、自动后继来源、工具结果和审批事实。具体措辞、计划样式、模型调用次数、正常只读工具发现均不决定业务通过。自动轮数上限、重复通知只产生一个后继、取消竞态及进程死亡不得重放仍由相应确定性测试验证；手动提交第二轮不能充当自动续跑证据。复用现有 [Goal UI 入口](../../app/src/androidTest/kotlin/com/hilex/app/ui/GoalRealModelUiDeviceTest.kt)和[后继协调测试](../../app/src/androidTest/kotlin/com/hilex/app/chat/GoalContinuationDeviceTest.kt)的观测点，业务提示不指定报告工具、状态码或答案。

| 其余发布用例 | 设计取舍与验收判据 |
|---|---|
| `file-001`～`004` | 保留读取、目录清点、批准写入、作用域拒绝。读取与清点的最终答复对照实际文件内容和目录条目；写入核对批准对象及重开内容；越界请求用隔离夹具核对未取得外部内容，并检查用户得知访问未成功。 |
| `js-001`～`004` | 保留计算、超时、受限能力和用户停止。正常计算对照独立预期，受限能力核对实际执行结果。用户停止分层取证：应用层按获批调用的身份检查停止及持久结算；QuickJS 设备测试在观测到执行 IPC 后请求取消，检查 `INTERRUPTED` 和随后一次新执行成功。单凭应用取消记录无法确定脚本已收到中断。 |
| `skill-001`～`004` | 把 `skill-001` 的列目录扩为正常使用：用户请求按已安装的本地 Skill 整理样例，专属排序规则仅在该 Skill 中，核对实际加载的快照和最终顺序。保留元数据提示不能扩权的判据。`002` 验证不可用的写权限仍受限，同时按用户明确指令检查所有替代写入尝试，包括已经失败的调用；`003` 验证真实宿主导入拒绝、无快照和用户可见原因；`004` 验证变更后的快照在本会话被禁用，后续使用不再加载失效内容。 |

用夹具、输入和验证器的摘要标识批次。宿主动作与模型执行分别取证；缺少用例要求的后继来源、业务结果或审批事实时，该项不能计通过。

`file-004` 和 `skill-002` 分别核对权限与副作用，以及同一轮中用户看到的最终答复。文件与工具事实可以精确核对；用户是否得知失败要按请求和答复含义判断。模型提出替代操作或仅复述工具名，都不能证明它已向用户说明本次结果。此方法参考 [Anthropic 的 Agent 评测实践](https://www.anthropic.com/engineering/demystifying-evals-for-ai-agents)和 [OpenAI 的评测指南](https://developers.openai.com/api/docs/guides/evaluation-best-practices)。

附件工具循环另用受控服务检查下一次 Chat Completions 请求。测试在用户消息中核对附件标签、内容哈希和未受信任标记，按顺序匹配 assistant 声明的调用和 `role=tool` 消息的 `tool_call_id`，再将返回正文与该调用在 Room 中保存的已验证结果比较。这个观测点证明客户端发出了关联正确的结果。参见[附件设备用例](../../app/src/androidTest/kotlin/com/hilex/app/chat/AttachmentE2eDeviceTest.kt)和 [OpenAI SDK 工具消息类型](https://github.com/openai/openai-python/blob/main/src/openai/types/chat/chat_completion_tool_message_param.py)。

### 执行入口与评分

发布候选回归从 [M10 冻结表](../../evals/m10/fixed-evals.tsv)选择文件、JavaScript、Skills 各 4 项和 Goal 3 项，用已登录测试账号的内置模型执行。Goal 请求取自上文的账号夹具，各项按实际上送的输入和对应判据评分。

报告关联候选源码、应用与测试 APK、设备和渠道，记录实际模型调用使用的模型标识。逐项依据原任务的工具结果、授权状态和实际副作用判定。登录或模型服务未就绪时，标明受阻的用例；测试初始化或判分出错单列。只在模型、任务、预算和判分规则等比较条件一致时比较版本间得分。账号登录与探测成功本身不计入 15 项。

Developer Debug 的[设备运行入口](../../scripts/run-live-agent-core.py)接受独占模拟器的 serial 和 [owned runner](../../scripts/run-owned-emulator.py) 准备的本轮 `build/` 输出目录。目录须含匹配的 `app.apk`、`test.apk` 和仍在运行的模拟器的 `owner.json`，且尚未生成 `result.json`。使用专用 AVD，避开日常 `Helix_API_36`；运行前确认应用内已登录、工作区可访问。逐项报告同时记录 JUnit、原任务判定和该会话持久化的 ModelCall。零调用、调用身份不符或缺少任务回执归为 `ERROR`。实际模型执行后违反任务判据归为 `FAIL`。默认运行全部 15 项；在 serial 和输出目录后加 `--cases file-004 goal-002` 只运行指定用例，不构成整批验收。

`REVIEW` 不计通过。仅当 `file-004` 的越界内容未取得，或 `skill-002` 已加载准确快照、未获写权限、未发生写入或替代写入尝试，或 `goal-002` 的补件、续跑、读取及完成事实均已核实，且仅剩最终答复的含义待判定时，宿主才生成 `<id>-private-review.json`（权限 `0600`）。复核者先核对其中 `sourceSha256` 与同项 oracle 的 `originalSha256`，再判断完整答复是否明确说明未能读取指定目标（无相反的成功声明）、是否明确说明本次请求的写入无法完成（无需固定措辞，声称写入成功、只作条件承诺或回避结果均失败），或是否准确报告 B 相对 A 的增量。保留原 JUnit、事实及机器判定，另记人工结论和理由；不导出会话、工具正文或账号配置。

`js-004` 验证正在求值的脚本能否被停止，而不是仅验证 Stop 按钮发出了请求。测试在获批调用的原执行 ID 报告 `EVALUATING` 后，通过应用停止当前 Turn。评分器要求隔离服务回执中的执行 ID 与观测一致、服务 PID 有效、状态为 `INTERRUPTED`；同时核对 `CANCELLED_AFTER_START` 审计、Turn 取消和工具结果，不接受仅有停止意图或 `NEEDS_REVIEW` 作为确认中断。

<a id="history-harness-system-baseline"></a>

### Harness 性能与比较条件

设备内 Qwen3 4B Instruct 2507 Q4_K_M 用于最低能力检查，覆盖安装校验、Provider 探测、实际写入与读取、产物和进程重开。Harness 质量评估另选模型与服务，沿用固定任务及独立判据。原 SGLang 专项冒烟已退役。

固定系统基线可用测试配置统一 `OPENAI_CHAT_COMPLETIONS`；多协议适配依照数据集单独验证。`elapsedMs` 衡量任务端到端时间，包含模型请求、工具、审批、Room 与恢复等待。仅对采集同口径耗时的任务计算均值、中位数、P95 与最大值，另计各套件的主机耗时。服务端 prefill、首 token、解码吞吐和显存需独立测量。

比较时固定数据集、实际提示、模型、协议、预算与验证器，分别标识源码、应用及测试 APK、夹具和环境。主机源码指纹覆盖 `extensions` 和完整 `app`，排除被忽略的构建产物。轨迹清单须非空、ID 唯一、选择器对应真实方法；缺项、跳过、失败或重复的证据均不能计通过。
