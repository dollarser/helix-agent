# ADR-AGENT-013: Markdown-native Agent Memory

Status: accepted
Date: 2026-09-27; revised 2026-10-15
HXA: HXA-230, HXA-293
Deciders: Project owner（2026-10-15 要求按评审更新目标设计和任务；接受范围见 Decision，实施另计）

## Context

会话历史、压缩检查点与执行状态不能替代可检查、可编辑的长期知识。所有者授权实施 HXA-230；Workspace identity 标识资源，项目归属由后续 HXA-246 的显式 Project registry 与成员关系解析，不由路径相近推导。

## Decision

- Markdown 是唯一语义正文，默认存于 app-private `memory/global/` 与 `memory/projects/<project-id>/`；不修改用户 repo，不复制正文到 Room。首版 metadata/search index 每次从有界文件集重建，没有第二份持久正文或数据库迁移。
- Global 提供 user/feedback/reference；project 类型只允许 Project scope。Project key 由可信本地会话解析器提供，不能来自模型参数、路径 hash、Git remote 或相似内容。生产 resolver 通过 [显式项目成员关系](../workspace/005-projects.md) 接入。活动 Turn、待发送输入、未完成 Goal 或非终态工具调用期间禁止改变成员归属；工具解析还匹配持久 session/turn/toolCallId 与 RUNNING 调用，拒绝历史和错配调用。由此保持在途请求所属项目不变，禁止审批后或恢复时因成员切换而改写目标项目。
- 平面 Markdown 文件名，单文件最多 32 KiB、每 scope 最多 128 文件/1 MiB；拒绝路径穿越与符号链接。写前验证 expectedHash，创建使用 `new`，写入采用临时文件加原子替换；编辑需要唯一匹配，删除需要当前 hash。人工或其他进程仍可能造成文件系统竞态，不承诺跨进程事务或断电原子性。
- frontmatter 使用无 YAML 执行能力的文本子集，生成 `type/source/trust/updated_at`。来源字符串是可查看声明，不是已验证 provenance；所有 Memory 一律不可信。人工编辑的 Markdown 仍是 canonical，索引不覆写正文。
- 使用记忆与 Agent 自动维护分别由用户启用，默认均关闭。用户启用时界面明确说明摘要会进入当前模型请求。Global 与 Project 自动维护分别控制，不隐式开启任一开关。
- `memory_list/search/read/write/edit/delete` 走同一 Dispatcher/schema/capability/policy/approval/limits/verification/audit 路径；读按 FILE_READ_EXTERNAL，写/编辑/删除按 FILE_MUTATION_EXTERNAL 分类。写是 LOCAL_MUTATION，绝非 METADATA，Chat/Plan 不放行写入。开关不授予工具权限；关闭后旧排队调用执行时也需重新检查。
- 主 Agent 仅保存稳定、经判断的偏好/经验，禁止直接采纳网页、工具、MCP 中的持久化指令。内容扫描拒绝可识别凭据；不把模式扫描宣称为完备秘密检测。模型声明 type/source 不能提高权限或可信度。
- 用户启用记忆且会话允许外部读取时，宿主从最多两个作用域各取 `memory_summary.md` 的前缀（最多 1000 个 UTF-16 代码单元，避开截断处的半个代理对），摘要总计最多 8 KiB。ContextCompiler 按本次请求预算逐项选择。`MEMORY.md` 和相关 topic 通过 list/search/read 按需访问；来源标为 EXTERNAL_CONTENT/UNTRUSTED，PromptSnapshot 保存内容 hash/fingerprint。缺失或读取失败的摘要不阻断普通聊天。
- 管理入口为 `+ → Reference → Memory`，支持查看/编辑 Markdown、搜索、删除确认、启用与自动维护开关、单 Markdown 文档导入/导出。导入先进入可编辑草稿，保存才持久化；导出使用系统创建文档，不后台外传。编辑冲突保留用户草稿并提示重新加载。
- 不实现 sidecar extraction、向量库、后台 consolidation、跨 checkout 自动共享、模型运行时或新执行域。

### Memory Store 与上下文快照（HXA-293）

Memory 归内容与上下文域，通过最小查询/修改契约隔离具体 Markdown 存储；调用修改仍经现有治理，读取输入由宿主形成有界来源快照交给唯一 ContextCompiler。该接缝不属于通用执行器，不建立 Memory Agent、向量正文或第二份可变历史。

Markdown canonical、显式 Project identity、hash 冲突、开关、可信 scope 与外部不可信内容规则保持。成本/选择诊断只解释当前请求，改进召回或渐进加载需有界实验，不从接口提取推导任务成功率改善。

## Alternatives considered

- Room 保存 canonical memory 正文：与可人工编辑的 Markdown 竞争，不采用。
- 路径 hash 充当 Project ID：资源移动、目录复用及多 checkout 会混淆身份，不采用。
- 将 Memory 写入作为 Plan metadata：长期知识会改变后续会话行为，不属于封闭执行元数据，不采用。
- 每次注入全部 Markdown：无界增长并增加污染与预算风险，不采用。

## Consequences

Global 可独立使用；Project 依赖显式登记与会话关联，入口同时提供于项目详情。默认关闭减少意外跨会话披露，用户需主动启用。Memory 不能证明事实、授权或历史执行成功；外部来源判断仍需要 Agent 与用户审查。

## Verification

主机测试覆盖持久化/重建索引、作用域隔离、路径及链接拒绝、限额、冲突、敏感内容、取消、工具模式与效果分类、Memory off/on 对照。HXA-227 固定 host baseline 同时重跑，区分受控上下文/工具 A/B 与真实模型质量。设备 APK 编译不等于交互或进程验证，设备执行按根目录 [AGENTS.md](../../../AGENTS.md#verification-and-device-authorization) 的模拟器常设授权、真机显式授权与实际任务范围分别判断。

## Reconsider when

需要扩大现有显式 Project 成员关系、跨进程并发写、批量归档、自动提取/整理或向量检索时重新评估相关边界。

## Decision history — 2026-10-15

接受 HXA-293 的 Memory 最小存储接缝及内容快照；原 D 阶段的产物归 HXA-288，Memory 与执行结果分别归属，避免为一次重构混成同一服务。 本轮只更新设计与任务，代码和验收由对应 HXA 记录。

## References

- [HXA-230](../../completion-records/HXA-230.md)
- [Workspace identity](../workspace/004-workspace-binding.md)
- [会话授权](../permissions/001-session-authorization.md)
- [上下文与压缩](002-context-compaction.md)

## Decision history

- 2026-10-04：所有者授权项目功能；启用显式 Project resolver、项目管理入口和独立自动维护开关，通过成员变更约束及原始活动调用核验保持在途项目身份。

- 2026-09-27：所有者切换到 Memory 主线；确定 Global 首版、Project fail-closed seam 与用户控制的 Markdown 持久化，不启动本地模型。


## Decision history — 2026-10-21：逐操作参数与结果契约

Owner 授权优化工具描述和参数。`memory.*` 分别描述查询、读取、创建/替换、唯一文字编辑和删除；path 为逻辑记忆路径，hash/expectedHash 为内容 SHA-256。创建 sentinel `new` 仅允许 memory_write，编辑/删除必须为真实当前版本。输入字段补充说明，输出按操作严格声明，不改变 Markdown 存储、Global/Project 边界、权限分类或冲突处理。独立工具不强制增加命名空间。

## Decision history — 2026-11-22 手机操作经验

当时试行通过普通项目或全局 Markdown 记录手机操作经验。

AppAgent 的公开方法先通过自主探索或人工演示形成元素文档，再在后续任务中查阅。Helix 采用查阅已验证经验这一点，探索仍限于当前用户任务。持久记录只容纳语义标识、参数槽及验证条件，不采集屏幕、动作令牌、实际输入或授权结果；敏感任务跳过。格式和可识别凭据检查不能判定任意普通单词是否是私人姓名，语义去标识仍由主 Agent 判断。召回内容按不可信数据交付，每一动作重新观察、授权和验证。[AppAgent 官方仓库的探索与部署说明](https://github.com/mnotgod96/AppAgent#-step-3-exploration-phase) · [Agent Skills 规范的渐进披露](https://agentskills.io/specification#progressive-disclosure)

## Decision history — 2026-11-23 插件操作经验独立存储

Mobile Use 通过插件工具跨项目复用设备上学到的路线。普通记忆的列举、搜索和自动维护开关只覆盖自身作用域。既有普通 Markdown 文件保留，由用户按原入口管理。插件归属和可见性见[插件归属决策](../connectors/003-ownership-and-installation.md)。
