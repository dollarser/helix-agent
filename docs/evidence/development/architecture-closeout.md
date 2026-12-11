# 架构主线有界收尾

> 历史设计记录：以下范围与授权只描述原批次，不是当前执行指令；当前状态见 [实施状态](../../development/status.md)。

日期：2026-10-26。承接已交付 286／287／293-A 与有界实验，限过时计划校正、PRoot 展示职责和关联旧路径核查；不启动新增网页／MCP／跨会话能力，不推送或发布。

## 裁决与收益

- 总计划 第 23.2 节、23.7 仍将 Engine→Room、AppAgentRuntime→宽 ChatService 回调写成“当前缺口”，已更正为历史动机及现行 Core／Application／Infrastructure 落点。保留原决策原因和当时验收，不以文案修正重新声称所有平台验收通过。HXA-286／287／293／294 与 status 的主线已完成结论保持；295 B/C 是未实现新能力，289 已交付有界 glob／字面量 grep。旧测试数据兼容描述也按当前 AGENTS 收敛。
- 实际局部耦合：PRoot 模块直接返回 `R.string` 与已翻译错误文本。现在返回 `ProotInstallationStatus` 安装事实和明确的管理页打开成功／失败；Settings 与 Capability Center 共用 UI 本地化映射。安装事实不等于进程可用或执行许可；被动查询仍只调用原 supervisor.installation，不 cold-bind／安装／执行。维护仅由明确点击触发。
- 删除 `ProotEntryNote`、`openEnvironmentNote` 和 `installationStatusResource`，迁移全部当前消费者与两变体入口，不保留兼容壳。共享的状态文案由 UI 主资源持有，三套本地化原文未改；Standard 仍不暴露 Linux 入口，明确返回 NOT_AVAILABLE，不假装支持执行。未改包名、签名、数据库或内部版本。
- Dispatcher 的两种 internal 具体执行器是可信观察／等待资格、原 call ID 校验和容量生命周期的闭合实现，当前未发现真实故障或新消费者收益，不为“消灭类型判断”增加可自报角色接口。当时的截图名分支承担本地模型屏幕披露。当前工具图像处理和这项评估的结论见 [HXA-288 完成记录](../../completion-records/HXA-288.md)。当时保留的 FileHistoryPaths 投影已于 2026-11-27 移除；现行搜索根和历史回放见 [Workspace ADR](../../adr/workspace/001-session-paths.md)。
- AppAgentRuntime 仍有真实提交／取消适配及流结束后持久终态补读职责，ChatService 仍承担应用会话与展示协调；不是只为旧调用保留的空壳。Core 无 App／Android／Room 引用、旧 App Engine／启动取消桥／混合结算路径无当前实现，按本轮关联范围核查，不宣称全仓永久无废码。
