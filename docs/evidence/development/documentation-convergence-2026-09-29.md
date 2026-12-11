# 2026-09-29 文档命名、归档与导航收敛

## 范围与基线

用户要求梳理项目文档的改名、过时内容、汇总机会并实际优化。本次为文档整理，不新增 HXA、不接受候选功能、不修改生产代码或任务顺序，不执行设备/模型、commit/push。

开始时主目录 `main` / `742d93b635fbbefa2263da4234b8c7b8f79f7a6c` 加并行工作树；先建立独立文档快照再移动。结构扫描覆盖 `docs/` 630 份 Markdown，含 126 份缺陷记录、206 份完成记录、173 份证据材料；未发现字节完全相同的重复文件。内容审查聚焦当前入口、目标方案、日期化研究、参考材料和互相矛盾的状态，不声称逐字重新审核全部历史或所有竞品外部事实。

## 改名与归类（14 项）

路径均相对仓库；旧路径用于这份变更账目和 Git 溯源，不保留跳转空壳。

| 原路径 | 新路径 | 理由 |
| --- | --- | --- |
| `docs/architecture/agent-capability-refactor-plan-2026-09-28.md` | `docs/architecture/harness-refactor-plan.md` | 持续维护的唯一 Harness 方案，日期留正文 |
| `docs/architecture/plugin-platform-refactor-2026-09-28.md` | `docs/architecture/plugin-platform-plan.md` | 专项设计用稳定名称，通用契约归总方案 |
| `docs/development/remaining-work-plan-2026-09-28.md` | `docs/development/release-readiness.md` | 实际职责是非重构收口/内测/发行条件，避免与 status/策略竞争 |
| `docs/development/public-benchmark-full-run-plan-2026-09-29.md` | `docs/evidence/development/verification-plans/public-benchmark-full-run-plan-2026-09-29.md` | 原始运行计划不是当前排期或最终成绩 |
| `docs/references/goal-feature-guide.md` | `docs/references/deepseek-harness-goal.md` | 明示是 DSH 参考，不误读为 Helix 功能指南 |
| `docs/references/agent-image-reading.md` | `docs/product/image-reading.md` | Helix 用户使用/能力说明归 product |
| `docs/references/helix-linux-command-integration.md` | `docs/evidence/research-history/helix-linux-command-integration.md` | 旧部署/权限论断不再适用；不补造原日期 |
| `docs/references/background-task-completion-notify-mechanism.md` | `docs/evidence/research-history/background-task-completion-2026-09-10.md` | 原日期明确；混合开发宿主和旧产品阶段，不当现行接口 |
| `docs/research/agent-memory-and-activity-presentation-2026-09-26.md` | `docs/evidence/research-history/agent-memory-and-activity-presentation-2026-09-26.md` | 229/230 已承接；保留 Project 未启用边界 |
| `docs/research/conversation-first-session-workbench-2026-09-26.md` | `docs/evidence/research-history/conversation-first-session-workbench-2026-09-26.md` | 228 已交付，不重开原 UI 计划 |
| `docs/research/workspace-competitive-contracts-2026-09-27.md` | `docs/evidence/research-history/workspace-competitive-contracts-2026-09-27.md` | Workspace 已接受/交付，保留原竞争比较 |
| `docs/research/helix-agent-capability-architecture-convergence-2026-09-28.md` | `docs/evidence/research-history/helix-agent-capability-architecture-convergence-2026-09-28.md` | 早期横向路线由详细方案/策略承接 |
| `docs/research/agent-plugin-ecosystem-and-mobile-use-2026-09-28.md` | `docs/research/topics/plugin-ecosystem-and-mobile-use-2026-09-28.md` | 继续使用的专题比较，保留原研究窗口 |
| `docs/research/async-jobs-wait-and-background-execution-competitive-study-2026-09-28.md` | `docs/research/topics/async-jobs-and-background-execution-2026-09-28.md` | 专题与当前技术契约分开 |

## 已汇总与纠正的内容

| 问题 | 处理 | 依据 |
| --- | --- | --- |
| 文档中心同一引擎研究出现多个同义入口 | 按用户问题汇总主入口；README 固定文档职责/命名/归档规则 | 原各目录职责与现有 AGENTS |
| status 堆积旧表数、旧设备测试数和“本轮未提交” | 已交付历史汇为领域表，保留完成索引与当前例外；Next task 不再复制 P0～P7 全过程 | [完成索引](../../completion-records/index.md)、[最终收口](final-closeout-2026-09-29.md) |
| HXA-225 初次 host 范围与后来真实模型结果混读 | 明确先后与证据边界；不把 1/1 工具看图扩大为所有视觉已验 | [HXA-225](../../completion-records/HXA-225.md)、最终收口 |
| overview 仍画 ChatService 持有 live driver | 对齐有效 ADR：TurnEngine 已有 live driver；headless Core 的后续目标仍未冒充实现 | [Agent ADR](../../adr/agent/001-turn-coordination.md) |
| 终端页仍暗示独立终端/199 尚未交付 | 当前已有功能与剩余 OEM/资源验证分开 | [HXA-196](../../completion-records/HXA-196.md)～[199](../../completion-records/HXA-199.md) |
| 旧 Linux 参考中的 companion APK/UID、QuickJS、风险等级 | 原文归档，不用旧描述覆盖运行时；有效的手动/工具入口区别汇入当前执行域 | [Runtime ADR](../../adr/runtime/001-execution-domains.md) |
| 研究页仍将 Workspace/本地模型/视觉/UI 写为待开发 | 更新承接说明，保留旧详细比较而非删除全文 | HXA-210/222/225/228/229 与候选索引 |
| 输入“必须持久化”容易误含未发送草稿 | 区分 accepted input/receipt 与每会话临时输入缓存 | [输入缓存修复](../../bug-fixes/2026-09-29-conversation-input-cache.md) |
| 执行指南泛化允许自动本地提交 | 对齐根 AGENTS：当前任务明确授权才提交 | 根 [AGENTS.md](../../../AGENTS.md) |
| Benchmark 日期计划混入 current 目录 | 原计划归档，可复用计分/分母/比较规则汇入 Agent Eval | [原计划](verification-plans/public-benchmark-full-run-plan-2026-09-29.md)、[Agent Eval](../../development/agent-eval.md) |
| DSH 参考自称本文件永不进入 Git | 明确该说法仅属原笔记存放环境，当前副本实际在 Helix docs | 原文及[重命名参考](../../references/deepseek-harness-goal.md) |
| 能力研究有重复标题及未经实测的绝对化例子 | 删除重复标题，保留研究 framing 并标明例子不构成测量 | 原模块 07，与本次无外部复验的范围一致 |
| 三处旧章节链接失效 | 完成记录模板改指实施指南；Termux 与开源参考改指当前有效正文 | 全量相对锚点复查 |
| 竞品替代页仍称 Helix 使用独立 UID companion | 标明原比较时间，Helix 状态部分对齐当前 Runtime/Provider ADR | 只修 Helix 的过时描述，不新增竞品核验 |

统一正文而非合并所有文件：Harness 目标方案保留完整卡片与契约；开发策略保留顺序/停止原则；实施指南保留执行流程；release-readiness 保留发行依赖；专题保留独有研究。它们各有目的，不能合成一份同时承担现状、契约、历史和排期的巨型计划。

## 不做机械清理的内容

不重编 ADR/HXA，不接受 proposed，不删除历史失败，不把原先未请求的设备验证改成通过。完整完成记录、缺陷记录、历史报告和来源保留。大文件如环境指南、产品需求与 Harness 方案先改善导航/身份，不仅因行数长就拆分或删除。

历史正文只修链接并增加页首适用说明；引用文字、旧实验数字和 original status 保留原时间含义。部分长期文档仍含旧基准实例，本轮不逐段重新证明所有技术论断；以后按相关领域任务核验，不把本次整理称为全仓语义零错误。

一次性脚本为 `scripts/debug/2026-09-29/rebase-document-links.py`；原文备份/哈希、移动映射和修复清单用于核对本次移动。快照用于本次校验，不成为第二套版本管理或用户数据备份。

机械迁移覆盖文档和根入口；另有一个历史 debug 脚本仅修正生成 Markdown 时使用的 Goal 链接，没有执行该旧脚本。主 Harness 方案的技术内容、开发原则和 HXA-231 范围只修路径引用，没有借此扩大接受范围。

## 2026-09-30 内容、时效与按需阅读收敛

本节是后续独立的文档整理记录，不覆盖上文 2026-09-29 的统计和结果。用户要求“总体优化文档”；本轮以 `main/b51687e0635dc33713ff86e52c49044049575668` 加已有工作树为起点，先快照全部文档和 AGENTS，再按当前 status、有效 ADR、完成记录及原方案核对。范围扫描覆盖根目录与 docs 的 653 份 Markdown，其中 docs 650 份；不是逐字重新审查全部历史和竞品。

### 实际改动

| 范围 | 处理与来源 |
| --- | --- |
| 当前状态 | status 的已完成流水账改为领域基线，开放任务、Next task、Blocked 和限制保留；移除需靠历史时点解释的提交/测试句，详细证据保留原路径 |
| 过期声明 | 按 ADR-TOOLS-001 与 HXA-231 完成记录修正主方案的 proposed/待批、candidate/roadmap 的仅主机范围和重复 R1 待办；不授予新实现范围 |
| Goal ADR | 只合并已接受的 HXA-232 增量：局部额度与总额度分别处理，无进展收尾回到状态正文，自动只读核查不等于解除 UNKNOWN；预算数值、四次模型/八轮核查、FAILED 收尾及原用户/平台边界不变 |
| 主重构方案 | 保留 22 章、职责准则、结果反馈、Core/Job/Context/Plugin 契约与 26 组测试；R1-1～R1-3 退出待执行清单，保留完成入口；通用交接/验证改引用实施指南 |
| Plugin 专项 | 保留 manifest 示例、host-known native、Mobile Use、工具接口演进理由与专项回归；通用安装/更新/选择规则只引用 Harness 第 17 节；删除平行 P0/P1/P2 排期和第二种 canonical 哈希描述 |
| 开发策略/实施 | 保留十项原则、六类样本、五项停止条件、候选接入取舍；去掉重复依赖表/交接模板与旧“R1 下一步”。明确 CodeGraph/按需读取及文档任务不默认构建 APK |
| 归档 | 两份已承接研究移动到 evidence/research-history，修复入链/出链并添加时效说明；HXA-232 不因此关闭，原发现和备选方案正文保留 |
| 索引 | docs/README、research/README、research-history/README 对齐单一正文和新位置；不新增平行计划、Markdown 文件或文档管理系统 |

移动映射：

- `docs/research/harness-human-intervention-audit-2026-09-29.md` → `docs/evidence/research-history/harness-human-intervention-audit-2026-09-29.md`
- `docs/research/quickjs-access-and-autonomous-recovery-2026-09-29.md` → `docs/evidence/research-history/quickjs-access-and-autonomous-recovery-2026-09-29.md`

一次性只读核验：`scripts/debug/2026-09-30/verify-document-convergence-509ac5c9.py`。仅输出同目录 `verification.json`，不接入常驻门禁，不是替代 CodeGraph 的工具。

文档门禁需要保留实施指南中的必需入口。

## 2026-10-10 旧版报告按主题承接

Owner明确要求必要内容汇总为文档，不需要的旧报告删除。本轮将9份2026-09-10～10-01客户端/Provider/旧发布报告承接为[客户端交互验证经验](historical-client-ui-validation.md)与[Provider及发布验证经验](historical-provider-and-release-validation.md)。保留阶段性失败、修订顺序、真实服务/合成夹具、host/device区分与未通过边界；重复安装流水账、机器路径、临时分工、旧下一步和失效预算参数表退出维护。既有历史数字仅解释当时执行，不能作为本轮设备通过。

原文Git来源为`028a625212841d2aa8fb7e3cd4ba16ef3c307c6d`，按下表完整路径恢复，无重定向占位或第二份正文备份；SHA用于核对原文身份。

| 删除的旧报告（docs/evidence/development下） | SHA-256 | 承接章节 |
| --- | --- | --- |
| `navigation-model-entry-2026-10-01.md` | `0daac99dd7b57084c9543fdff0da76c60b57caeff448ba14f3dca1dca2c4a4c3` | [主题摘要](historical-client-ui-validation.md#会话模型与导航) |
| `subscription-model-settings-2026-09-30.md` | `4ed15c251e7f5e4e95aed44bc85134da520751fd727919ceeceb4668a9a29b7b` | [主题摘要](historical-client-ui-validation.md#会话模型与导航) |
| `tool-details-collapse-2026-10-01.md` | `c7847aa9789c4ddc39b00faf176bcc21499bf2927841f93868fb7179ec8c6c49` | [主题摘要](historical-client-ui-validation.md#工具详情与审批) |
| `terminal-menu-entry-2026-10-01.md` | `d89f3bb10f9f910d2ba5f976bebcdc7c4dd66cd6a0a4a207986a3ed0a022be9e` | [主题摘要](historical-client-ui-validation.md#终端发现与准备) |
| `goal-conversation-entry-2026-09-10.md` | `2ffc875bc0ebe89176b201a4ddc0a9130bf9192d9a9240204fb4e234e63c9593` | [主题摘要](historical-client-ui-validation.md#goal输入与过期预算说明) |
| `account-connection-and-settings-layout-2026-09-10.md` | `ff3ef7ea50e5489030f7742950981a1e1be533d41386348bcd69d5a563951555` | [主题摘要](historical-provider-and-release-validation.md#账号连接与dns) |
| `dns-and-turn-defaults-2026-09-10.md` | `f187114050ad4d5342e4b87ee6d55bfca0b103f58033d8f876b1f52e99dbc628` | [主题摘要](historical-provider-and-release-validation.md#账号连接与dns) |
| `session-context-ask-user-2026-10-01.md` | `6201fb4c92c5fcc9a58e671d4aa4d4c17986ec4afa03eaec3a6ea99b151b2b91` | [主题摘要](historical-provider-and-release-validation.md#压缩用量与签名回放) |
| `v0.0.4-release-2026-10-01.md` | `a9ba6d347b6cd08947e5e4b48a9e72ce0858ff12bc7845438995da81e380bdbd` | [主题摘要](historical-provider-and-release-validation.md#v004发布与回放依赖) |

当前v0.0.5正式发布报告、DSH现行契约及较新验收、HXA专属身份/故障证据和未关闭偶发问题继续保留，未按旧日期删除ADR/HXA或有效测试。现行引用已改到具体主题章节。

## 2026-10-14 架构演进与下一轮重构入口

Owner 要求梳理多轮架构重构与能力增加的脉络，同时避免旧方案干扰下一轮。基线 `main/14824251` 加既有未提交文档/脚本，只增量编辑本次文档范围。

- 新增[架构与能力演进索引](../research-history/architecture-evolution-2026-10-14.md)：按原记录串联 14 个阶段，说明变更动机、HXA/ADR 来源及验证边界；不建立第二份状态或待办，不复制旧 ADR 全文。
- 文档中心、架构入口、ADR 入口和历史研究入口接入该索引。Harness 页首与 第 2 节、第 18 节 明确历史基线和原迁移卡用途，新提案继续在原 第 23 节，不迁移文件或重编任务身份。
- 校正 Plugin 专项与 ADR 索引的“尚未实施”，候选页的锁屏撤权、PDF-only/未选格式和插件进度，以及 roadmap 中的旧 schema/冻结表述与已完成批次命令。依据当前 status、权限/Runtime/Workspace ADR 及原任务，未改变其验收结论。
- Mobile Use 09-29 专题只追加后续承接导航，原研究正文与原时效说明保留，避免历史许可/截图判断被用来恢复旧行为。
- 现行 status、主题 ADR 正文、HXA 范围和实施顺序不变；旧完成记录、失败证据、历史研究正文与所有既有工作保留。此次没有生产代码、数据操作或功能验收。

复核 Harness 第 23 节时逐字比较整理前后的正文，再核对新增章节链接。

## 2026-11-08 当前入口、历史记录与任务分类

按 Owner 要求审查过时内容、重复文档与后续工作分类。本轮只整理文档，不创建新的 HXA、实时排期或架构决策；保留工作区其他未提交代码与测试改动。

- 将原待办目录中的 44 份有界完成任务移至 completion-records，保留原正文、失败、未请求及未覆盖范围，补齐决策摘要并修复入链；剩余 27 份继续开放。Project Memory 原生命周期的后续 UI/Memory/进程恢复证据补足了早期缺口，自动写入、摘要保真率和普遍模型质量没有因此通过。
- [任务索引](../../development/roadmap.md)区分功能新增 4 项、架构重构 1 项、缺陷与验证 14 项、发行/外部条件 8 项；已有文件搜索归验证，不重新开发。297 个 HXA 身份均保留，其中 270 个归既定完成范围。未接受候选仍留候选页，不混成执行队列。
- 六份架构/客户端/实验/发布历史收尾移入本目录，入口见[开发证据库](README.md)；v0.0.6 发布顺序研究移入 research-history，明确旧数据保留、版本递增和先发布建议不再有效。没有空重定向页。
- 10-01 emulator-sweep 接收分流页合并到[10-02 复核记录](hxa241-emulator-sweep-reconciliation-2026-10-02.md)后删除；保留原报告、唯一分流原则与失败证据。删除重复历史排期/索引文字，不按日期删除仍有效的契约或验收记录。
- status 收敛为当前能力与开放边界；候选页移除已交付工作“尚未实施”等错误状态；Harness 第 24 节作为当前蓝图入口，前文标明历史身份。产品入口按已有 v0.0.10 文档路由，不新增远端发布验证结论。
- 工作树已有 conversation/Room 源码目录迁移：本轮只修复失效源码链接并注明未提交/未验收边界，不覆盖代码，不将目录存在当架构完成。

<a id="history-documentation-governance-2026-09-25"></a>

## 2026-09-25 文档与 Agent 指令治理记录

性质：文档治理 evidence，不是 HXA，不代表产品功能交付。以下治理措施记录 2026-09-25 时点；设备权限以当前 [AGENTS](../../../AGENTS.md#verification-and-device-authorization) 为准，status 仅提供事实，不替当轮用户选择任务。

### 本轮整理

2026-09-25 对文档体系和 Agent 指令做了集中收敛：

- ADR 改为功能级 living decision：同一功能更新原 ADR，并用 `Decision history` 记录重要变化；不再为每次重构创建 superseding ADR 文件。
- `docs/development/status.md` 成为唯一 current-state/next-work 入口；roadmap 只做 HXA 索引/长期排序；过期 `next-work-plan` 删除。
- `reviews/` 只保留时间点审查；Wave/playbook/按模型 handoff 的有效内容进入 ADR/HXA/evidence 后删除。
- 历史验证计划、早期文档审查、旧 handoff 迁入 evidence；research 与竞品材料按当前/历史分层。
- `AGENTS.md` 收敛为 Authority、Architecture invariants、Task discipline、Verification/device authorization、Repository/security hygiene 五类长期规则，删除已完成 HXA 编号耦合和重复权限说明。
- 设备验证规则明确为：GitHub CI host-only；AI 代理仅在项目所有者对**当前任务**明确要求时运行本地模拟器/真机。状态语义固定为 `not requested` / `pending` / `passed` / `failed`。
- Bug Fix 不再默认“一 bug 一文件”；普通当轮修复进入当前开发任务、测试和完成证据，只有跨任务长期根因/不变量保留独立 Bug Fix。

### HXA 口径修正

项目所有者后续明确：**HXA 主要是代码/产品开发记录，偏实现、修复、验证、迁移和发布，不为纯文档整理、文档重构或 Research 整合单独创建 HXA。**

因此此前临时建立的文档类 HXA-221～HXA-224 已从 HXA ledger 移除，编号保留为空洞、不复用；其有价值内容分别保存在本 evidence 和 `docs/research/README.md`。

以后：

- 代码/产品功能开发、迁移、修复、发布/验收任务：可以有 HXA；
- 与代码 HXA 同步的 ADR/文档更新：属于该 HXA；
- 单纯文档清理、索引重构、Research 综合：直接修改文档并按需要留 evidence，不创建 HXA。
