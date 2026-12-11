# 现有契约与候选状态收敛

日期：2026-09-29。所有者要求依据外部审查收敛文档和代码，并明确“先收敛现有实现与文档，R1 保留为下一实施任务”。本次不接受或启用 J1/J2、完整 Project Memory、生产子 Agent、文档/视频解析或 Mobile Use 截图。

## 来源与所有权

基于 main `4a1443df` 加捕获时主目录 108 个未提交路径的稳定快照，在独立 `codex/contract-convergence` 工作树验证。继承内容包含会话输入和 HXA-225 视觉接线；不归入本轮交付，也不覆盖主目录。之前 `codex/provider-settings` 的手机 UI 修复仍独立保留，没有借本次任务自动合并。继承 patch、路径哈希及文件副本仅保存在忽略的 `build/contract-convergence/`，不提交用户数据或本机配置。

本轮代码仅修改 `ToolDescriptor.kt`、`ToolOrigin.kt` 及 `ContractHashGateTest.kt`；Dispatcher、权限解析、effect、Memory resolver、工具注册 owner 均未因本轮新增改动。

## 文档事实

- 新增[候选需求与待裁决索引](../../development/candidate-decisions.md)，由 status/roadmap/文档入口导航；只记状态、来源、实现边界与进入条件，不复制第二份实施计划。
- 35 份 ADR 中工具规范仍 proposed；其 contractHash 实现已存在不是“从零待开发”。本次没有将 proposed 自动改 accepted；R1 仍是已授权开放的 HXA-231。
- Global Memory / Project seam、只读委托 Spike、完整生产接线分开；OAuth/订阅/发行留在原开放任务。十项 FUT 留在产品需求，不制造 HXA。
- 修正 Workspace 尚未接受、本地模型尚未立项等过时的当前态叙述；历史研究和完成记录不改写成当前验收结果。
- 审查材料中无法解析的历史引用只登记为待核实线索，不将竞品能力或模糊产品建议变成 Helix 已接受承诺。

## 可复现代码缺陷与修复

旧 `origin.canonicalOf()` 以冒号拼接字段。MCP 的 `(server, x:y)` 和 `(server:x, y)`，A2A 的 `(agent, x:y)` 和 `(agent:x, y)` 可产生相同来源串；在其余 descriptor 字段相同的受控构造下，旧 contractHash 与审批绑定哈希也相同。这证明规范编码缺陷，不声称已构造远端生产越权利用。

新编码让旧精确批准失效，需要重新确认。没有更换现有来源启停键，以免丢失已禁用设置；来源键的完整结构化身份迁移、双注册表消除和请求 BindingRef 仍属 R1，不用本修复冒充整个绑定重构完成。
