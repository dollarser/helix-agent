# 会话、目标、知识与扩展工具的模型输入对照

2026-12-09 核查当前工作树。下表回答两个问题：Hilex 在该工具可见时让模型填什么，同一操作在其他 Agent 的模型请求里怎样表达。`?` 表示 Schema 允许省略，`[]` 表示数组，`{}` 表示无参数。条件必填另述。上游列给出对应操作用到的字段，特别注明仅在宿主 API、命令或示例中找到的行为。固定版本的源码链接随表给出。

Hilex 在应用容器、会话运行时和扩展桥中注册描述符。组装请求时再按会话、模式、来源可用性、恢复状态与工具发现工作集筛选，并给投影后的声明绑定执行身份。例如关闭记忆后不会发送记忆工具，Plan 模式滤掉目标生命周期工具。工具返回的 `hash`、`cursor` 等值只有在下表出现时才是后续调用的输入。[应用注册](../../../app/src/main/kotlin/com/hilex/app/DefaultAppContainer.kt) · [运行时注册](../../../app/src/main/kotlin/com/hilex/app/SessionRuntimeTools.kt) · [请求组装](../../../app/src/main/kotlin/com/hilex/app/chat/ChatRequestAssembler.kt) · [模型投影](../../../app/src/main/kotlin/com/hilex/app/application/tools/ToolModelSchemaProjection.kt)

上游依据取自 DSH `defineTool` 的 `parameters`（DeepSeek 编码器写入 `input_schema`）、OpenClaw 发布包工具对象的 `parameters`、Hermes 注册的 `schema` 和 Codex 组装的工具 spec。DSH 的实验插件只说明启用该插件时的接口。OpenClaw 链接指向本次逐项核对的 `2026.7.1-2` 发布代码，可用工具名或文中给出的 Schema 名定位。[DSH 编码器][wire] · [OpenClaw 会话及网关声明][oc] · [OpenClaw 记忆声明][om] · [Codex 工具组装][cx]

## 会话

`targetSessionId?` 省略时指当前会话；访问其他会话取用户授权目标。下表中的 **共享引用** 展开为 `referenceMessageId?, referenceHash?`，标识已共享的历史快照。**历史分页** 展开为 `beforeSequence?, cursor?`。当前会话使用 `beforeSequence`，指定目标时沿用上次返回的 `cursor`；后者不能与 `beforeSequence` 或共享引用组合。三种定位方式的适用前提不能从字段的可选标记推断。[会话描述符及分页规则][hs] · [创建][hc] · [投递][hd]

| Hilex 工具 | 当前模型输入 | 上游同类输入、差异与出处 |
|---|---|---|
| `session_list` | `cursor?` | OpenClaw `sessions_list(kinds?, limit?, activeMinutes?, messageLimit?, label?, agentId?, search?, archived?, includeDerivedTitles?, includeLastMessage?)` 可筛选并附消息。Hilex 只列获授权目标的元数据，用返回游标续页。[OpenClaw][oc] |
| `session_status` | `targetSessionId?` | OpenClaw `session_status(sessionKey?, model?)` 还接受模型覆盖；Hilex 的状态读取不带修改参数。[OpenClaw][oc] |
| `session_history` | `targetSessionId?`、共享引用、历史分页 | OpenClaw `sessions_history(sessionKey, limit?, offset?, includeTools?)` 要求指定目标，以偏移取页。Hilex 可读当前会话，也能引用被冻结的共享历史。[OpenClaw][oc] |
| `session_search` | `query, targetSessionId?`、共享引用、历史分页 | DSH 实验工具 `session_event_search(query, session_id?, seq_from?, seq_to?, time_from?, time_to?, event_types?, surfaces?)` 查单会话；其 `session_search` 跨工作区内会话查找。DSH 的搜索无游标，Hilex 将查询绑定到一个可访问的历史来源。[注册][ds] · [搜索字段][dsi] |
| `session_read` | `messageId, contentHash, targetSessionId?, referenceOrdinal?, offset?`、共享引用 | DSH `session_event_read(seq, session_id?, before?, after?)` 用事件序号，也可返回邻近摘要。Hilex 以消息 ID 和精确内容哈希读取，`offset` 按 Unicode 字符计，`referenceOrdinal` 当前仅允许 0。[DSH][ds] |
| `session_rename` | `expectedTitle, title, targetSessionId?` | 查到 DSH 宿主改名接口接收 `session, title`，OpenClaw 上述会话工具只在列表里按标题检索。未核实模型专用改名工具接受旧标题作并发前提。[DSH 宿主目录][host] · [OpenClaw][oc] |
| `session_archive` | `targetSessionId?` | DSH 宿主归档接收 `sessionId, options?`，包含运行中工作的处理选项；OpenClaw 的 `archived?` 是列表过滤器。两处均未提供 Hilex 这种保留运行状态的模型归档参数先例。[DSH 客户端 API][client] · [OpenClaw][oc] |
| `session_restore` | `targetSessionId?` | DSH 宿主取消归档接收 `sessionId`。核过同一客户端目录和 OpenClaw 模型会话工具，未找到独立的模型恢复声明。[DSH][client] · [OpenClaw][oc] |
| `session_create` | `requestKey, title` | OpenClaw `sessions_spawn` 必填 `task`，可传 `label, agentId, model, mode` 等，创建后执行任务。Hilex 建空会话，相同键与标题返回原回执，不启动工作或授予新会话访问权。未核实相同的模型建空会话接口。[OpenClaw][oc] |
| `session_queue` | `targetSessionId, requestKey, text` | OpenClaw `sessions_send(message, sessionKey?, label?, agentId?, timeoutSeconds?)` 按目标发送，可等待回应。Hilex 返回持久输入回执，接收与被目标模型消费各有状态，重投可凭键识别。[OpenClaw][oc] · [Hilex][hd] |
| `session_steer` | `targetSessionId, expectedTurnId, requestKey, text` | DSH 实验团队工具 `send_message(target,message)` 可向指定成员补充指令，未提供在途 Turn 校验。此版本 OpenClaw 的 `subagents(action?,recentMinutes?)` 只支持 `list`。Hilex 的 `expectedTurnId` 防止旧指令落入后续 Turn。[DSH 成员投递](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/experimental/tool-agent-team/src/index.ts#L215-L226) · [OpenClaw][oc] · [Hilex][hd] |

## 持久目标、计划与用户交互

| Hilex 工具 | 当前模型输入 | 上游同类输入、差异与出处 |
|---|---|---|
| `goal_get` | `{}` | DSH `get_goal({})` 同样从当前会话解析目标，返回身份与版本供更新使用。[Hilex][hg] · [DSH][dg] |
| `goal_create` | `objective, max_goal_rounds?` | DSH `create_goal(objective, max_goal_rounds?)` 的字段与总轮数语义直接对应。Hilex 声明正整数上限，省略时取用户预算；两者都将创建绑定到人类明确请求。[Hilex][hg] · [DSH][dg] |
| `goal_update` | `goal_id, revision, action, objective?, max_goal_rounds?, summary?` | DSH `update_goal(goal_id, revision, action, objective?, max_goal_rounds?, blocked_reason?)` 同样先读版本；动作有 `edit/pause/resume/complete/blocked`。Hilex 另有 `in_progress`，三种报告动作要求 `summary`；编辑用目标或总轮数，暂停与恢复不带编辑值。DSH 的 `blocked_reason` 只用于阻塞。[Hilex][hg] · [DSH][dg] |
| `goal_report`（历史） | `status, summary`，状态为 `complete/in_progress/blocked` | 核过 DSH 的三个目标工具，其中 `update_goal` 能结束或报告阻塞；未见同样独立的三态报告入口。当时 Hilex 从当前 Turn 绑定解析归属，现已合并到 `goal_update`，要求显式 ID 和修订。[当前报告读取](../../../app/src/main/kotlin/com/hilex/app/goal/GoalModelReport.kt) · [DSH][dg] |
| `ask_user` | `question, options?: string[], multiple?: boolean`，至多 6 个选项 | DSH 默认 `ask_user_question(questions[])`，每题有 `id, question, header?, options?[{label, description?}], multi_select?`。两者支持选择与多选；Hilex 每次提交一题，宿主生成 `questionId` 并返回等待状态。[Hilex](../../../app/src/main/kotlin/com/hilex/app/chat/UserQuestionTool.kt) · [DSH][dq] |
| `plan_submit` | `objective, steps[{title, description}], acceptanceCriteria: string[], assumptions?: string[], risks?: string[]` | DSH `exit_plan_mode(plan)` 接收带标题的完整 Markdown，请求用户审阅。Hilex 把验收条件和 1–64 个步骤作为独立必填结构，保存可审阅的计划。未在该 DSH 工具找到五个结构化字段的直接先例。[Hilex](../../../app/src/main/kotlin/com/hilex/app/plan/PlanTools.kt) · [DSH][dp] |
| `todo_write` | `items[{id, title, state}]`，状态 `todo/in_progress/done/blocked`，至多 50 项、至多一项进行中 | DSH `todo_write(todos[{content,status}])` 同样整表替换，状态为 `pending/in_progress/completed`；该模型输入没有显式条目 ID 或阻塞态。Hilex 以最近成功调用的条目作为清单。[Hilex](../../../app/src/main/kotlin/com/hilex/app/todo/TodoWriteTool.kt) · [DSH][dt] |

## 记忆与知识库

记忆工具的 `scope` 必填，取 `global/project`；宿主解析当前项目身份。`path` 是逻辑 Markdown 路径。知识工具读来源或笔记，均可携带 `referenceInputId?, referenceHash?` 定位共享输入，下表称为 **知识引用**。[记忆注册][hm] · [知识读取与搜索][hk]

| Hilex 工具 | 当前模型输入 | 上游同类输入、差异与出处 |
|---|---|---|
| `memory_list` | `scope` | 查过 OpenClaw `memory_search`、`memory_get` 及 Hermes `memory` 管理声明；前者按词或路径读取，后者面向条目变更，均未见按作用域列出逻辑文件、供后续写入使用的独立参数。[OpenClaw][om] · [Hermes][em] |
| `memory_search` | `scope, query` | OpenClaw `memory_search(query, maxResults?, minScore?, corpus?)` 最接近；`corpus` 选 `memory/wiki/all/sessions`，Hilex 的 `scope` 划分全局与当前项目。[OpenClaw][om] |
| `memory_read` | `scope, path` | OpenClaw `memory_get(path, from?, lines?, corpus?)` 按路径及行段取内容；Hilex 读取指定作用域的 Markdown 并返回当前哈希。[OpenClaw][om] |
| `memory_write` | `scope, path, expectedHash, type, source, body`；类型为 `user/feedback/project/reference` | Hermes `memory(target, action='add', content)` 增加条目，也支持 `operations[]`。Hilex 写逻辑文件，由宿主生成元数据，创建须传 `expectedHash='new'`，替换须传原哈希。[Hermes][em] · [Hilex][hm] |
| `memory_edit` | `scope, path, expectedHash, old, replacement` | Hermes `memory(target, action='replace', old_text, content)` 同样靠旧文本定位。Hilex 还锁定文件版本并要求旧文本匹配一次。[Hermes][em] · [Hilex][hm] |
| `memory_delete` | `scope, path, expectedHash` | Hermes `memory(target, action='remove', old_text)` 通过文本移除条目；Hilex 删除指定版本的逻辑文件。[Hermes][em] · [Hilex][hm] |
| `knowledge_search` | `query, cursor?`、知识引用 | OpenClaw `memory_search(query, corpus='wiki', maxResults?, minScore?)` 有明确的知识库查询入口。Hilex 支持沿用游标，以及针对当前会话共享输入的引用；未在该上游声明中找到对应的快照字段。[OpenClaw][om] · [Hilex][hk] |
| `knowledge_read` | `kind, id, fileIndex?, page?, block?, slide?, offset?, limit?, contentHash?`、知识引用；`kind=source/note` | OpenClaw `memory_get(path, corpus='wiki', from?, lines?)` 支持定位知识文本。Hilex 的定位项对应不同文档结构，能区分文件、页、块和幻灯片；`offset/limit` 控制片段。行段接口仅支持部分对应。[OpenClaw][om] · [Hilex][hk] |

## Skill 与插件

读取与执行投影中的 `skill` 是本轮选择器。同名条目可按来源与所有者区分，必要时再区分版本。组装请求时保存精确身份映射，执行时绑定。管理行里的 **身份** 则展开为模型实际填写的 `source, name, snapshotHash, ownerId?`，其中 `source=BUILT_IN/USER_IMPORTED/PROJECT`。仓库描述符与最终模型声明在这两类操作上有实质区别。[Skill 注册][hsk] · [选择器及反向绑定][sel] · [运行工具][run]

| Hilex 工具 | 当前模型输入 | 上游同类输入、差异与出处 |
|---|---|---|
| `skills_list` | `offset?, limit?`，默认 0、100 | Hermes `skills_list(category?)` 按分类列目录；DSH 在 `skill` 工具可见时向模型提供目录。Hilex 用独立工具分页返回已安装条目及启用状态。[Hermes][es] · [DSH][dk] |
| `skills_read` | `skill` | DSH `skill(name)` 取目录中的精确名称，直接对应单参数加载说明。Hilex 将名字解析到请求时的快照。[DSH][dk] · [Hilex][sel] |
| `skills_read_resource` | `skill, path` | Hermes `skill_view(name, file_path?)` 可用第二个参数读取附属文件；Hilex 将它拆为独立入口，要求相对于所选 Skill 根目录的具体路径。[Hermes][es] · [Hilex][hsk] |
| `skills_scripts` | `skill` | Hermes `skill_view(name)` 和 DSH `skill(name)` 可提供附属资源信息或资源根。核过两者，未见独立模型入口专列已固定版本的脚本及其摘要。[Hermes][es] · [DSH][dk] |
| `skills_run` | `skill, path, args?: string[], workspace?, cwd?, artifacts?, timeoutSeconds?` | Developer 注册，从本轮快照选择脚本再交给 PRoot。核过 DSH `skill(name)` 的资源根和 Hermes `skill_view(name,file_path?)`；两者的加载声明均无“选 Skill、脚本路径、参数数组并执行”的同层字段。[Developer 注册][run] · [DSH][dk] · [Hermes][es] |
| `skills_preview` | `path` | Hermes `skill_view(name,file_path?)` 可看已知 Skill 内容，DSH `skill(name)` 加载目录项；均未找到从工作区草稿路径生成待安装快照哈希的模型输入。[Hilex](../../../app/src/main/kotlin/com/hilex/app/skills/SkillAuthoringTools.kt) · [Hermes][es] · [DSH][dk] |
| `skills_install` | `path, expectedHash` | Hermes `skill_manage(action='create', name, content, …)` 支持建 Skill；查过其管理工具和 Hub 安装实现，未核实将工作区预览哈希交给独立模型安装工具的相同声明。[Hilex](../../../app/src/main/kotlin/com/hilex/app/skills/SkillInstallationTools.kt) · [管理][esm] · [Hub][hub] |
| `skills_enable` | 身份、`scope=SESSION/GLOBAL` | DSH `plugin_manager(action='set_plugin', target, enabled=true)` 可启用 profile 插件；DSH `skill(name)` 只加载指令。未见这两个工具支持独立 Skill 的会话级启用。[DSH 插件][plug] · [Skill][dk] |
| `skills_disable` | 身份、`scope=SESSION/GLOBAL` | DSH `plugin_manager(action='set_plugin', target, enabled=false)` 作用于 profile。Hilex 切换所选 Skill 的独立来源，插件引用可继续保留。[DSH][plug] · [Hilex][hsk] |
| `skills_remove` | 身份 | Hermes `skill_manage(action='delete', name, absorbed_into?)` 可删除命名 Skill。Hilex 仅卸载精确的独立导入项，保留插件仍引用的内容及工作区原件。[Hermes][esm] · [Hilex][hsk] |
| `plugins_preview` | `path`，接受工作区目录、JSON 或 ZIP | DSH `plugin_manager(action='list_bundles', offset?, limit?)` 可发现包。核过其动作枚举，未见对本地候选路径生成安装哈希、端点清单与诊断的预览动作。[Hilex][hp] · [DSH][plug] |
| `plugins_install` | `path, expectedHash` | DSH `plugin_manager(action='install_bundle', target, enabled?, approvedBuilds?, registry?)` 按包规格安装，支持 registry 和构建授权。Hilex 按本地路径安装预览过的内容，哈希来自前一次预览。[Hilex][hp] · [DSH][plug] |

## 设置、提供商与发现

| Hilex 工具 | 当前模型输入 | 上游同类输入、差异与出处 |
|---|---|---|
| `settings_inspect` | `{}` | OpenClaw `session_status(sessionKey?, model?)` 可查状态，`gateway(action='config.get')` 可读网关配置。Hilex 从会话上下文读取可选模型、模式、推理选项与可用能力，调用方无需提供配置路径。[Hilex](../../../app/src/main/kotlin/com/hilex/app/settings/HelixSettingsTool.kt) · [OpenClaw][oc] |
| `settings_apply` | `mode?, providerId?, model?, reasoning?`；模式 `CHAT/PLAN/ACT/GOAL` | OpenClaw `session_status(sessionKey?, model?)` 有会话模型覆盖的直接先例；`gateway(action='config.patch', raw?, baseHash?, …)` 面向网关。Hilex 仅接受当前会话的列举字段，对后续输入生效，切换提供商或模型另受空闲状态约束。[Hilex](../../../app/src/main/kotlin/com/hilex/app/settings/HelixSettingsApplyTool.kt) · [OpenClaw][oc] |
| `provider_setup` | `kind, protocol?, name?, endpoint?, model?, subscription?` | `custom` 允许预填非凭据字段；仅构建提供订阅时才声明 `subscription` 分支与 ID 枚举，该分支执行时只接收 `kind, subscription`。结果为打开宿主配置界面的请求。查过 OpenClaw `gateway` 的配置操作及 DSH profile 插件管理工具，均未见“只预填并转交用户登录”的同类模型输入。[Hilex](../../../app/src/main/kotlin/com/hilex/app/provider/ProviderSetupTool.kt) · [OpenClaw][oc] · [DSH][plug] |
| `tools_search` | `query, limit?, source?, category?`，`limit` 为 1–16 | Codex `tool_search(query, limit?)` 也让匹配工具在下一次模型请求可用。其来源简介写在工具说明中；Hilex 另接受精确来源、分类过滤。返回匹配摘要后才在后续请求提供完整声明。[Hilex](../../../app/src/main/kotlin/com/hilex/app/mcp/McpToolDiscovery.kt) · [Codex 参数及下一次请求语义][cs] |
| `tools_read_result` | `resultRef, offset?, maxCharacters?`，默认 0、8192 | 对照 DSH `session_event_read(session_id?,seq,before?,after?)`，可重读持久事件；OpenClaw `sessions_history` 可取历史工具消息。两者均未声明按不透明的当前会话结果引用和 Unicode 码点续读结果正文。Hilex 区分结果正文与单独的执行日志。[Hilex](../../../app/src/main/kotlin/com/hilex/app/chat/ToolResultReadTool.kt) · [DSH][ds] · [OpenClaw][oc] |

## A2A 与 MCP 动态入口

这里按声明的生成方式列举。实际名称随启用的 Agent、Skill、服务器与工具变化。查看某次会话可调用的实例还需要那一轮的来源绑定与工具工作集。[名称生成](../../../tools/framework/src/main/kotlin/com/hilex/tools/framework/RemoteToolNames.kt) · [A2A 桥][ha] · [MCP 桥][hb]

| Hilex 动态入口 | 当前模型输入 | 上游同类输入、差异与出处 |
|---|---|---|
| `a2a_…`，每个启用的远端 Skill 一个工具 | `task, data?: object, artifactRefs?: string[], outputModes?: string[], stream?: boolean`。`task` 为文本；最多 4 个工件引用、16 个输出模式。 | A2A 项目多 Agent 宿主示例在 `Agent.tools` 注册 `list_remote_agents()` 和 `send_message(agent_name,message)`；`ToolContext` 由框架注入。示例让模型选 Agent，Hilex 已在工具名与执行绑定中固定 Agent/Skill；其余四个可选字段是 Hilex 桥的声明。示例没有为每个 Skill 生成这些参数。[Hilex][ha] · [A2A 示例][a2as] |
| `mcp_…`，每个发现并获准注册的远端工具一个入口 | 按远端 `inputSchema` 的 `properties/required`；某工具可以无参，也可以有嵌套对象。服务器身份、远端工具名由宿主绑定，不作为通用模型参数。 | DSH 将远端 `inputSchema` 放入公开工具 `parameters`，执行 `client.callTool({name: tool.name, arguments: args})` 时用回原名。Hilex 对源 Schema 做兼容性检查与适配，并绑定来源与契约哈希；不能从一个服务实例推导整个 MCP 家族的字段。[Hilex 桥][hb] · [Schema 适配](../../../app/src/main/kotlin/com/hilex/app/mcp/McpToolSchemaAdapter.kt) · [DSH][dm] |
| `mcp_…` / `list_mcp_resources` | `cursor?` | DSH 同名工具接收 `server, cursor?`；Hilex 将服务器编码到本地工具身份，续页使用 Hilex 返回的游标。[Hilex][hr] · [DSH][dr] |
| `mcp_…` / `list_mcp_resource_templates` | `cursor?` | DSH 同名工具也接收 `server, cursor?`，请求 `resources/templates/list`。Hilex 按已绑定服务器列模板。[Hilex][hr] · [DSH][dr] |
| `mcp_…` / `read_mcp_resource` | `uri` | DSH 同名工具接收 `server, uri`，URI 可来自已列举资源或展开的模板。Hilex 只让模型传 URI，宿主绑定服务器并处理返回内容。上述三个本地资源入口只在桥提供 resource caller 时加入。[Hilex][hr] · [注册条件][hb] · [DSH][dr] |

## 模型输入 Schema 关键词逐项审核

以下 43 个具名工具和 5 类动态入口与上表同序。当前列指 Hilex 公共模型投影，字段是否必填见上表。待审列仅针对发送给模型的关键词；现有字段、默认行为、执行校验、来源绑定、权限和恢复前提均按各工具契约执行。本文核对声明和生成器，未抓取每个提供商的实际请求。[投影](../../../app/src/main/kotlin/com/hilex/app/application/tools/ToolModelSchemaProjection.kt) · [协议出口差异](tool-schema-projection-2026-12-09.md)

**位置读法。** 具名工具和宿主生成的 A2A、MCP 资源入口的根均有 `type: object`、`properties`、`additionalProperties: false`；`required` 与上表必填字段对应。全可选时，`session_list/status/history/archive/restore` 及两个 MCP 列表显式给 `required: []`，`goal_get`、`settings_inspect/apply`、`skills_list` 缺省此键。属性位置均在 `properties.<参数名>`，`[]` 下钻到 `items`。下表 `串/整/布尔/数组/对象` 代表该节点的 `type`；字符串、整数、数组的 `a–b` 分别代表 `minLength/maxLength`、`minimum/maximum`、`minItems/maxItems`，只写 `≤` 或 `≥` 表示只声明相应一端。`说明` 指该节点的 `description`；`哈希式` 指 `pattern` 限小写十六进制 64 位。`steps[].description`、`memory_write.type`、`todo_write.items` 分别是业务参数路径，其中的同名词不能当成 Schema 关键词删除。

**待审共通项。** 字段、类型、必填关系及数组元素结构按 Hilex 的现有操作记录。此处的业务必填不证明上游要求同一字段。表中“无直接同类”限于所查版本；无语义对应的可选 Schema 关键词，模型侧待审缺省，以说明传达有效选项或限制，执行侧仍按真实值域校验。待审省略显式空 `required`（空列表不要求任何字段）。43 个具名工具的根 `additionalProperties` 按下表决定。以下“省”只针对列明的位置。DSH 的 `defineTool` 将隐式参数表编译为 `type/properties` 及有必填项时的 `required`，根缺省 `additionalProperties`，嵌套对象按显式设置生成；编码器将 `parameters` 写入 `input_schema`。OpenClaw 列取发布包的 TypeBox 工具声明，Hermes 列取注册字典，二者都只证明该层。Codex 列取模型工具 spec 的生成代码。[DSH 生成器][gen] · [DSH 编码器][wire] · [OpenClaw][oc] · [Hermes][em] · [Codex][cx]

| 模型输入根 `additionalProperties` 的待审决定 | 具名工具 | 同层依据或证据边界 |
|---|---|---|
| 保留 `false` | `goal_get`、`goal_create`、`ask_user`、`todo_write`、`tools_search` | Codex 分别为读取和创建目标、向用户提问、更新步骤状态清单、发现工具显式生成封闭根。DSH 的可比声明使用隐式根，本组采用 Codex 的直接先例。[目标][cg] · [用户提问][cq] · [步骤清单][cp] · [发现][cs] |
| 省略 | `session_list`、`session_status`、`session_history`、`session_search`、`session_read`、`session_rename`、`session_archive`、`session_restore`、`session_create`、`session_queue`、`session_steer` | 对应的 OpenClaw 会话工具未显式设置根封闭；DSH 的事件检索、读取和团队投递使用隐式根。改名、归档、恢复和建空会话缺直接同类。[OpenClaw][oc] · [DSH 会话][ds] · [生成器][gen] |
| 省略 | `goal_update`、`goal_report`（历史）、`plan_submit` | 按版本和动作更新 Goal、提交计划审阅分别采用 DSH 的隐式根。独立三态报告无直接同类；Codex 的状态更新和步骤清单不能佐证这三个完整操作的根封闭。[DSH 目标][dg] · [DSH 计划][dp] · [Codex 目标][cg] · [Codex 步骤][cp] |
| 省略 | `memory_list`、`memory_search`、`memory_read`、`memory_write`、`memory_edit`、`memory_delete`、`knowledge_search`、`knowledge_read` | OpenClaw 的记忆及 wiki 检索、读取声明与 Hermes 的记忆变更输入均未显式封闭根；按作用域列文件无直接同类。[OpenClaw][om] · [Hermes][em] |
| 省略 | `skills_list`、`skills_read`、`skills_read_resource`、`skills_scripts`、`skills_run`、`skills_preview`、`skills_install`、`skills_enable`、`skills_disable`、`skills_remove`、`plugins_preview`、`plugins_install` | Hermes 目录、附属文件与管理工具的输入字典未显式封闭根；DSH 加载和插件管理采用隐式根。独立脚本清单、快照执行、预览等操作缺直接封闭根依据。[Hermes 目录和读取][es] · [Hermes 管理][esm] · [DSH 加载][dk] · [DSH 管理][plug] |
| 省略 | `settings_inspect`、`settings_apply`、`provider_setup`、`tools_read_result` | 可比较的 OpenClaw 会话模型覆盖未显式封闭根；无参能力检查、提供商配置转交及按结果引用续读缺直接同类。[OpenClaw][oc] · [DSH 事件读取][ds] |

| 工具 | Hilex 当前关键词位置 | 上游同层声明与待审取舍 |
|---|---|---|
| `session_list` | `cursor` 串 1–4096，说明 | OpenClaw 列表的 `label/search` 有 `minLength`，`agentId` 有两端长度，未声明游标。保留续页说明，游标长度无直接同类，拟省。[OpenClaw][oc] |
| `session_status` | `targetSessionId` 串 1–256，说明 | OpenClaw `sessionKey` 是可选 string，无长度。省长度，保留当前会话与授权目标的区别。[OpenClaw][oc] |
| `session_history` | `targetSessionId/referenceMessageId` 串 1–256，`referenceHash` 哈希式，`beforeSequence` 整 ≥0，`cursor` 串 1–4096；各项有说明 | `beforeSequence` 按事件序号定位。DSH 的事件序号过滤字段 `seq_from/seq_to` 均声明 `integer` 和 `description`，未声明 `minimum`；OpenClaw `offset` 表示历史列表的分页偏移，不能佐证序号下界。待审保留整数类型和复制 `nextBeforeSequence` 的说明，省略 `beforeSequence.minimum`；ID、游标的长度和哈希正则也省略。[Hilex][hs] · [DSH 序号声明](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/experimental/tool-session-query/src/input.ts#L69-L74) · [OpenClaw][oc] |
| `session_search` | 同 `session_history`，加 `query` 串 1–256、说明 | DSH `query` 为必填 string 有说明；序号过滤器为 integer，无数值界。保留查询与连续翻页说明，拟省长度、哈希式及序号下界；共享范围仍绑定。[DSH 搜索][dsi] |
| `session_read` | `targetSessionId/referenceMessageId/messageId` 串 1–256；`referenceHash/contentHash` 哈希式；`referenceOrdinal` 整 0–0，`offset` 整 0–2147483647、`default:0`；各项有说明 | DSH `seq` 必填 integer，`before/after` 可选 integer；无哈希或码点位置同类。保留值从哪次结果复制、偏移单位及首段缺省说明；拟省长度、正则、整数界与 `default`，原位置及版本仍校验。[DSH 会话][ds] |
| `session_rename` | `targetSessionId` 串 1–256，`expectedTitle` 串 ≤200，`title` 串 1–200，均有说明 | 仅查到宿主 API，无直接同类。保留旧标题可为空及精确匹配说明，长度属本地输入限制，拟省。[宿主][host] |
| `session_archive` | `targetSessionId` 串 1–256，说明 | 宿主归档；模型列表的 `archived` 是布尔过滤器。无直接同类。保留目标说明，拟省 ID 长度。[DSH 宿主][client] · [OpenClaw][oc] |
| `session_restore` | `targetSessionId` 串 1–256，说明 | 宿主取消归档；无直接同类。保留目标说明，拟省 ID 长度。[DSH 宿主][client] |
| `session_create` | `requestKey` 串 1–128，`title` 串 1–200 | OpenClaw spawn 要求 `task`，无独立建空会话同类。拟省长度；保留空会话和同键重投语义。[OpenClaw][oc] |
| `session_queue` | `targetSessionId` 串 1–256，`requestKey` 串 1–128，`text` 串 1–128000 | OpenClaw send 的 `sessionKey/message` 为 string，无长度；`label` 的长度仅用于标签。拟省三处长度，保留投递与回执的身份字段。[OpenClaw][oc] |
| `session_steer` | 同 queue，加 `expectedTurnId` 串 1–128 | DSH `send_message` 的 `target/message` 为必填 string，无在途 Turn 或幂等键同类。拟省长度；两个键仍用于绑定具体投递。[团队工具](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/experimental/tool-agent-team/src/index.ts#L215-L226) |
| `goal_get` | 空 `properties` | Codex `get_goal` 生成空字段、空必填、封闭根；DSH 空参数生成开放根。保留空对象与封闭根有直接先例。[Codex][cg] · [DSH][dg] |
| `goal_create` | `objective` 串 1–16384，`max_goal_rounds` 整 1–2147483647，均有说明 | Codex 的 objective 为 string，`token_budget` 为 integer，以文字提示正数；DSH 轮数为 number 加说明。保留整数、显式请求及总轮数说明，拟省长度和数值界。预算单位仍为轮。[Codex][cg] · [DSH][dg] |
| `goal_update` | `goal_id` 串 ≥1，`revision` 整 ≥0，`action` 串 `enum`，目标和轮数同 create，`summary` 串 1–4096；均有说明 | DSH 的 ID/string、revision/number、action/string enum 有说明，未声明这些界。保留动作枚举和按动作填参说明，拟省上述界。Codex 只更新状态。[DSH][dg] · [Codex][cg] |
| `goal_report`（历史） | `status` 串 `enum`，`summary` 串 1–4096 | Codex `update_goal(status)` 的 status 是必填 string enum，取 complete/blocked/paused；独立三态报告和必填摘要无直接同类。保留有对应的状态枚举表达方式；`in_progress` 和摘要必填仅是本地业务契约，拟省摘要长度。[Codex][cg] |
| `ask_user` | `question` 串 1–1000，`options` 数组 ≤6、元素串 1–200，`multiple` 布尔 | Codex 的 `questions[].options[]` 为封闭对象，题数和选项数写在说明；DSH 选项也是对象，`multi_select` 可选 boolean。保留本地字符串选项与多选，拟省长度和 `maxItems`，在说明中给出可用选项数。[Codex][cq] · [DSH][dq] |
| `plan_submit` | `objective` 串 1–1024；`steps` 数组 1–64，元素为封闭对象，必填 `title` 串 1–256、`description` 串 1–1024；`acceptanceCriteria` 数组 1–32，`assumptions/risks` 数组 0–32，三者元素均串 1–1024 | DSH 提交审阅仅 `plan:string`；Codex 更新计划有数组及封闭步骤对象，无独立验收清单。保留本地可审阅结构；上游对步骤和验收数组没有同层非空界，拟省各数组上下界及字符串长度，执行时仍要求步骤和验收条件非空。步骤正文 `description` 必须保留。[DSH][dp] · [Codex][cp] |
| `todo_write` | `items` 数组 1–50，元素封闭对象，必填 `id` 串 1–64、`title` 串 1–200、`state` 串 `enum` | DSH todos 与 Codex plan 均生成数组、封闭条目、必填文字和状态枚举，无条数或文字长度界。保留条目结构及本地状态，拟省条数和长度；单一进行中在业务层检查。[DSH][dt] · [Codex][cp] |

记忆各行 `scope` 均为带说明的 string enum。`path` 为带说明的串 ≤67。`expectedHash` 是带说明的串，写入接受 `new` 或哈希，编辑和删除只接受哈希。上述关键词只出现在各行列出的字段上。[字段构造][hm] · [字符串辅助函数](../../../app/src/main/kotlin/com/hilex/app/memory/MemoryToolSchemas.kt)

| 工具 | Hilex 当前关键词位置 | 上游同层声明与待审取舍 |
|---|---|---|
| `memory_list` | `scope` | 无直接同类。保留作用域说明；`scope.enum` 与根封闭性均缺同操作依据，模型侧拟缺省。[OpenClaw][om] · [Hermes][em] |
| `memory_search` | `scope`，`query` 串 ≤256、有说明 | OpenClaw `query` 必填 string，`corpus` 可选枚举。`corpus` 选语料、`scope` 选归属，无同义枚举依据。保留查询及作用域说明，拟省 `scope.enum` 和查询长度。[OpenClaw][om] |
| `memory_read` | `scope, path` | OpenClaw `path` 必填 string，`corpus` 可选枚举。保留作用域、逻辑路径说明；`corpus` 未区分全局和项目，拟省 `scope.enum` 与路径长度。[OpenClaw][om] |
| `memory_write` | `scope, path, expectedHash`；`type` 串 `enum`，`source/body` 串 ≤256/32000、有说明 | Hermes `target/action` 用枚举，`content` 用 string 加说明，无文件类型或版本格式。Hermes 两个枚举均与本地 scope、type 值域不同；后两处 `enum` 待审缺省。保留来源、正文及新建哨兵说明，省长度和 `expectedHash.pattern`。[Hermes][em] |
| `memory_edit` | `scope, path, expectedHash`；`old/replacement` 串 ≤32000、有说明 | Hermes `old_text/content` 为带说明的 string；精确一次与空替换属本地语义。保留说明；Hermes 没有 global/project 作用域，拟省 `scope.enum`、长度与哈希式。[Hermes][em] |
| `memory_delete` | `scope, path, expectedHash` | Hermes remove 用 string `old_text` 定位，版本化文件删除无直接同类。保留作用域及版本来源说明，拟省无同义依据的 `scope.enum`、路径长度和哈希式。[Hermes][em] |
| `knowledge_search` | `query` 串 1–200、`cursor` 串 `pattern`（哈希、文件序号、位置）、`referenceInputId` 串 1–100、`referenceHash` 哈希式；均有说明 | OpenClaw wiki 查询为必填 string，未发分页格式或引用哈希。保留复制游标和快照来源说明，省正则与长度。[OpenClaw][om] · [字段说明][kh] |
| `knowledge_read` | `kind` 串 `enum`，`id/referenceInputId` 串 1–100，`contentHash/referenceHash` 哈希式；`fileIndex` 整 0–7，`page/block/slide` 整 1–1000000，`offset` 整 0–2000000，`limit` 整 1–4096；均有说明 | OpenClaw wiki `from/lines` 是无界 integer，`path` 是 string。保留来源分类说明及各坐标的单位和起点；上游无 source/note 判别字段，拟省 `kind.enum`、长度、哈希式和整数界，具体文档定位仍按原规则检查。[OpenClaw][om] · [字段说明][kh] |

下表的“选择器”指 `properties.skill` 的 `type:string`，有本轮候选才生成 `enum`。管理身份的四个属性分别为 `source` 串 `enum`、`name` 串 1–64、`snapshotHash` 哈希式、`ownerId` 串 `pattern`（限定字符集、0–128 位）；必填前三项。读取和运行的最终模型投影已换成选择器。[身份声明][hsk] · [投影][sel]

| 工具 | Hilex 当前关键词位置 | 上游同层声明与待审取舍 |
|---|---|---|
| `skills_list` | `offset` 整 0–1000000、`limit` 整 1–256；两项均无 `default` | Hermes 只有可选 string `category`；无分页直接同类。拟省数值界，以说明给出缺省页长及起点。[Hermes][es] |
| `skills_read` | 选择器 | DSH `name` 必填 string，说明要求精确目录名，未生成 `enum`。本地候选可含消歧名称；DSH 未提供逐轮候选枚举依据，拟省 `skill.enum`，仍使用本轮精确名称映射。[DSH Skill][dk] |
| `skills_read_resource` | 选择器，`path` 串 1–512 | Hermes `name` 必填、`file_path` 可选，均为带说明 string。保留本地选择器与必填相对路径；上游 `name` 无候选枚举，拟省 `skill.enum` 和路径长度。[Hermes][es] |
| `skills_scripts` | 选择器 | Hermes view、DSH skill 无独立脚本清单声明。`skill.enum` 无独立清单同层依据，拟省；调用身份仍绑定所选快照，脚本摘要属于结果。[Hermes][es] · [DSH Skill][dk] |
| `skills_run` | 根说明、选择器，`path` 串 1–512，`args` 数组 ≤128、元素串 ≤8192；`workspace` 串、`cwd` 串 ≤128、`artifacts` 数组 ≤64、元素串、`timeoutSeconds` 整 1–60，后四项各有说明 | 加载工具无直接执行同类。保留选择器、参数及工件数组结构、工作区与前台时限说明；`skill.enum`、长度、条数、时限界均缺此类工具的直接依据，拟省。期限、实参分隔和工件归属仍由运行层执行。[DSH Skill][dk] · [Hermes][es] · [继承字段][linux] |
| `skills_preview` | 根说明，`path` 串 1–512 | DSH 加载已知名称，无草稿预览同类。保留工作区基准说明，拟省路径长度。[DSH Skill][dk] · [根说明][fh] |
| `skills_install` | 根说明，`path` 串 1–512，`expectedHash` 哈希式 | Hermes 管理工具要求 `action/name`，无预览哈希安装同类。保留工作区及引用预览版本的语义，拟省长度与正则。[Hermes 管理][esm] · [根说明][fh] |
| `skills_enable` | 管理身份，`scope` 串 `enum` | DSH 插件 target 为 string、enabled 为 boolean，无独立 Skill 的来源和作用域同类。来源和范围仍必填，其 `enum` 无同层依据，连同名称长度及两个 pattern 拟省。[DSH 插件][plug] |
| `skills_disable` | 管理身份，`scope` 串 `enum` | DSH 插件禁用与启用共用声明。来源/范围枚举无同层依据，拟省这两处 `enum`、长度与两个 pattern；精确身份仍用于解析独立条目。[DSH 插件][plug] |
| `skills_remove` | 管理身份 | Hermes `action` 枚举含 delete、`name` 必填 string；无版本或 owner 格式。上游操作枚举不能佐证来源枚举；拟省 `source.enum`、长度与两个 pattern。[Hermes 管理][esm] |
| `plugins_preview` | `path` 串 1–512、有说明 | DSH 列包使用 offset/limit，无本地预览同类。保留可预览的路径类型说明，拟省长度。[DSH 插件][plug] |
| `plugins_install` | `path` 串 1–512、`expectedHash` 哈希式，均有说明 | DSH 安装的 target 为带说明 string，未声明哈希格式。保留路径和预览输出来源说明，拟省长度与正则。[DSH 插件][plug] |
| `settings_inspect` | 空 `properties` | OpenClaw status 有可选参数，网关读取要求 action；无此无参能力检查的直接同类。保留空对象。[OpenClaw][oc] |
| `settings_apply` | `mode` 串 `enum`，`providerId/model` 串 ≤256，`reasoning` 串 ≤32 且 `pattern` 限标识符 | OpenClaw 模型覆盖为可选 string，无长度；未见其会话声明接受本地 reasoning 格式。会话模式枚举无同义先例，拟省 `mode.enum`、长度和正则，变更仍按会话状态校验。[OpenClaw][oc] |
| `provider_setup` | `kind/protocol` 及可用时的 `subscription` 为串 `enum`；`name/endpoint/model` 串 ≤128/4096/256 | 网关配置与 profile 管理无仅预填并转交登录的同层声明。三个 `enum` 均无此操作的同层依据，拟省枚举关键词及文字长度，在说明中仅列本构建真实可选值；不增加凭据参数。[OpenClaw][oc] · [DSH 插件][plug] |
| `tools_search` | `query/source/category` 串 1–200，后两项有说明；`limit` 整 1–16 | Codex 生成必填 string query、可选 number limit，两处有说明，默认值写在文字中，根封闭；无 source/category 字段。保留封闭根、精确过滤说明和本地整数类型，拟省长度与数值界。[Codex][cs] |
| `tools_read_result` | `resultRef` 串 3–260；`offset` 整 0–2147483647、`default:0`；`maxCharacters` 整 1–8192、`default:8192`；均有说明 | DSH 事件读取的整数参数无数值界，无此结果引用的直接同类。保留复制引用、码点单位及缺省页长说明，拟省长度、数值界和两个 `default`。[DSH 会话][ds] |

| 动态入口 | Hilex 当前关键词位置 | 上游同层声明与待审取舍 |
|---|---|---|
| `a2a_…` | `task` 串 ≤262144，`data` 对象 `additionalProperties:true`，`artifactRefs` 数组 ≤4、元素串 ≤64，`outputModes` 数组 ≤16、元素串 ≤128，`stream` 布尔 | A2A 示例模型工具的 Python 签名提供 `agent_name/message: str`，无每 Skill 五字段的直接同类，未从签名推定生成器输出的正则、长度或根封闭性。保留 `data` 对象、数组及元素类型；`data.additionalProperties:true` 缺省仍允许开放数据，拟省该键、长度、数量，保留执行上限与远端绑定。[A2A 示例][a2as] · [Hilex][ha] |
| `mcp_…` 远端工具 | 根及子节点按获准的远端 `inputSchema`，没有统一 `required` 或固定属性表。显式支持的 2020-12 方言移去根 `$schema`，只在 Schema 节点移去 `format` 注解；同名业务属性仍保留 | DSH 桥直接赋 `parameters: inputSchema`，不经原生 `defineTool` 生成器。待审保留来源声明及现有方言适配；不据本地工具样本全局删除远端 `enum/pattern/additionalProperties` 等约束。[DSH 桥][bridge] · [适配器](../../../app/src/main/kotlin/com/hilex/app/mcp/McpToolSchemaAdapter.kt) |
| `list_mcp_resources`（按服务器生成） | `cursor` 串 ≤4096 | Codex 内置生成器 `server?,cursor?` 均 string 有说明，封闭根；DSH 的 server 必填，两者 cursor 都无长度。保留封闭根、可选游标，省长度。服务器由 Hilex 绑定。[Codex][cr] · [DSH][dr] |
| `list_mcp_resource_templates`（按服务器生成） | `cursor` 串 ≤4096 | Codex 的模板列表也声明可选 server/cursor，DSH 使用相同列表参数生成器。保留封闭根、可选游标，省长度；按该模板列表的响应续页。[Codex][cr] · [DSH][dr] |
| `read_mcp_resource`（按服务器生成） | `uri` 串 ≤4096 | Codex 与 DSH 均要求 `server,uri`，URI 为带说明的 string，无 `format` 或长度。保留封闭根和本地必填 URI，省长度，不增加 server 参数。Codex 这三个内置 spec 都允许有效的模型目录参数覆盖。[Codex][cr] · [DSH][dr] |

[gen]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/core/tools/src/schema.ts#L444-L458
[cg]: https://github.com/openai/codex/blob/0c7362d121d1c7f69540262425fd4e2209fd8e8d/codex-rs/ext/goal/src/spec.rs
[cq]: https://github.com/openai/codex/blob/0c7362d121d1c7f69540262425fd4e2209fd8e8d/codex-rs/core/src/tools/handlers/request_user_input_spec.rs
[cp]: https://github.com/openai/codex/blob/0c7362d121d1c7f69540262425fd4e2209fd8e8d/codex-rs/core/src/tools/handlers/plan_spec.rs
[cr]: https://github.com/openai/codex/blob/0c7362d121d1c7f69540262425fd4e2209fd8e8d/codex-rs/core/src/tools/handlers/mcp_resource_spec.rs
[bridge]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/mcp/mcp-client/src/tools.ts#L229-L239
[kh]: ../../../app/src/main/kotlin/com/hilex/app/knowledge/KnowledgeToolSchema.kt
[linux]: ../../../app/src/developer/kotlin/com/hilex/app/proot/LinuxRunTool.kt
[fh]: ../../../app/src/main/kotlin/com/hilex/app/application/tools/FileToolArguments.kt
[hs]: ../../../app/src/main/kotlin/com/hilex/app/chat/SessionToolDescriptors.kt
[hc]: ../../../app/src/main/kotlin/com/hilex/app/session/SessionCreationTool.kt
[hd]: ../../../app/src/main/kotlin/com/hilex/app/session/SessionDelegationTool.kt
[hg]: ../../../app/src/main/kotlin/com/hilex/app/goal/GoalLifecycleTools.kt
[hm]: ../../../app/src/main/kotlin/com/hilex/app/memory/MemoryTools.kt
[hk]: ../../../app/src/main/kotlin/com/hilex/app/knowledge/KnowledgeReadTools.kt
[hsk]: ../../../extensions/skills/src/main/kotlin/com/hilex/extensions/skills/SkillTools.kt
[sel]: ../../../app/src/main/kotlin/com/hilex/app/application/tools/SkillReadArguments.kt
[run]: ../../../app/src/developer/kotlin/com/hilex/app/proot/SkillScriptRunTool.kt
[hp]: ../../../app/src/main/kotlin/com/hilex/app/plugin/PluginInstallationTools.kt
[ha]: ../../../extensions/a2a/src/main/kotlin/com/hilex/extensions/a2a/A2aDynamicToolBridge.kt
[hb]: ../../../extensions/mcp/src/main/kotlin/com/hilex/extensions/mcp/McpDynamicToolBridge.kt
[hr]: ../../../extensions/mcp/src/main/kotlin/com/hilex/extensions/mcp/McpResourceTools.kt
[wire]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/llm/llm-deepseek/src/serialize.ts#L160-L166
[ds]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/experimental/tool-session-query/src/index.ts#L51-L119
[dsi]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/experimental/tool-session-query/src/input.ts
[host]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/extensions/tool-cordis/src/api-catalog.ts#L2509-L2517
[client]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/extensions/cordis-client-runner/src/client/api-catalog.ts#L365-L379
[dg]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/goal/tool-goal/src/index.ts#L195-L255
[dq]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/interaction/tool-ask-user/src/index.ts#L33-L75
[dp]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/plan/plan-mode/src/index.ts#L275-L305
[dt]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/todo/tool-todo/src/index.ts#L135-L157
[dk]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/skill/tool-skill/src/index.ts#L72-L114
[plug]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/boot/plugin-manager/src/tools.ts#L17-L75
[dm]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/mcp/mcp-client/src/tools.ts#L128-L142
[dr]: https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/mcp/mcp-resources/src/tools.ts#L15-L65
[oc]: https://unpkg.com/openclaw@2026.7.1-2/dist/openclaw-tools-KulZ1cdH.js
[om]: https://unpkg.com/openclaw@2026.7.1-2/dist/tools-DXHLX8MK.js
[em]: https://github.com/NousResearch/hermes-agent/blob/76d832d3857551a029c4b39c23945eb47c16fe5b/tools/memory_tool.py#L1159-L1241
[es]: https://github.com/NousResearch/hermes-agent/blob/76d832d3857551a029c4b39c23945eb47c16fe5b/tools/skills_tool.py#L1855-L1896
[esm]: https://github.com/NousResearch/hermes-agent/blob/76d832d3857551a029c4b39c23945eb47c16fe5b/tools/skill_manager_tool.py#L1670-L1797
[hub]: https://github.com/NousResearch/hermes-agent/blob/76d832d3857551a029c4b39c23945eb47c16fe5b/tools/skills_hub.py
[cx]: https://github.com/openai/codex/blob/0c7362d121d1c7f69540262425fd4e2209fd8e8d/codex-rs/core/src/tools/spec_plan.rs
[cs]: https://github.com/openai/codex/blob/0c7362d121d1c7f69540262425fd4e2209fd8e8d/codex-rs/core/src/tools/handlers/tool_search_spec.rs
[a2as]: https://github.com/a2aproject/a2a-samples/blob/81e5f1bec7f6e47ff3e48ad4c3d405479337e002/samples/python/hosts/multiagent/host_agent.py
