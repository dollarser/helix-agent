# Hilex 文档中心

首次安装请从[下载与选择渠道](../README.md#下载与选择渠道)开始。查功能现状请看[当前实施状态](development/status.md)。

| 要回答的问题 | 主入口 / 必要补充 |
| --- | --- |
| 现在做到哪里、还有什么开放条件？ | [当前实施状态](development/status.md)；当前任务仍由用户请求确定 |
| 接下来有哪些功能和重构工作？ | [分类任务索引](development/roadmap.md)：功能新增与架构重构分开，验证/缺陷和发行条件另列；不是当前执行授权 |
| 哪些建议还没有接受或启用？ | [候选需求与待裁决索引](development/candidate-decisions.md) |
| 先做功能还是重构、何时停止？ | [开发原则与推进策略](development/feature-refactor-strategy.md) |
| 所有者有哪些开发偏好、哪些经验可跨项目复用？ | [个人工程手册](development/engineering-playbook.md)；解释取舍与案例，不替代项目规则或当前任务 |
| 如何实施和交接？ | [实施指南](development/implementation-guide.md)、[开发控制面](development/README.md) |
| 如何减少开发阅读量？ | [CodeGraph 与按需导航](development/context-navigation.md)；已知任务直达相关章节/源码，不默认重读全仓 |
| 现有结构与目标结构有什么不同？ | [架构入口](architecture/README.md)、[当前总体架构](architecture/overview.md)、[Harness 重构方案](architecture/harness-refactor-plan.md) |
| 多轮重构和功能增加如何演进？ | [架构与能力演进索引](evidence/research-history/architecture-evolution-2026-10-14.md)；按阶段查原决定/任务，历史顺序不作为下次重构计划 |
| 为什么作出这个长期决定？ | [按主题组织的 ADR](adr/README.md) |
| 正式版有哪些变化，预览版如何过渡？ | [0.1.0 发行说明](product/releases/v0.1.0.md) · [历次更新](../CHANGELOG.zh-CN.md) |
| 产品能做什么、怎么使用？ | [首次使用](../README.md#第一个任务保存并核对一份待办清单)、[文档处理与知识引用](product/workspace.md#处理文档)、[按主题查找产品说明](product/README.md) |
| 如何验证、内测和准备发行？ | [开发环境](development/environment.md)、[公共验收](development/verification-matrix.md)、[Agent Eval](development/agent-eval.md)、[发行就绪条件](development/release-readiness.md) |
| 调研依据和竞品结论在哪里？ | [研究入口](research/README.md)、[竞品总览](product/competitive-landscape.md)、[外部参考](references/README.md) |
| 以前为什么这样设计？ | [历史研究](evidence/research-history/README.md) |

## 文档职责

- `local/`：统一忽略的本地历史文档，不属于共享文档或文档门禁范围；本地历史脚本放在 `scripts/local/`。
- `product/`：需求、用户体验、定位和竞品分析，见 [product/README.md](product/README.md)；研究结论不直接成为实现要求。
- `architecture/`：跨模块职责与当前契约，见 [architecture/README.md](architecture/README.md)；计划功能明确标注交付状态。
- `adr/`：按功能保存**当前有效长期决策**；已接受增量直接合入所属 Decision 正文，`Decision history` 只解释变更，不依赖读者叠加补丁，不保存版本化 ADR 链。
- `development/`：当前开发控制面，见 [development/README.md](development/README.md)；`status.md` 汇总当前实施事实与开放条件，不替会话选择任务；`roadmap.md` 是 HXA 索引，`tasks/HXA-NNN.md` 只保存未完成的代码/产品开发工作规格；纯文档整理/Research 综合不单独创建 HXA。
- `evidence/` 收录外部材料、设计依据与专题研究。
- `research/`：`modules/` 保存综合判断，`topics/` 保存有日期/范围的专项输入；已被承接的旧设计归历史证据。见 [research/README.md](research/README.md)，研究结论不是任务授权。`references/` 只保存外部来源与机制参考，产品使用说明归 `product/`。
- `bug-fixes/`、`postmortems/`：只保存值得跨任务长期复用的缺陷机制/事故；普通当轮修复归 HXA 记录，不默认一 bug 一文件。
- 根目录 [reviews/](../reviews/README.md)：只保存**时间点项目审查报告**；实施计划、模型交接、Wave playbook 完成后必须把有效内容迁入 ADR/HXA/evidence 并删除。

当前实施事实见 status，工作范围见当前请求或 HXA，长期决定见功能 ADR。编码须遵守根目录 [AGENTS.md](../AGENTS.md)。

一次性交接结束后，把仍有效的产品决定或开放工作更新到对应 ADR 或任务，再移除交接文件并更新引用。

## 命名与整理规则

长期维护页使用稳定主题名。固定时点评审和研究保留日期。ADR/HXA 保留既有编号。

整理旧文档时，保留有效的设计依据、来源与可复用的缺陷机制。重复正文合并到所属主题，旧版措辞可从 Git 查阅。

移动文件同步修复入链、出链和文档内仓库路径，不保留只写“请跳转”的空壳。大专题有独立目的时保留分文件导航，不合成一个巨型报告。

源码说明实际行为，ADR 说明接受的契约，两者不一致须记录差异，不能用其中一个静默覆盖另一个。较新的研究或外部资料不自动授予实现权限。
