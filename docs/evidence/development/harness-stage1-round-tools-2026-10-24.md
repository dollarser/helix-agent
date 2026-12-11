# Harness 阶段 1 B：round 与工具展示边界

日期：2026-10-24；承接本地 `8297a4be`，本记录随本片源码提交，不推送、不变更 v0.0.7。完整 Turn 宿主尚未完成；C 仍需迁移 lifecycle/driver 及其平台依赖。

## 实施与权责

- `core/agent/turn/TurnRoundCoordinator` 唯一持有 BatchTurnRuntime，直接实现 AgentTurnJournal；没有同步 API 与 `asJournal()` 双轨。
- `TurnRoundStore` 是原子 round 命令，`RoomTurnRoundStore` 直接提交原事务；提交成功后才推进运行投影。Steer 与最终答复仍在同一父事务结算；取消时保留已记录工具结果，不再打开下个 ModelCall。摘要身份记录和正文脱敏保留。
- 删除原 App TurnCoordinator、RoomTurnJournal 和已无消费者的 terminal transaction callback。宿主仅保留材料化输入到中立值的转换，Core 不接 Room entity/事务 lambda。
- `ApplicationToolGateway`/`ToolSettlement` 拥有原 Dispatcher、审批及有序持久结算；`ChatToolPresentation` 唯一负责卡片、字符串、ledger 和时间线。展示事实不能授予权限或提交业务结果。
- 审批 claim/取消交接身份属于应用 PendingTurnApprovals，UI cache 只显示。已领取但 broker 尚未决定时仍保留可取消 owner；跨 Turn、重复与冲突拒绝有回归。Room 身份/状态和原 broker 校验不放宽。
- 失败正文、UNKNOWN、原调用位置/intent/duration、跨会话隔离和取消本地化均保留；迟到显示事件不覆盖已成功终态。投影失败不重执行或重复计费。
- 纯工具/安全/诊断 helper 按职责迁入 application/tools、application/security、application/diagnostics，旧路径不留转发。共享 CancelSignal/NoCancellation 真实移到 core:model；原工具 Framework、App、Runtime 与扩展直接引用同一契约，未引入新模块或依赖版本。

目录是职责结果：Core 管运行协调、Room adapter 管持久提交、应用 gateway 管调用治理、聊天 bridge 管显示。当前 App Engine/live driver 仍未中立化，不以本片作为完整分层验收。

本片修复了迁移暴露的文件级注解导入位置、测试类型/引用与旧 fixture 同步调用；未跳过或弱化用例以放行。R8/正式发行未运行，集中留给最终阶段稳定源码；Debug 不等于 Release 通过。未采纳知识库原型和原有指南改动不纳入本片。
