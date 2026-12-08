# 架构文档入口

本目录说明跨模块**当前职责与结构边界**；长期取舍与授权看 [ADR](../adr/README.md)，实际交付状态看 [development/status.md](../development/status.md)。架构图或目标结构不等于功能已实现。

主入口：

- [overview.md](overview.md)：总体职责与调用路径。
- [渠道、构建与首次启动](overview.md#渠道构建与首次启动)：Standard 与 Pro 的包名、正式发布件和启动流程。
- [Agent 模式、Goal 与上下文](overview.md#agent-模式goal-与上下文)：Chat/Plan/Act/Goal 模式与执行入口。
- [本地执行域与恢复](overview.md#本地执行域与恢复)：本地执行域与进程边界。
- [terminal.md](terminal.md)：终端与后台 Job。
- [模型 Provider 与订阅通路](overview.md#模型-provider-与订阅通路)：Provider 协议、连接与订阅通路。
- [MCP、Skills、Connector 与 A2A](overview.md#mcpskillsconnector-与-a2a)：MCP、Skill、Connector、A2A 总体扩展边界。
- [connector-portability.md](connector-portability.md)：Connector 可移植性。
- [mobile-tool-orchestration.md](mobile-tool-orchestration.md)：移动端工具协调。
- [android-platform-capabilities.md](android-platform-capabilities.md)：Android 系统能力边界。
- [session-export.md](session-export.md)：会话导出结构。

目标设计与重构：

- [会话历史、运行日志与本地存储架构（目标设计）](session-history-and-logging.md)：会话生命周期、数据所有权、JSONL 事件、存储清理、切换与验收。

- [本机 Harness 总体蓝图与渐进路线](harness-refactor-plan.md#24-总体架构蓝图与渐进重构路线)：2026-11-06 一手实践与当前源码复核、目标目录/模块、[命名与归属优化](harness-refactor-plan.md#2441-命名与归属优化随职责迁移不做全仓美容式改名)、分阶段路线及修订机制；设计不等于实施授权。第 23 节 保留执行边界与已交付完整 Turn 宿主的设计衔接，旧 R/J 与 286～287 顺序不作为新待办，不重新执行已交付卡片。
- [Plugin Platform 专项设计](plugin-platform-plan.md)：保留包格式与 Mobile Use MVP 的详细设计输入；通用生命周期目标以 Harness 方案 第 17 节 为唯一正文，旧问题列表不是当前未实现清单。
- [功能与重构的推进原则](../development/feature-refactor-strategy.md)：选择顺序与停止条件，不重复上述技术契约。

追溯设计变化时查[架构与能力演进索引](../evidence/research-history/architecture-evolution-2026-10-14.md)：保留各轮动机、承接任务和验证边界；历史材料不冻结下一轮的目录、模块或接口。

同一长期规则不要同时在 architecture 与 ADR 维护两份完整正文：architecture 解释结构，ADR 保存决策，status/HXA 保存当前实施阶段。
