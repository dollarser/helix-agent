# main 本轮收尾验收审计

## 后置事项

- 长稳专项在 API 29 浏览器和 API 36 应用上观察 24 小时，调查浏览器 JNI 弱引用及 Binder 是否持续累积。
- 物理设备、自然LMK/Doze、OEM热/后台限制、商店签名与发布验收：不在本轮完成条件。
- Claude/Grok直接订阅付费调用、并行HXA-125受保护服务/WorkBuddy真实来源样本与撤销验收：保持未核实，不以公共fixture、匿名调用或Copilot调用Claude代替。

当前只关闭本轮明确范围；未来动态模型目录、新协议、Git Workspace、子Agent生产启用等计划不因本轮验收自动实施。

创建 Goal 或扩展预算不自动执行。用户绑定条件、同一 Goal 来源、完整不可变产物与未决调用共同决定完成资格，见 [ADR-GOAL-001](../../adr/goal/001-lifecycle-and-completion.md)。

统一交互设计采用的外部资料见 [HXA-147 调研](hxa147-interaction-research.md)。
