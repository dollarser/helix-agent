# 开发证据库

## 架构与客户端历史收尾

- [架构职责收尾](architecture-closeout.md)：2026-10-26 结构事实校正与 PRoot 展示职责，保留原验证边界。
- [历史路径清理](obsolete-path-cleanup.md)：旧分支/脚本退役、诊断及语音未通过项。
- [Memory 与日志效果实验](memory-log-effect-experiment.md)：有界对照已完成，没有证据采用索引默认；日志消费仍有波动。
- [原生搜索与知识引用](native-search-and-knowledge-closeout.md)：glob/grep 与知识正文的实际消费证据，SAF/OEM 等未验边界另列。
- [非真机客户端回归](nondevice-client-acceptance.md)：分享、语音、PTY 与自然模型任务的成功和失败分开保留。
- [v0.0.8 候选及发布衔接](v0.0.8-candidate.md)：冻结来源、重建与复用设备证据的边界，不作为当前发布指令。

## 专项交付证据

- [0.0.15 开发预览本地验证](preview-0.0.15-local.md)记录双渠道 ARM64 签名候选、API 36 全新安装、从公开 `0.0.14` 覆盖升级及冷启动，以及版本号更新前的功能回归。

- [0.0.13 开发预览验收与发布](v0.0.13-candidate.md)：源码与 APK 身份、双渠道会话核心、真实账号模型、变更专项及公开发布结果。

- [2026-11-30 大文件处理与 QuickJS 专项收尾](quickjs-file-processing-closeout-2026-11-30.md)：批处理对照、真实模型交付、异步工具设备验收，以及冷启动 ANR 的关闭依据。

- [账号接入历史验收](account-integration-through-2026-11-17.md)：初版鉴权、账号界面、域名切换、找回和通知收尾，11 月 17 日的重置请求结果未知。11 月 18 日 Owner 另行完成重置并用新密码登录，见 [HXA-307 人工补验](../../development/tasks/HXA-307.md#2026-11-18-账号与云语音补验)。

- [截至 2026-11-17 的候选验收快照](candidate-validation-through-2026-11-17.md)：从 status 移出的原批次记录，保留源码/设备/服务及失败边界；最新候选只看 status，不将旧通过合并为新通过。

- [2026-11-08 长任务缓存前缀与计量](long-task-cache-2026-11-08.md)：确定性工具/schema、固定说明与新鲜目录分层、三协议缓存 usage；前缀字节与服务端实际命中分开。

- [2026-11-08 网页、Resources 与有界客户端验收](continue-delivery-2026-11-08.md)：Fetch、MCP 文本与合成下一请求、API36 预览/SAF及自然修复；最终门禁、双渠道 Release 基础入口与日常覆盖安装完成。早轮诊断漏读 stderr；同日独立 Debug 候选的诊断和修复各有成功样本，一般可靠性仍开放。

- 2026-10-24 Harness 阶段 1：[应用与内容](harness-stage1-application-content-2026-10-24.md)、[round/工具边界](harness-stage1-round-tools-2026-10-24.md)、[完整生命周期](harness-stage1-lifecycle-2026-10-24.md)。每份只证明其冻结候选与实际验收范围，不外推未运行项。

- [2026-10-19 三阶段收尾与朗读等待](phase-closeout-2026-10-19.md)：有界合成/播放、渠道分享目标、真实 Chrome 分享与配对延迟；两渠道自动验收及 Owner 延后手测的边界。

- [2026-10-19 本机回复朗读](read-aloud-2026-10-19.md)：Melo INT8 按需资源、单项播放/取消/焦点、文件合成与原有知识库/提醒回归；真机主动试听单列。

- [2026-10-19 本机备忘与提醒](local-reminders-2026-10-19.md)：固定时区重复、通知/错过/未知状态，双渠道模拟器与重启/强停/Doze；10 月 19 日 OnePlus 断开。次日 [OnePlus 6T / API 34 补验](physical-closeout-2026-10-20.md)实际触发闹钟、核对活动通知并从通知打开对应条目，[11 月 18 日复验](../../completion-records/HXA-309.md)另覆盖强停后到期恢复。真人点击与铃声感知未测。

- [2026-10-19 本机知识库第一阶段](local-knowledge-2026-10-19.md)：系统分享来源收集、独立多源知识笔记、显式模型分析；主机、双渠道模拟器及 OnePlus 合成验收与边界。

- [2026-10-03 HXA-245 Mobile Use 插件悬浮首版](hxa245-plugin-overlay-host-2026-10-03.md)：插件窗口、接管与截图/手势避让的主机验证；所有者随后请求的[全量模拟器与修复记录](hxa245-emulator-validation-2026-10-03.md)列出双渠道/API 常规结果、各 37 项故障矩阵及明确跳过/不确定项。

本目录保存开发过程中的验收、整合、调查、复核和历史进度快照。文件数量较多，**不要按目录列表推断当前状态**；当前事实查 `docs/development/status.md` 和相关 HXA，当前任务由用户请求确定，历史记录不选择下一项工作。

已整理的旧版本报告：

- [客户端交互验证经验](historical-client-ui-validation.md)：模型/导航、工具展开、终端准备、窄屏与Goal输入。
- [Provider与发布验证经验](historical-provider-and-release-validation.md)：认证目录、DNS边界、压缩用量、签名回放与v0.0.4历史验收。

原始重复报告已经删除；章节标明历史日期和边界，不能当当前验收或安装指令。

建议按目的检索：

- **验收/整合**：`acceptance-*`、`branch-*`、`main-*integration*`、`main-*verification*`。
- **HXA / milestone 过程证据**：`hxa*`、`m7-*`、`m9-*`、`m10-*`。完成结果优先看 `docs/completion-records/HXA-NNN.md`。
- **审查/复核**：`*-review-*`、`*-audit*`、`improvement-*`。这些通常是某个时间点的分析，不是 current backlog。
- **Runtime / recovery / native 调查**：`native-*`、`proot-*`、`cli-*`、`webview-*`、`*-recovery-*`。
- **历史验证计划**：[verification-plans/](verification-plans/README.md)：设备、长稳及公共 Benchmark 的原范围，不是当前执行授权。

精选历史证据：

- [2026-10-02 第二轮高风险链路审查](development-review-round2-2026-10-02.md)：三个 Provider 的 SSE 分块 / UTF-8、恢复幂等与时钟回拨修复；区分 JVM 实测、Room 测试编译和未请求设备验证。

- [2026-10-02 开发现状审查](development-review-2026-10-02.md)：基于 HXA-244 提交的有界审查、Provider 请求头校验修复与 JVM / 文档验证；设备和真实服务未请求。

- [2026-10-03 HXA-244 Conversation 持久 Mobile Use](hxa244-conversation-mobile-use-host-2026-10-03.md)：用户/系统应用选择、持久授权与免逐图确认；最终主机/Debug 制品和源码/APK 身份收尾，设备未请求。

- [2026-10-03 HXA-243 Mobile Use主机验收](hxa243-mobile-use-host-2026-10-03.md)：全手机/指定范围、可选额度、16个工具、原生手势/截图与等待；重点回归和五APK通过，设备未请求。

- [2026-10-02 HXA-242 HTTP / UI 主机验收](hxa242-http-ui-host-2026-10-02.md)：明文 HTTP 仅提示、管理滚条、Composer 和 Mobile Use 修补，根单测/静态分析/四 APK 及实际网络配置通过；设备未请求。

- [2026-10-02 HXA-241 模拟器报告复核](hxa241-emulator-sweep-reconciliation-2026-10-02.md)：历史失败逐类判断、产品修复、测试契约与驱动收敛；API36 / ARM64 两渠道普通矩阵及适用恢复场景专项通过，记录最终源码/APK 身份和未覆盖边界。

- [2026-10-02 HXA-240 FFmpeg 复用 Bash/Job](hxa240-ffmpeg-proot-2026-10-02.md)：Advanced 的 Bionic CLI 桥、流式输入、多文件会话产物及当前主机/制品/设备边界；替代未验收的独立媒体运行时草稿。

- [2026-10-02 HXA-239 会话输入](hxa239-composer-2026-10-02.md)：未选模型的发送前提示、指令补全光标、底部权限快捷切换，以及主机和设备验收边界。
- [2026-10-02 HXA-238 执行与 Provider 表单](hxa238-execution-provider-2026-10-02.md)：取消终端/后台全局执行锁、实际引擎与物理容量边界、表单滚动/缺项定位，以及该轮主机结果。[HXA-238 完成记录](../../completion-records/HXA-238.md)收录双 API 表单与 Job、取消后实际退出、资源池满载和进程死亡后的原 Job 对账。
- [2026-10-01 FFmpeg Ready 完成与交接](ffmpeg-ready-preintegration-2026-10-01.md)：两套独立裁剪候选的历史完成/修补清单、产物校验和复建入口；当前接入以 HXA-240 为准，旧实验不作为当前设备授权或通过证明。
- [2026-09-29 最终本地收口](final-closeout-2026-09-29.md)：冻结源码 P5、实际工具视觉及手机剩余验证边界。
- [2026-09-29 分支收敛](branch-convergence-2026-09-29.md)：代码和文档合并的原始范围。
- [2026-09-29 文档整理](documentation-convergence-2026-09-29.md)：改名/归档/汇总清单和机械校验。

- [branch-integration-2026-09-22.md](branch-integration-2026-09-22.md)
- [acceptance-199-206-2026-09-21.md](acceptance-199-206-2026-09-21.md)
- [completed-handoffs-2026-09-22.md](completed-handoffs-2026-09-22.md)
- [document-review-convergence-2026-09-22.md](document-review-convergence-2026-09-22.md)
- [repository-hygiene-2026-09-22.md](test-script-maintenance-2026-10-10.md#前序2026-09-22-稳定入口与-spike-构建)
- [documentation-review-history-2026-09-02.md](documentation-review-history-2026-09-02.md)

新 evidence 应带日期/基线、实际执行事实和未覆盖边界。一次性工作指令不要放这里；需要长期决策进入 ADR，需要当前实施进入 HXA，需要最终任务交付进入 completion record。
