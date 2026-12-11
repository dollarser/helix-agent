# HXA-282：公网 MCP、市场恢复与真实模型验收

日期：2026-10-13（Asia/Shanghai）。本轮Owner授权模拟器、同一OnePlus及现有Qwen/Codex；指定Remote Notes MCP虚拟认证Site，并批准发布最小原生回调修正。保留前次成功、失败与当前pending的区别。本记录不关闭HXA-126真实厂商账号、全部OEM、24h或商店发行边界。

## 实施与来源

当前订阅Runtime合入Developer主APK的`:subscriptions`，使用手机已有Helix登录；未导入主机CLI凭据。错误的旧独立Runtime/库测试宿主配置准备在文件不存在处失败，未读取/刷新主机凭据，已退役；[清理记录](runtime-artifact-retirement-2026-10-13.md)和提交`bee04ad5`保留来源。

公网示例 Site 使用 <https://remote-notes-oauth-demo.shenhuo2580.chatgpt.site> 的 `/api/mcp`。回调仅增加 consumer/developer 两个精确包名，保留 HTTPS/loopback 规则、账号与 token TTL。

两项生产修复：

- `McpOAuthCoordinator`保持原始wire resource，不把省略端口的URL强制改成`:443`。安全绑定比较仍验证规范化endpoint；带默认/自定义端口及路径大小写的原值回归保留。
- `McpHttpClientFactory`把初始化版本guard及响应大小guard移到OkHttp application interceptor，检查解压后内容。此前network interceptor对gzip字节做JSON解析，实际公网响应被错误判为缺protocolVersion，压缩尺寸也不能代表解压后的大小。DNS/SSRF、origin/bearer和禁止重定向保持。

依据[MCP资源绑定要求](https://modelcontextprotocol.io/specification/2026-07-28/basic/authorization)及[OkHttp源码与文档](https://github.com/lysine-dev/okhttp)；采用原请求标识与解压后边界，不增加协议/执行框架。App Links与loopback本轮仅设计咨询，不实现通用OAuth后端。

Site当前没有revocation endpoint，断开结果`vendorRevoked=false`；本地删除凭据不等于远端token已撤销。已部署源码实际支持refresh rotation，不能依据旧checkout断言无刷新能力。

只统计对应业务Turn usage，不含连接探测/目录/安装热身；不同模型tokenizer与套餐计费不同，耗时也有服务/负载差异，不据此排名或折算费用。工具调用包括DENIED/FAILED及成功后恢复，不把内部调用完成当作业务成功。

完整`run-as /proc/PID/fd`元数据快照差异集中在`anon_inode:sync_file`（11→8），其他分类保持；另一次读取该类型已消失。只说明与图形同步fence相关的候选，不据此断定根因或排除泄漏；[Android16 UiAutomation源码](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/core/java/android/app/UiAutomation.java)显示takeScreenshot显式关闭HardwareBuffer并回收中间bitmap，不能直接假定调用者忘记关闭该buffer。后续需区分绘制fence、稳定基线与真实retention，并定位配置投影timeout的实际等待阶段；原资源门禁不降低，完整两小时仍pending。

## 配置投影与截图定向调查

当前源码`ChatService.openSession`原先在`turnGate`外读取配置，再异步发布到`_runControl`，可能覆盖已经在同一gate内持久化/发布的新配置。现将读取与发布一起放入该gate，workspace准备仍在gate外。

资源夹具已增加触发FD门禁时逐条描述符元数据，避免单行4KiB截断；不读取描述符内容，不改变采样值、物理边界或失败结论。此前PROTOCOL没有原始帧，仍未关闭。

实际发现夹具在清理/返回后立即取基线，未等同一渲染阶段，而idle样本在界面稳定后获取。修正仅作用连续测试：要求MainActivity处于RESUMED，确认一帧已提交（最大5秒，失败直接失败），再固定静置1秒，基线与每组测量均相同。采用[Android官方FrameCommit API](https://developer.android.com/reference/android/view/ViewTreeObserver#registerFrameCommitCallback(java.lang.Runnable))和既有app resource fixture的固定静置惯例；不按FD值重试、不GC、不改两warm任务及FD+8/线程+16/PSS+96MiB。帧提交本身不保证全部资源已稳定，故保留一致静置及后续idle门禁。

## Skill 参数与屏幕外目标定向收尾

生产修正仅澄清当前契约：Skill 工具描述及可选 `sessionId` 字段说明要求模型省略会话提示，由宿主真实调用身份绑定；非空 schema、准确 source/name/hash、跨会话读取拒绝和审批边界不变。Mobile Use 短规则说明新观察/滚动本身不是阻塞，模型应继续原授权内观察→操作→核验，只有实际缺能力、授权或用户输入才结束等待；不改变 AgentLoop，不由执行器代做滚动，不重放未知副作用。按[Claude Code 官方 Skills 文档](https://code.claude.com/docs/en/skills)的按需流程指导思路，保留短关键规则和按需正文，未复制参考代码或推导其会话参数与 Helix 相同；当前设计已补同一 ADR-SKILLS-001 的 Decision history。

新增主机 schema 回归覆盖 list/read/read_resource 省略会话参数可用、空参数仍拒绝；原 caller isolation 测试保留。新增 `ProgressiveSkillModelDeviceTest#mobileOffscreenFind`：提示模型先实际查找屏幕外按钮，随后由模型自主获取新观察、选择滚动容器并执行；验收同时要求真实 offscreen 结果、后续成功滚动、独立结果 `TEST_DONE:你好 Helix` 与点击次数恰为1。普通表单/热身/连续模式不追加该分支要求，未削弱既有断言或提供容器 token、坐标/点击答案。

## Owner追加：通用指导与完整连续验收

Owner随后明确要求完成剩余工作并优化系统提示、内置工具描述与Skill，当前沿用已授权自有API36、匿名localhost:30008 Qwen合成范围。通用base.md从4672缩至3899 UTF-8字节，合并重复发现/恢复说明，保留当前schema才可调用、下一次请求曝光、独立并发/依赖顺序、模式和权限、UNKNOWN不重放、Goal报告及实际完成核验；补简洁用户语言输出，不把内部token/hash作为普通答复内容。

参考[Codex工具发现模板](https://github.com/openai/codex/blob/main/codex-rs/core/templates/search_tool/tool_description.md)的下一请求曝光、[Codex GPT-5.2仓库提示](https://github.com/openai/codex/blob/main/codex-rs/core/gpt_5_2_prompt.md)的任务完成和简洁沟通原则，以及[Claude Code官方最佳实践](https://code.claude.com/docs/en/best-practices)的短通用指导、按需领域流程和可核验结果。参考特定源文件，不将其称为所有Codex模型/桌面版统一提示；未复制第三方文本或改变Helix权限契约。

find/scroll/snapshot描述、实际offscreen actionHint、Android短Skill及参考资料统一明确：find也替换旧token；先snapshot取得scrollable=true容器，再滚动该容器，不使用屏幕外按钮/点击token。提示不代模型滚动。Browser短Skill补陈旧/歧义目标与当前schema，内置Skill Creator补完成检查/阻塞分类，安装Skill补宿主会话身份并改为当前Extensions配置入口。原执行策略、schema、工具版本、审批/取消与资源阈值不变。

保留输出上限，缩短提示并为真实offscreen结果增加输出schema验证；同时夹具固定最初用户Turn身份，记录所有关联Turn的state/error，清理所有本轮Turn后才删除自有会话。没有扩大执行授权或使自动恢复重放动作。

## 提前结束的分层调查（Owner追加分析）

结束分为两层：OpenAI Chat decoder接收服务端stop，生成Completed；ModelStreamState记录该原因；AgentLoop.runToolRound在finishedToolCalls为空时返回null，随后结束Turn。服务端结束的是一次模型响应；Harness结束的是整个Turn。此路径没有漏掉本来存在的调用，但也没有独立证明业务任务达成；COMPLETED不是业务成功证据。当前Wire decoder在缺少finish chunk、工具增量未闭合或流损坏时报告PROTOCOL，不能把本轮正常stop与历史R1缺原帧的PROTOCOL混为一因。

Owner确认上游为SGLang并提供手写代理代码。该代码对开发者/系统消息和reasoning参数做请求兼容映射，只在特定400上下文溢出时减少max_tokens重发一次；响应通过aiter_raw逐字节转发，不解析/重写finish_reason、matched_stop或tool_calls。异常捕获可能掩盖连接中断，因此仍需关注截断，但不能解释上述完整终态里出现的具体matched_stop。仅按提供的代码核对，不把它当作已校验的部署版本hash或服务器日志。

[SGLang官方停止实现](https://github.com/sgl-project/sglang/blob/main/python/sglang/srt/managers/schedule_batch.py)在生成token命中EOS/stop-token集合时产生type=stop及matched token ID；[官方OpenAI适配](https://github.com/sgl-project/sglang/blob/main/python/sglang/srt/entrypoints/openai/serving_chat.py)输出matched_stop并在识别工具调用后转换结束原因。[Qwen官方27B tokenizer](https://huggingface.co/Qwen/Qwen3.5-27B/blob/main/tokenizer_config.json)将248046映射为im_end。若实际部署沿用该tokenizer且代理与提供代码一致，这支持模型生成消息结束符，而非Helix截断；Qwen3.8-27B只是当前服务别名，实际checkpoint/tokenizer、SGLang版本与启动参数尚未提供，不能仅凭别名断定实际模型版本或唯一采样根因。

同时发现确定的Helix回填结构变化：TurnCoordinator.commitModelToolStep将一次模型响应的非空文字和工具调用保存为两个相邻assistant记录，ChatHistoryBuilder逐记录投影，Chat Completions encoder分别发送。R5 wire779实际有8条assistant对应5个调用步骤，三条“我要操作”的纯文字各自独立于随后的工具调用消息；原始服务响应则在同一响应中同时携带文字/调用。[Qwen官方模板](https://huggingface.co/Qwen/Qwen3.5-27B/blob/main/chat_template.jinja)会对每条assistant分别添加im_end，因此拆分增加了独立叙述的消息结束边界。这是已证实的表示差异，可能影响模型的后续调用选择；没有相同输入的有界对照，不能证明它是提前EOS的唯一原因或修正即可100%消除。当前ModelMessage没有reasoning_content，模板支持该字段但也接受空值；遗漏推理不是本轮已证实的根因，不擅自扩大推理文本持久化。

后续优先核对实际checkpoint、tokenizer、SGLang版本/启动参数、有效采样和parser，并用同一合成失败输入对照“原消息结构/保持单次响应文字与调用同条消息”的输出决策；如能直连上游，应同时对齐代理前后流与SGLang原始生成结束信息。之后再决定是否修正按原model-call身份的wire投影、以及是否需要保留权限/取消/UNKNOWN边界的有界完成检查。不能盲目合并不同模型步骤、全局强制tool_choice=required、忽略EOS、由宿主补点或不断重试；这些会改变正常回答/失败交接或副作用语义。当前阶段只分析，不新增执行域/完成判定机制，也不改写R3/R4/R5失败。

### 开源Agent源码对照

Owner追加要求参考开源Agent。2026-10-13只读核对DSH固定d743267388641bc76f17c45ce8b4c231aed1d32c、Codex公开核心044e74fef3d1af2b01f4375158ac1e7ad4ae17ea，以及LangGraph main读取快照（文件SHA-256 d3b98412c47daba13de4fca50fb7ab2e37f08705db6ab549f3ab8fab6600bc8d）。未运行这些产品或复制源码到生产；Codex公开核心不等同本机私有桌面服务。初次旧codex.rs/OpenCode路径404后从官方目录找到Codex当前session/turn.rs；DSH旧本地目录已无可读源码，实际比较用官方固定版本。没有依据失效路径猜测实现。

| 参考实现 | 源码事实 | 对Helix的意义 |
| --- | --- | --- |
| [DSH agent.ts](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/core/agent-loop/src/agent.ts) | 一次响应的blocks构成同一个assistant/message，包含文字与tool-call；没有tool-call返回completed。turn-stopping事件允许已装配逻辑提供后续输入，但无默认通用业务成功证明 | no-call结束不是Helix独有。可借鉴保持原模型步骤消息完整，不能宣称DSH会自动纠正每次计划式最终回复 |
| [Codex turn.rs](https://github.com/openai/codex/blob/044e74fef3d1af2b01f4375158ac1e7ad4ae17ea/codex-rs/core/src/session/turn.rs) | follow-up综合工具后续与待投递输入；服务响应明确end_turn=false时继续；结束前可运行Stop hooks，将有界反馈转为续跑。Responses消息/函数调用按原生类型处理 | 显式继续信号与结束前检查优于从自然语言猜测。Qwen Chat Completions不提供相同契约，不能把文字“让我操作”直接当可信end_turn=false，也不能把Responses项目结构原样移入Chat协议 |
| [LangGraph chat_agent_executor.py](https://github.com/langchain-ai/langgraph/blob/main/libs/prebuilt/langgraph/prebuilt/chat_agent_executor.py) | AIMessage无tool_calls默认END；可配置post_model_hook或结构化答复。工具调用保存在同一AIMessage，正常工具结果进入下一轮 | 可提供显式验证入口，但该入口自身不证明任务成功，也不授权后续副作用 |

本轮采用的分析方向为：先恢复协议对应的原始消息结构，核对服务配置并做固定失败输入对照；然后再评估有实际完成条件的有界检查。通用hooks框架、新执行域、强制工具调用或无限“再试一次”不由这次调研自动授权。消息拆分是已确认的Helix表示差异，其对提前EOS的因果贡献仍需对照；服务器采样、实际tokenizer/parser及模型本身的工具决策能力同样不能从一次stop完全归因。

## 同次模型响应回填修正（Owner授权实施）

保留既有两个UI记录及原事务边界：模型侧canonical TOOL_CALLS记录首项增加assistantText，存同次响应的可见文字；原文字记录标为TOOL_PROGRESS，仅用于显示，模型历史/物理正文读取不重复消费。一个ModelMessage携带原文字和原顺序调用，参数/ID不改写；普通最终TEXT、已有未关联记录不猜测合并。仅actual工具批次commit产生该表示，不把没有调用的承诺重新标成实际执行，不改变stop、取消、权限或UNKNOWN控制。Room schema不变，也不引入推理文本持久化或通用hooks机制。

主机新增正常混合响应、中文/引号换行、原调用顺序与失败/拒绝结果、损坏/重复绑定元数据、无显示副本时的完整回填、普通相邻消息不合并、压缩剩余请求及pending batch保护、显示取消保持回归。

屏幕像素的取样应与当前 Activity 的已提交帧绑定。参见 [Android PixelCopy](https://developer.android.com/reference/android/view/PixelCopy)。
