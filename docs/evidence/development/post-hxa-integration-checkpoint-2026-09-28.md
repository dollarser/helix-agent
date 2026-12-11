# Post-HXA Integration Checkpoint（2026-09-28）

## 起点与归属

- 起点 HEAD：`c70c44403ff7f78e5347833159723f6d03f585a0`（`feat(workspace): complete HXA-210 and HXA-227 host eval baseline`）。

- 变更横跨 App chat/provider/UI、Room v1、Provider API、Memory、local model native/runtime、device/eval runner 与文档。`ChatService`、Session/Provider/storage 等共享文件同时承载 Workspace recovery、Memory 和 Local Model 集成，因此不为漂亮历史强拆成不能独立构建或不能对应现有证据的中间提交。
- 现有历史 completion/evidence 保留其生成时的“未启动/未提交”语义；当前索引只修正最新事实，不反写历史快照。

- 不执行 GitHub/device CI；不使用真实账号、物理真机，不 push/merge/release。
- Core Engine、Turn/Session owner、Dispatcher、permission/effect truth 保持冻结；本 checkpoint 不启动新的架构重构。
- 当时 checkpoint 后安排为 P1 Memory + Workspace 增量设备验收及 P2 SAF bounded diagnosis；这是 2026-09-28 的接续记录，不是当前执行计划。当前任务由用户请求确定，发行条件见 [release-readiness](../../development/release-readiness.md)。
