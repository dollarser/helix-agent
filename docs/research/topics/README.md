# 专题研究输入

本目录保存仍被目标设计引用的专项研究。日期是来源核验窗口，不是当前实现状态；专题中的接口草案和阶段顺序不独立维护为生产契约。

2026-10-11 AgentLoop/Core/UI/Turn/权限/工具的系统分层分析已补入[现有执行引擎综合研究 第 9 节](../modules/01-architecture-and-execution-engine.md#9-2026-10-11-分层复核与优化承接)，不另建重复专题。HXA-274/277 的增量、已交付任务去重及宿主提取条件见该节，历史交付以 [status](../../development/status.md#查阅方式)为准。

| 专题 | 保留内容 | 设计与实施承接 |
| --- | --- | --- |
| [Android UI 操作工具设计提案（2026-12-13）](mobile-use-ui-tool-contract-2026-12-13.md) | 16 个 UI 工具的输入、输出与失败恢复，坐标、选择器和可选节点引用，焦点输入、坐标滑动、节点翻页及按条件滚动的竞品依据 | [会话授权 ADR](../../adr/permissions/001-session-authorization.md)；供模型工具接口设计评审 |
| [工具回执与 Turn 状态逐项分析（2026-12-10）](tool-result-and-turn-states-2026-12-10.md) | 每项状态的使用条件、可证明的事实和设计评价 | [Turn 协调](../../adr/agent/001-turn-coordination.md)；动作效果、批次结算与停轮条件复审 |
| [Agent 何时停轮（2026-12-10）](agent-turn-stop-behavior-2026-12-10.md) | 工具效果未知、失败回填、循环保护、模型流及进程恢复的逐项竞品核验 | [Turn 协调](../../adr/agent/001-turn-coordination.md)；复审输入与验收建议 |
| [工具参数从注册到模型请求（2026-12-09）](tool-schema-projection-2026-12-09.md) | [逐工具输入对照](tool-schema-projection-2026-12-09.md#逐工具对照)、HTML 转 PDF 四项关键词、原生插件和 MCP 从注册到 Provider 编码的链路 | [ADR-TOOLS-001 已批准契约](../../adr/tools/001-descriptor-contract.md#schema-proposal) |
| [Agent 设计细节与竞品对照（2026-11-25）](agent-design-practice-2026-11-25.md) | 将验收条件追溯到实际接口，复核常用交互与失败路径 | 指向现行契约和源码，记录建议及验证方法 |
| [用自然语言设置 Helix（2026-11-22）](agent-assisted-settings-2026-11-22.md) | Codex、Gemini CLI 配置范围，Shizuku 官方流程与第三方 MCP 边界 | 会话设置工具、授权管理导航及应用偏好扩展建议 |
| [插件提示与管理体验（2026-10-16）](plugin-guidance-and-management-2026-10-16.md) | 工具/必要指导/Skill/参考资料加载，竞品取舍，统一管理入口 | [HXA-298](../../completion-records/HXA-298.md)；当前实现与验证独立记账，保留插件及授权边界 |
| [数据库与会话存储审查（2026-10-16）](session-storage-review-2026-10-16.md) | 53 张表职责、正文/执行/上下文边界，Codex/Claude Code/OpenCode/OpenHands 对照；搜索及 GC 查询证据 | 会话查询改进候选、HXA-287/288/294 设计输入；只读审查，不改变当前实施顺序 |
| [会话管理：竞品核对、首版与重构承接（2026-10-16）](session-management-2026-10-16.md) | Codex/Claude Code/OpenHands，现有 UI 与模型工具的差距；历史/引用、授权与投递回执 | [HXA-295](../../completion-records/HXA-295.md)、[Harness 第 23.10 节](../../architecture/harness-refactor-plan.md#2310-会话管理与受控任务投递)；首版与后续跨会话扩展分别验收 |
| [内置工具与插件：桌面及移动端 Agent 对照（2026-10-15）](tool-and-plugin-competitive-review-2026-10-15.md) | 工具名与能力差距、发现／前置依赖、插件边界；第 6.2 节 逐项区分随包插件、基础 Skill 与市场工作流 | [工具与扩展综合研究 第 2 节](../modules/04-tools-browser-and-extensions.md#2-tool-exposure)；研究建议不替代当前任务与 ADR |
| [helix-docs 官方帮助查询设计与实现记录（2026-10-14）](helix-docs-design-2026-10-14.md) | Skill/工具复用设计、版本/来源契约、随包英文帮助章节及未覆盖边界 | [工具与扩展综合研究 第 4 节](../modules/04-tools-browser-and-extensions.md#4-extensionmcp--skill--connector--a2a)；窄实现已落在内置 Skills，不扩展 documents 插件 |
| [上下文优化建议复核与设计补充（2026-10-14）](context-optimization-2026-10-14.md) | 引用／压缩一致性缺口及 JVM 探针、预算协调、Memory／事实／视觉选择、诊断和验收边界 | [上下文综合研究 第 5 节](../modules/02-context-input-and-session.md#5-compaction--memory)、[Harness 第 23 节](../../architecture/harness-refactor-plan.md#23-2026-10-14-执行边界重构提案)；设计输入，不独立调整当前任务或宣称生产已修复 |
| [Computer Use 调用链与 Helix 开发参考（2026-10-12）](computer-use-call-path-2026-10-12.md) | 本机插件包、`cua_repl` MCP/JS 入口、Sky API、桌面服务、direct MCP 路径和 Mobile Use 工具粒度对照 | 固定本机版本的架构快照；设计取舍见下方两份插件专题，不独立授权实现 |
| [Agent 插件架构调研（2026-10-11）](agent-plugin-architecture-research-2026-10-11.md) | 八类 Codex 插件及 Codex 公开核心、Claude Code、Gemini CLI、OpenCode、DSH 与 Helix 对照；Computer Use 的 MCP 接入、原生与 MCP 混合路径、权限与证据边界 | [Helix 优化方案](helix-plugin-architecture-optimization-2026-10-11.md)；事实输入，不独立授权实现 |
| [Helix 插件架构优化方案（2026-10-11）](helix-plugin-architecture-optimization-2026-10-11.md) | Helix 差距、Skill 激活/调用规则、配置生效、兼容诊断、Browser 归属、共享资源；原生/IPC/CLI/MCP 选择、导入与导出边界及验收条件 | [Plugin 专项](../../architecture/plugin-platform-plan.md)、[Harness 方案](../../architecture/harness-refactor-plan.md)；HXA-272～279 已登记，范围映射见方案 第 7 节，当前交付由 status 索引，实施由 Owner 当前任务决定；F/G 保留进入条件 |
| [架构及测试维护审查（2026-10-10）](architecture-and-test-maintenance-audit-2026-10-10.md) | 全系统模块/文件边界、应用层职责、测试入口与历史材料留存；桌面和移动参考 | [开发原则](../../development/feature-refactor-strategy.md)、[留存规则](../../development/README.md#git-跟踪与留存)；分切片建议，不独立授权新重构 |
| [Mobile Use：PackageInstaller 可见性、视觉回退与特权后端（2026-10-04）](mobile-use-packageinstaller-visibility-vision-and-privileged-backends-2026-10-04.md) | API 36 PackageInstaller Install 节点缺失、Accessibility/direct query/UiAutomation/vision/root 实测、历史状态污染说明与当时交接 | [平台能力 第 5 节](../../architecture/android-platform-capabilities.md#5-accessibility-自动化)、[Mobile Use 设备可靠性](mobile-use-device-readiness-and-reliability-2026-09-29.md)；后续实现与有限验收以 [status](../../development/status.md) 为准，不将研究当时待办恢复为当前缺口 |
| [Mobile Use 设备就绪与可靠性（2026-09-29）](mobile-use-device-readiness-and-reliability-2026-09-29.md) | 钉钉场景、熄屏/安全锁定/后台区别、源码风险、接续建议与验证矩阵；[主要竞品 Mika 的固定源码、自动化与 sandbox 对照](mobile-use-device-readiness-and-reliability-2026-09-29.md#mika-automation-review-2026-11-01) | [平台能力 第 5 节](../../architecture/android-platform-capabilities.md#5-accessibility-自动化)、[Plugin 专项](../../architecture/plugin-platform-plan.md)；[HXA-244](../../completion-records/HXA-244.md)已交付会话持久授权与应用选择，插件悬浮交互见 [HXA-245](../../completion-records/HXA-245.md) |
| [工具曝光、发现与扩展组织（2026-09-29）](tool-exposure-and-discovery-2026-09-29.md) | 数量口径、竞品机制、当前源码与历史评测、六个改进点及实验矩阵 | [工具综合研究 第 2 节](../modules/04-tools-browser-and-extensions.md#2-tool-exposure)、[Harness 第 15 至 17 节](../../architecture/harness-refactor-plan.md)；已采用小而完整的默认工具组、按需发现及 schema 字节预算；观察提示对照未证明稳定收益 |
| [插件生态与 Mobile Use（2026-09-28）](plugin-ecosystem-and-mobile-use-2026-09-28.md) | portable package、Skill/MCP/native 区别、移动执行接入和竞品比较 | [Plugin 专项](../../architecture/plugin-platform-plan.md)、[Harness 第 17 节](../../architecture/harness-refactor-plan.md) |
| [异步 Job 与前后台执行（2026-09-28）](async-jobs-and-background-execution-2026-09-28.md) | launch/join、不同后台对象、等待与 promotion 的竞品输入 | [当前终端](../../architecture/terminal.md)、[Harness 第 8 节](../../architecture/harness-refactor-plan.md) |

通用结论在[综合模块](../modules/README.md)中索引，已被接受或替代的日期化设计在[历史研究](../../evidence/research-history/README.md)中保存。候选能力与实现边界看[候选索引](../../development/candidate-decisions.md)和[状态](../../development/status.md)。
