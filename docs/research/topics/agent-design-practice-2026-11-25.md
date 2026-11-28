# Agent 设计细节与竞品对照（2026-11-25）

## 研究问题

HXA-232 的教训是先问“谁能知道这件事”。普通聊天的停止操作由宿主受理，宿主能证明原 Turn 已停止、迟到的输出不能恢复它、尚未启动的工具不会再派发。上游模型是否还在计算属于另一层；把它的回执设成前置条件，会让一个已经生效的用户操作永远无法验收。真实运行中的本地执行器仍占物理容量，已经发生的外部效果仍须依据原始事实核查。某些后台任务 API 能取消有身份的远程作业，例如 OpenAI Responses 的 cancel 接口要求创建时指定 `background=true` 并提供 response ID。[OpenAI SDK 的取消契约](https://github.com/openai/openai-python/blob/main/src/openai/resources/responses/responses.py) · [HXA-232 实测](../../completion-records/HXA-232.md) · [Claude Code 的交互中断](https://code.claude.com/docs/en/how-claude-code-works#interrupt-and-steer)

11 月 25 日的初版对照当时的 ADR、生产路径、已有回归与竞品一手材料，未采集用户发生率。各节保留原问题和竞品依据；后续实现与验收按日期记录。仓库通用设计规则见 [AGENTS.md](../../../AGENTS.md#task-and-change-discipline)。

## 自动压缩无收益时，仍可发送的任务也会失败

**原问题。** 11 月 25 日，长任务刚到自动压缩阈值，原请求仍满足硬容量限制。如果预检即判定没有收益，Helix 可以继续任务；若已启动摘要且产出的有效摘要连续没有节省空间，最多三次后原 Turn 会收到 `CONTEXT_NO_GAIN`。这两条生产路径当时已有不同的回归断言。[ADR-AGENT-002](../../adr/agent/002-context-compaction.md#decision) · [ContextCompactionRound.prepare / recover](../../../core/agent/src/main/kotlin/com/helix/core/agent/ContextCompactionRound.kt) · [ContextSummaryValidationTest 的自动与手动边界回归](../../../core/agent/src/test/kotlin/com/helix/core/agent/ContextSummaryValidationTest.kt)

**竞品对照。** Gemini CLI 的该条自动压缩路径在摘要导致 token 数膨胀时记录失败，随后调用方单独计算下一请求的剩余窗口，预计超窗才在该检查处返回。Claude Code 明确记录短时间反复填满窗口时会停止自动压缩并提示错误。前者给出“维护失败后仍做请求准入”的实现，后者说明真正反复超窗也需要终止条件。[Gemini CLI 固定提交的调用方](https://github.com/google-gemini/gemini-cli/blob/08e9a20f749aefcbda38622ac757899c3d6216e0/packages/core/src/core/client.ts#L733-L759) · [压缩结果处理](https://github.com/google-gemini/gemini-cli/blob/08e9a20f749aefcbda38622ac757899c3d6216e0/packages/core/src/core/client.ts#L1292-L1326) · [Claude Code 的上下文窗口说明](https://code.claude.com/docs/en/how-claude-code-works#when-context-fills-up)

**11 月 27 日修改。** 自动摘要有效但无收益时，保留该次调用的费用和原历史，重新组装普通请求并检查硬容量、消息协议及正常执行预算。可发送时继续任务；仍然超窗时沿用最多三次的摘要机会。回退不发布 checkpoint。手动 `/compact` 和取消继续独立结算。详见[当前压缩决策](../../adr/agent/002-context-compaction.md)。

## 分支确认的两个结果被界面混淆

1. **不同会话各自确认时，两个分支均应创建。** 审查时发现，会话 A 的复制尚未结束，服务级 `forkBusy` 会静默丢弃用户在 B 的确认。现已移除该全局限制，同一弹窗仍只消费一次确认。API 36 设备回归阻塞存储后连续确认 A、B，验证两份分支各自包含正确的消息，界面最终打开 B 的分支。[分支 ADR](../../adr/agent/007-session-fork.md) · [并发分支设备用例](../../../app/src/androidTest/kotlin/com/helix/app/ui/SessionForkFlowDeviceTest.kt) · [ChatScreen](../../../feature/conversation/src/main/kotlin/com/helix/feature/conversation/presentation/ChatScreen.kt) · [ChatService.forkFromMessage](../../../feature/conversation/src/main/kotlin/com/helix/feature/conversation/application/ChatService.kt)
2. **分支失败时按原因提供恢复动作。** 11 月 27 日复核确认：Room 原子写入、目录刷新重试及切换会话后的导航保护均已实现，消息前缀无效和存储写入失败却仍显示同一提示。现仅对已确认的前缀问题建议改选更早消息。创建失败时保留来源，允许从原消息再次确认。OpenCode 与 Codex 的分支界面也在失败后保留当前会话并恢复操作；对应的固定版本代码和测试见[分支 ADR](../../adr/agent/007-session-fork.md#decision-history)。[RoomSessionCatalog](../../../app/src/main/kotlin/com/helix/app/infrastructure/conversation/RoomSessionCatalog.kt) · [界面提示](../../../feature/conversation/src/main/res/values/conversation_actions.xml) · [Claude Code 分支语义](https://code.claude.com/docs/en/sessions#branch-a-session)

## 工具搜索忽略用户给出的服务名

审查时，在两个已启用的 MCP 服务都提供 `create_issue` 的情况下，分别搜索 `mcp__gitlab__create_issue` 和 `mcp__github__create_issue`，不另传 `source`。若未精确命中 Helix 注册名，`searchCatalog` 仅取最后一段，两个查询进入同一排名。`limit=1` 时至少一个限定查询可能推荐错误来源。这里发生在工具发现，尚未执行外发。Claude Code 的限定名同时表达服务和工具；Helix 的注册元数据也保存二者。建议能映射来源时优先匹配该服务，映射失败时明确标为替代项。验收应同时覆盖限定查询、普通跨服务搜索、禁用服务和“搜索词不能成为可执行别名”。[McpToolDiscovery.searchCatalog](../../../app/src/main/kotlin/com/helix/app/mcp/McpToolDiscovery.kt) · [ToolSource](../../../tools/framework/src/main/kotlin/com/helix/tools/framework/ToolSource.kt) · [Claude Code 的 MCP 名称](https://code.claude.com/docs/en/permissions#mcp)

| 用户旅程 | 可核对的竞品行为 | Helix 的处理与依据 |
| --- | --- | --- |
| 安装和更新 | Claude Code 用插件名、服务名限定工具，重名配置按所在层的优先级解析；VS Code 添加服务器时指定身份，并分别提供信任、启停和移除操作。[Claude Code MCP](https://code.claude.com/docs/en/mcp) · [VS Code MCP](https://code.visualstudio.com/docs/copilot/customization/mcp-servers) | Owner 决定安装时拒绝完整公开命名空间冲突，不自动改名。更新原安装可以沿用自己的命名空间。同一工具服务不同组织时用参数或受授权的配置选择目标，不为公司复制插件。 |
| 注册与命名 | Gemini CLI 的工具名含服务别名和动作名，发给上游时仍使用原动作名。MCP 要求单服务工具名应唯一，未规定客户端如何聚合检索。[Gemini CLI](https://geminicli.com/docs/tools/mcp-server/#3-tool-naming-and-namespaces) · [MCP Tools](https://modelcontextprotocol.io/specification/2025-11-25/server/tools) | Helix 将端点 ID 和动作名绑定为带摘要的注册名。内部执行身份不代替公开命名空间唯一约束。不同命名空间可有相同动作，每项保留实际注册名和来源。 |
| 模型按用途找工具 | Claude Code 的 ToolSearch 搜索并加载延迟工具；当前会话暴露的调用说明支持 `query`、精确 `select:` 和 `max_results`。Codex 固定版本使用非空 `query`、可选正 `limit` 和 BM25 排名。Anthropic 托管 BM25 使用 `query`，Regex 使用 `pattern`；检索名称、描述及参数名和说明，默认最多 5 条。[Claude Code 工具参考](https://code.claude.com/docs/en/tools-reference) · [Codex 实现](https://github.com/openai/codex/blob/0c7362d121d1c7f69540262425fd4e2209fd8e8d/codex-rs/core/src/tools/handlers/tool_search.rs) · [托管接口](https://platform.claude.com/docs/en/agents-and-tools/tool-use/tool-search-tool) | `tools_search` 是会话内模型工具。Helix 自有的 `source/category` 可精确缩小范围；默认 8、最大 16 是已有本地设置。普通 `create_issue` 可跨来源匹配；`mcp__gitlab__create_issue` 只搜索该服务段和动作。 |
| 多命中、零命中与执行 | Codex 可返回多个匹配函数；托管搜索返回多个引用或空数组。API 展开定义后模型选择具体调用。两者均支持有限结果，无法用返回一条证明目录只有一个匹配。 | 同一简称命中两个可见工具时也返回普通列表，先筛准入及可用性后应用数量上限。未知来源不会自动改搜其他服务。下一请求沿用真实工作集与预算；搜索成功不能证明已执行、获批或产生外部效果。若用户指定了账户而可见信息无法辨别，首条结果也不能证明该账户。 |

[安装目标选择](../../../app/src/main/kotlin/com/helix/app/plugin/PluginImportPreview.kt) · [端点绑定](../../../app/src/main/kotlin/com/helix/app/plugin/PluginEndpointBindings.kt) · [MCP 发现 ADR](../../adr/mcp/001-client-and-discovery.md) · [限定来源回归](../../../app/src/test/kotlin/com/helix/app/mcp/McpToolDiscoveryTest.kt)

## 反问显示的选择与提交的答案不一致

11 月 27 日复核确认：修正前，多选“结论、风险”后输入“风险按严重度排序”，两个选项仍显示选中；反方向从自定义文本切回选项，服务也会优先发送旧文本。持久化与去重先前已实现。现沿用 Claude Agent SDK 官方 free-text 示例的替代回答语义：输入非空白正文时清除选项，再选选项时清除正文；多选按题目顺序发送。回归比较提交前有效选择、持久消息和模型请求中的答案。答案仍是普通输入，不能授予工具权限。[UserQuestionDialog](../../../app/src/main/kotlin/com/helix/app/ui/UserQuestionDialog.kt) · [UserQuestionService](../../../app/src/main/kotlin/com/helix/app/chat/UserQuestionService.kt) · [Claude Agent SDK 用户输入](https://code.claude.com/docs/en/agent-sdk/user-input#support-free-text-input)

## 文件版本校验要求模型预先索取并回传摘要

11 月 25 日审查时，普通 `read` 默认不计算整文件 SHA-256，当时的 `edit` 却要求 `expectedSha256`。用户先让模型读文件、随后才提出编辑时，即使文件一直没变且旧文本唯一，只有普通读结果的模型也要重新带 `includeSha256=true` 读取。Gemini CLI 的精确替换由调用方提供文件路径和新旧文本，没有模型必传的整文件 SHA 字段；这不能证明两者有相同的并发保护。[ReadTool](../../../tools/files/src/main/kotlin/com/helix/tools/files/ReadTool.kt) · [EditTool](../../../tools/files/src/main/kotlin/com/helix/tools/files/EditTool.kt) · [Gemini CLI 固定版本 EditTool](https://github.com/google-gemini/gemini-cli/blob/08e9a20f749aefcbda38622ac757899c3d6216e0/packages/core/src/tools/edit.ts)

11 月 27 日沿实际模型请求重新核对：普通单处 `edit` 已匹配当前唯一文本。整文件操作的宿主绑定和文件系统提示都已支持复用完整小文本；遗留的是 `read` 与 `edit` 工具说明仍指示一律索要整文件摘要。现已统一工具说明及缺少版本时的回执。已验证的完整 UTF-8 读取（不超过 32 KiB）可直接复用，片段或更大文件使用 `includeSha256=true`。Claude Code 的 Edit 说明允许在能免提示读取、且旧文本仍能唯一精确匹配等条件下编辑已变化的文件；DSH 的可选观察策略复用宿主记录的读取版本，模型面对缺失或过期版本时才重读。Helix 的 32 KiB 是本地完整字节证据的现有界限。[Claude Code Edit](https://code.claude.com/docs/en/tools-reference#edit-tool-behavior)[宿主绑定](../../../app/src/main/kotlin/com/helix/app/application/tools/FileEditObservation.kt) · [模型请求投影测试](../../../app/src/testDeveloper/kotlin/com/helix/app/application/context/PluginPromptWireTest.kt) · [DSH 固定版本观察策略](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/fs-observation-policy/README.md)

## 应保留的差异

- **前台等待与后台租约。** Claude Code 支持把运行中的 Bash 放到后台；Helix Developer 对时长不确定且已有相应授权的作业提供 `code_linux_job_start` 的 `AUTO`，短暂等待后可返回原 Job。同步 `bash` 的截止时间会触发终止。适合先改善工具选择和提示，不能把前台超时等同于后台授权，或通过重跑命令“转后台”。[Claude Code 后台命令](https://code.claude.com/docs/en/interactive-mode#background-bash-commands) · [Helix 后台作业契约](../../../app/src/developer/kotlin/com/helix/app/proot/DetachedJobTools.kt) · [执行器截止时间](../../../runtime/proot-app/src/main/kotlin/com/helix/runtime/proot/app/ProotJobRunner.kt)
- **工具并发与恢复。** 当前调度器按容量及实际冲突的 runtime key 准入；本次没有找到“所有文件写入一律全局串行”的依据。手机进程可能被 Android 独立终止，判断可用槽位仍需要执行器退出事实。恢复时保留原执行身份、禁止自动重放未知副作用有直接设备证据。Codex 的 app-server 回归在重复 resume 后执行 thread/read，断言旧 Turn 的 ID 保留且状态仍为 Interrupted；该测试观察的是宿主记录。Helix 的队列同 revision 只成功恢复一次、Goal 的轮次不会因重启清零，均有单独证据。[Codex 固定版本恢复测试](https://github.com/openai/codex/blob/32119bac269b881d512b82df74af285e8c60adc2/codex-rs/app-server/tests/suite/v2/thread_resume.rs#L5133-L5241) · [ToolScheduler](../../../tools/framework/src/main/kotlin/com/helix/tools/framework/ToolScheduler.kt) · [EffectFootprint](../../../tools/framework/src/main/kotlin/com/helix/tools/framework/EffectFootprint.kt) · [HXA-232](../../completion-records/HXA-232.md)

## 实现与验收记录

初版跨会话分支确认和 MCP 限定来源搜索已完成 Debug 验收。以下数字对应初版。Consumer 与 Developer 通过完整 Debug 主机门禁；Developer 的 `McpToolDiscoveryTest` 通过 50/50，覆盖安装时生成的端点 ID、显示名歧义和显式来源消歧。隔离 API 36 模拟器上的分支与工具发现回归通过 26/26，无跳过。日用 `Helix_API_36` 已覆盖安装同一 Developer Debug APK，设备端 `base.apk` 的 SHA-256 与验收候选一致。

安装约束变更前的搜索修订版另经完整 Debug 主机门禁。Developer 的 `McpToolDiscoveryTest` 通过 52/52，含同名安装的独立回查、筛选和撤销；隔离 API 36 Developer 的工具发现与分支回归通过 26/26。日用 `Helix_API_36` 已覆盖安装本轮隔离回归使用的 Developer Debug APK，设备端 `base.apk` 的 SHA-256 与该候选一致。该设备回归未使用真实外部账户，亦不证明模型能根据缺失的账户信息还原用户意图。

完整命名空间冲突拒装已通过 Debug 验收。首个设备候选因市场安装提示的字符串读取不能感知配置变化，未通过 Consumer Debug Lint。改用 `LocalResources` 后，最终候选重新通过完整 Debug 主机门禁（包括 Consumer 与 Developer Lint），并在隔离 API 36 Developer 上重新通过九组设备回归 47/47，覆盖本地导入的冲突提示、市场安装与更新、`plugins_install` 已获批准仍拒绝冲突，以及工具发现和会话分支。日用 `Helix_API_36` 已覆盖安装最终设备回归所用 APK，设备端 `base.apk` 的 SHA-256 与该候选一致。

11 月 27 日按源码重新审查的四条路径为自动压缩、分支失败、反问回答和整文件操作。定向 JVM 回归中，自动压缩通过 55 项、分支通过 37 项、反问通过 13 项、文件通过 10 项。压缩专项覆盖两条实际调度结果：原历史仍满足准入时发送普通请求，Goal 预算不足时在下一次 Provider 调用前停止。首轮设备回归运行 60 项，其中 4 项压缩界面测试失败。测试改从聊天输入框提交 `/compact`，在回环服务注入一次 503，并分别验证累计用量超过单次窗口时可继续、当前请求确实超窗时停止。最终候选重新通过完整 Debug 门禁及双渠道 AndroidTest APK 构建，API 36 Developer 的 61 项联合设备回归全部通过，零跳过。日用 `Helix_API_36` 已覆盖安装设备回归所用 APK，读回摘要与候选一致。

文件与 Goal 之前的设备及真实模型验收见[随包能力专题](builtin-host-model-boundaries-2026-11-26.md#当前契约验收与剩余验证)。
