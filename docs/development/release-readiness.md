# 非重构收口与发行就绪条件

初稿：2026-09-28；归类：2026-09-29。本页保留内测、外部服务和发行的依赖与退出条件，不承担全项目“剩余工作”或第二份实时排期。当前进度看 [status](status.md)，功能/重构选择看[开发策略](feature-refactor-strategy.md)，候选范围看[待裁决索引](candidate-decisions.md)。

## 1. 当前范围

近期保持一个 Android 本机产品、一条执行管线。R1 已由 [HXA-231](../completion-records/HXA-231.md) 交付，当前对话决定实施范围，[status](status.md) 与对应 HXA 提供事实及合同；本页不自行启动内测、设备或发行工作。[roadmap](roadmap.md) 仅作任务索引，不承担实时排期。

模型下载配置、Memory/Workspace 增量设备验收、首次成功旅程、恢复 UI、脱敏诊断、分类空间与发布残留管理已有交付证据，不再列为从零开发任务。这里的“已有交付”不代表所有 OEM、真实账号或发行版本通过。

2026-10-01 的[收尾快照](../evidence/development/phase-closeout-2026-10-01.md)记录当时回放/OAuth/R2-A/R3/基础 J1 候选的本地主机复验及未提交边界，不代表当前源码状态。后续 J1/AUTO、Project Memory 和插件交付以 [status](status.md) 及原 HXA 为准，不继续把当时缺口列为当前待开发项。任何历史源码/APK 指纹均不能代替拟验候选自身的冻结、回归、独立内测或签名发行验收。

发布页及中英文 README 应说明当前版本的安装方式、支持的升级路径和原有数据的去向。[0.1.0 首个正式版](../product/releases/v0.1.0.md)与预览版独立安装，原有对话和设置留在预览版。后续版本的升级说明以该版本的安装身份、数据策略和验收结果为准。

## 2. 就绪检查面

下列是所选版本需要满足的条件，不是一条自动串行的新任务链。是否执行及哪些范围已通过，由当前任务和证据决定。

预览版不要求旧库迁移或无损升级验收；不兼容数据库的重建须遵循 [ADR-PLATFORM-003 的预览升级确认](../adr/platform/003-storage-encoding.md#decision-history--2026-10-17-预览升级确认)与 [HXA-304 验收](../evidence/development/preview-upgrade-confirmation-2026-10-17.md)：容器和恢复启动前只读检查，前台说明删除范围，明确确认并复核原数据库身份后才重建。取消、重启、后台入口、普通读取错误或腐败不能触发自动清库；分发说明不能代替现场确认。签名、版本编号、安装成功和当前版本的会话/授权恢复仍须验证，数据库外文件及无关日常数据保留。正式发行的长期升级承诺另按 HXA-122 决定。

| 检查面 | 工作 | 可执行内容与退出条件 | 所需输入 |
| --- | --- | --- | --- |
| 本地收口 | 清理事实漂移与验证当前源码 | 文档指向同一状态；全部主机门禁及制品边界通过；已知问题有范围、复现入口和停止条件 | 不触碰并行 WIP，不因整理而再次开发已完成功能 |
| 内测准备与试用 | 验证真实用户独立完成任务 | 使用[内测验收清单](internal-pilot.md)，记录首次成功、人工介入、失败恢复和结果正确性；发现可复现阻碍先修 | 试用者、专用目录、设备和模型配置；实际设备/服务使用另按当前授权 |
| 条件性补验 | 真机资源及 Memory/模型效果 | 当前候选包的锁屏/后台、低内存、温升、取消、恢复和存储压力有证据；Memory off/on 有独立结果核验 | 指定真机/OEM；模型服务或账号授权；16 KiB 真机单列 |
| 候选版本回归 | 给内测或重构形成统一锚点 | 冻结源码/APK 后运行[真实模型 Agent 核心回归](agent-eval.md#真实模型-agent-核心回归)和下述双渠道会话核心；按变更增加用户旅程专项 | 可复现源码输入与候选绑定；发布时另核对提交，设备/服务按 AGENTS 授权 |
| 发行 | 120 → 122 → 121 → 123 | 选渠道、确定身份及数据承诺、签名候选验收、提交材料；审核结果如实记录 | 所有者渠道/身份/签名决策与外部提交授权 |

不要为了“清单全绿”无限运行模型测试或扩大权限。已有失败需记录；新证据不足时保留边界，恢复入口或诊断完成不等于原始问题根治。

### 每次候选必测的会话核心

按 Owner 2026-11-13 的验收优先级，会话核心不得被设置页、UI 导航、编译成功或历史候选的通过记录替代。冻结当前源码和 APK 后，发布前本地必跑以下两层；GitHub CI 仍只执行主机检查及测试 APK 编译，不执行设备测试。

- **Release/R8 生产旅程，两渠道**：`scripts/run-release-smoke.py --suite core` 通过公开 UI 配置仅本机 loopback 的合成 Provider，实际发送普通会话、执行只读工具并验证模型收到回填；进程停止重启后，确认完成回复仍显示且进入下一次请求的历史；请求中停止，确认连接结束、重启不重放、后续会话可继续。默认 `basic` 也包含这条必测旅程。runner 验证该方法实际执行，缺失、跳过、失败、清理不完整均阻断；不能只凭总测试数或截图判定通过。
- **Debug 真实持久化边界，两渠道**：`ProviderTurnJourneyDeviceTest`（模型选择、工具回填、压缩后继续）、`LocalProviderLoopDeviceTest`（本地模型同一生产链）、`TurnDiagnosticStoreDeviceTest`（诊断 producer/Room sink 与限额）、`ConversationStopConsistencyDeviceTest`（停止及旧停止身份）、`RoomTurnLifecycleStoreDeviceTest`（队列、终态及恢复归属）、`ToolSettlementRecoveryDeviceTest`（事务失败、UNKNOWN、重复恢复与结果持久化）、`SessionInputAdmissionFailureDeviceTest`（准入失败与暂停输入）、`PermissionAtomicityDeviceTest`（权限状态及审计原子性）、`ToolInspectionQueryDeviceTest`（完整工具详情查询及原始参数/结果/审计保真）。用现有独占模拟器 runner 按实际方法集合核对；需要重启阶段的其他专项按原 runner 运行，不把一次数据库重开写成主进程死亡。

真实 Room 核心批次复用现有 runner。成功构建同候选的普通 Debug 主包与双渠道 AndroidTest APK 后，在已授权的本机执行（为 `--output` 指定尚不存在的本地路径，由 runner 创建输出目录，AVD 必须与 API 匹配）：

```bash
python3 scripts/with-host-slot.py -- python3 scripts/run-acceptance-matrix.py \
  --scope 206 --group core-conversation --api 36 --avd Helix_API_36_test \
  --clean-install --output build/release-core-room-NEW
```

默认运行双渠道，方法集合从当前源码提取并与实际执行核对；清装只针对新建独占模拟器中经 APK manifest 核对的两个测试包，不接触日常实例或源 AVD。Release/R8 则按 `run-release-smoke.py --help` 提供隔离包、测试 APK、确切 serial 和新输出目录，两渠道分别运行 `--suite core`。隔离签名与包名不证明正式签名发布，普通 Debug 包也不能代替 R8 行为。

主机 `check-all.sh --all` 继续负责 schema/参数、权限策略、预算、取消/恢复状态机、格式/静态分析及构建边界。设备必测的意义是验证这些模块在最终应用里的真实接线，不能由 host fake 替代。

复杂布局、主题、IME、手势细节和易变的辅助入口按本次影响范围选跑，不要求每次发布重跑全部体验专项。授权 UI、错误/未知结果提示、停止/恢复入口属于核心边界，不能因归类为 UI 而跳过。渠道专属 runtime、SAF、浏览器、JNI 等有变更时增加对应专项；真实模型、其他 OEM、长稳和资源压力单列范围，不把上述合成旅程外推成所有能力已验收。

Release `basic` 已包含 `core` 的同一条会话方法。同一渠道、同一候选通过 `basic` 并核实该方法实际执行和清理成功时，可直接复用这份核心回执。Debug Room 的事务故障、恢复与审计断言仍须独立运行。

选择变更专项时，以用户可验证的最终结果为准。对 0.0.13，Office 编辑检查覆盖或另存后重新打开的内容，PDF 导出检查渲染后的页面，知识库检查搜索命中后引用能否读回对应原文，Advanced 浮窗检查切换会话后回答与审批是否仍属于目标会话。优先复用同一候选已有的对应旅程；按应用保存的操作经验有改动时，覆盖保存后重新打开和复用。上述专项按本版改动选择，后续版本按各自变化取舍。

这些是候选退出条件，不是本页宣称已经通过。具体命令、源码/APK 身份、已执行和未执行项仍归本次 evidence。任一核心项未执行即为 `pending`，不能以“只剩 UI”或“主机全绿”宣布可以发布。

## 3. 已知问题的关闭规则

| 项目 | 当前处置入口 | 何时继续、何时停止 |
| --- | --- | --- |
| SAF 来源 UI | [2026-09-29 修复与双渠道验收](../evidence/development/intermittent-closeout-2026-09-28.md) | 已修路径不再作为待实现项；后续若有新失败，记录 scope 是否存在、实时查询与 UI 状态，不能缓存旧授权放行 |
| 历史输出截断 | 同一记录的逐模型调用 usage 与 probe 计数 | 遇到新 length/OUTPUT_TOKEN_LIMIT，区分每次输出预算、推理、重复调用；保持失败终态，不执行截断 ToolCall。没有新样本不重复刷结果 |
| 能力探测偶发失败 | 阶段/错误码、fixture 和无正文计数 | 新失败时先分协议、能力与连接；连接成功不升级成能力通过；不按模型名猜能力 |
| 多余只读工具调用 | 固定 skill-003 与真实任务轨迹 | 按具体运行保留失败和成功；只有影响完成率、预算或时延才做同条件对照，不以一次 0 调用关闭所有重复调用问题 |
| JNI/Binder/FD、OEM 长稳 | [当前限制](status.md#仍开放与未启动) | 按实际进程核实单设备失败与恢复；Owner 已关闭本轮 OEM 扩展与长期稳定性补测，未覆盖组合保留原状 |

## 4. 模型、服务与评测边界

- 设备内模型继续聚焦 **Qwen3 4B Instruct 2507 Q4_K_M**，复用现有 ModelScope/Hugging Face 精选入口及高级导入。0.6B/1.7B 只留历史对照，不重新投入主动验收。
- 本地模型优化先测 load、prefill、decode、首响应、PSS/RSS 与 cancel-to-exit；模拟器固定任务不定义手机最低配置。KV/prefix、线程/batch、逐 token 输出及 GPU/NPU 仅在存在瓶颈证据后另行决定，不是本轮缺失功能。
- Harness 回归沿用固定任务方法，实际模型/服务由当前任务选择并冻结身份，证据与统计口径见[公共评测与产品基线的分工](agent-eval.md#公共-benchmark-与产品基线的分工)。BFCL/AndroidWorld 是诊断，不是官方榜单结果或扩大权限的理由。
- Global/Project Memory 的生产接线及 HXA-246 本地主机、API36 双渠道 UI/Memory 和项目记忆进程恢复已交付，范围见[原任务](../completion-records/HXA-246.md)。[HXA-293 的固定样本实验](../completion-records/HXA-293.md)未证明候选优于默认策略。真实任务中的过时信息与跨会话污染仍须据实核验；其他设备和长稳保留为未覆盖边界。
- 统一 PDF/DOCX 阅读由 [HXA-284](../completion-records/HXA-284.md)交付，已有 API36 及 OnePlus/API34 原生读取与真实模型切片，见[重构前收尾](../evidence/development/pre-refactor-closeout-2026-10-15.md)和[真机记录](../evidence/development/device-ui-model-validation-2026-10-15.md)。完整 R8 文档矩阵、大文档资源峰值、其他格式、编辑/生成、OCR 与完整 Office 排版不由这些切片推导通过。
- `helix-docs` 使用内置 Skill 与按需离线章节。2026-10-15 后续优化补齐八章中文资源，版本/编号/applicationId/渠道/可调试状态由安装宿主提供；未知事实为 null，不再硬编码旧版本或声称通用 Release 签名。构建 commit/dirty、签名证书、静态帮助 UI 和源文档自动生成未包含，验证边界见[本轮记录](../evidence/development/preview-polish-2026-10-15.md)。
- Connector/订阅按实际选定供应商验收，不承诺任意服务兼容；未选或暂缓供应商不形成无限开发义务。

## 5. 正式发行任务与外部输入

0.1.0 已通过 GitHub 和 ModelScope 直接分发。下表列出各任务负责的事项；商店提交与审核按实际选择的目标另行记录。[首发范围与验收](../product/releases/v0.1.0.md)

| 任务 | 负责事项 | 最少输入 / 决策 |
| --- | --- | --- |
| [HXA-126](tasks/HXA-126.md) | Notion/Linear真实服务测试已结案，不再追加账号或OAuth复测；本地OAuth实现已交付，自有HTTPS/App Link和正式签名属独立发行条件 | 不等待Notion/Linear的重新授权、自然刷新或恢复；后续发行按HXA-120/122另行确定redirect、渠道和签名身份 |
| [HXA-120](tasks/HXA-120.md) | 最终渠道权限/能力/SDK/Runtime/披露矩阵 | 首发渠道；执行时核验当日官方政策，不在本计划预判合规 |
| [HXA-122](tasks/HXA-122.md) | applicationId、签名、同 ID 升级及数据恢复承诺 | 0.1.0 两渠道使用各自正式包名和签名，与预览版共存；后续同包升级按对应版本验收 |
| [HXA-121](tasks/HXA-121.md) | 同一签名候选包、真机/资源/供应链/材料验收 | 120/122 输出及指定设备；debug/release 构建不等于签名发行通过 |
| [HXA-123](tasks/HXA-123.md) | 隐私/权限说明、截图/演示、渠道材料及审核 | 候选包、主体/支持联系方式；准备、提交、审核、通过分别记账 |

上述任务不能用 fixture、当前主机全绿或旧设备结果关闭。签名、账号、真实用户材料不得通过普通文档收集。JSONL 诊断导出不是全量可恢复备份，release 产物也不自动获得发布授权。

## 6. 暂不扩展

具体候选的设计状态和进入条件只维护在[候选索引](candidate-decisions.md)。已交付的 Project Memory 和 PDF/DOCX 阅读不再列为未开发候选；其他格式、编辑/生成、视频、Subagent 与远程能力仍按各自范围决定。本页不复制功能 backlog，也不由发行条件自动启动工具/上下文/插件/Job 重构。

## 7. 发布附件与开发归档

已获推送/发布授权时，核对目标仓库/分支、完整 outgoing 提交与敏感信息、远端并发及最终 SHA；只检查 HEAD diff 不足以覆盖整段待推历史。成功与否以远端读回为准，相关实践见 [v0.0.6 发行记录](../evidence/development/v0.0.6-publication-2026-10-18.md)。本段是适用场景参考，不授予推送/发布权限。

2026-10-18 的预览版发布要求是：应用版本 Release 只上传可安装的可执行程序；Helix 对应源码使用 GitHub 按标签自动提供的 ZIP/TAR。更新说明、准确构建提交、对应 CI、APK SHA-256 和必要的第三方源码/许可链接写在正文，不再上传 ASSETS、BUILDINFO、校验清单或 mapping 等配套附件，不另建“资料 Release”。

CI 真正依赖的固定运行时二进制保留在既有资源 Release，保持已锁定下载地址及内容。分发这些二进制所需、与具体组件版本对应的第三方源码、配方、补丁和许可材料可随同归档；0.1.0 的许可附件入口见[正式版说明](../product/releases/v0.1.0.md#核验下载文件)，对应源码入口见[第三方声明](../../THIRD_PARTY_NOTICES.md)。不能用可变的上游首页代替对应源码。追加材料不覆盖原运行时附件，旧应用仍分发时不能删除其必要源码入口。

开发归档只保留实际有用且能关联具体 APK 的 mapping 和简要构建身份。重复制品、一次性附件说明和无后续诊断价值的流水材料不长期保存；下载校验优先流式读取，清理副本前先验证保留件。归档和附件整理不重建已验收 APK、不改版本或标签目标，也不把旧设备/模型结果记为新执行。

中英文更新日志以相邻发布版本为比较范围，按新功能、改进、错误修复、文档四类列出用户可见变化，省略没有实际变化的类别。未发布条目相对最近已发布版本整理，发布时再填写已核实的版本号和 UTC 日期。两种语言的条目范围和渠道限制保持一致，安装影响、制品身份和验收细节链接到该版发布说明。

## 8. 状态维护

当前状态写 status，任务范围写 HXA，长期合同写主题 ADR，历史结果写 evidence/completion。新的验证只替代对应版本和范围，不重写旧失败。优先关闭明确的缺陷和证据缺口；账户、设备、发行决策和研究候选分别维护，不混成“继续收尾”一个无限任务。

### ModelScope 命令行发布

使用官方 [ModelScope Hub CLI](https://github.com/modelscope/modelscope_hub#ms-hub-upload)，无需克隆数据集或配置 Git/LFS 上传凭据。本机发布前先核对 `modelscope --version`、`modelscope upload --help` 与 `modelscope whoami`；本次确认的 CLI 为 modelscope-hub 0.7.1。认证由 CLI 本地登录管理，令牌不写进文档、脚本或日志。

以下以 `0.1.0` 为例。经授权发布时，从本轮已验签的暂存树上传；`stage` 指向该树的根。先核对 `releases/v0.1.0/` 包含许可附件 `helix-v0.1.0-third-party-notices.zip` 和以下两个 ARM64 APK：`helix-v0.1.0-consumer-arm64-v8a.apk`（`com.hilex.agent`）、`helix-v0.1.0-developer-arm64-v8a.apk`（`com.hilex.agent.pro`）。

```bash
modelscope upload dollars/Helix "${stage:?}/releases/v0.1.0" releases/v0.1.0 \
  --repo-type dataset --revision master --include '*.apk' 'helix-v0.1.0-third-party-notices.zip' \
  --commit-message 'Publish Helix v0.1.0 APKs'
```

示例中的本地目录必须替换为本轮已核验的签名制品目录，版本路径随版本明确指定；不上传整个工作区，不使用会删除远端其他文件的 `--sync`。旧版本目录保留，不覆盖已发布同名 APK。上传成功后从公开 `resolve/master/releases/v<versionName>/` 路径完整下载两个 APK 和许可 ZIP，逐件核对 SHA-256、字节数；确认下载件与已验签候选完全一致、两条清单记录与真实 APK 的包名、版本、ABI 一致后才发布 `releases/update-manifest.json` 和暂存树根目录中已核对的下载 README：

```bash
modelscope upload dollars/Helix "${stage:?}/releases/update-manifest.json" releases/update-manifest.json \
  --repo-type dataset --revision master --commit-message 'Update Helix release manifest'
modelscope upload dollars/Helix "${stage:?}/README.md" README.md \
  --repo-type dataset --revision master --commit-message 'Update Helix download page'
```

根 `update-manifest.json` 不在正式版上传目标内。0.1.0 首发时，先验证正式清单和两个 APK 的公开回读，再单独投放修订预览版：根清单只能列 `releases/v0.0.16/` 下与 `0.0.15` 分别同包名、同签名的真实 `0.0.16` APK，不能把正式 APK 标作旧包名。公开回读后核对两条过渡路径：`0.0.15 → 修订版 0.0.16 → 0.1.0`，Standard 对应正式 Standard，Advanced 对应正式 Pro；任一制品缺失或身份不符时停止，不改根清单。不要复用历史预览发布脚本投放正式版。

清单按当前分发协议保持 schemaVersion 1，填写真实包名、ABI、versionName/versionCode、公开地址、校验值与大小。再次公开读取清单并检查其每个新下载项；CLI 成功返回不代替下载核验或应用内更新检查。0.1.0 的 GitHub Release 附两个 APK、第三方许可 ZIP 和覆盖这三个文件的 `SHA256SUMS`；项目源码由标签归档提供。认证失败时保留已完成步骤，不把 Git 凭据缺失等同于 CLI 未登录。[发布附件与签名指纹](../product/releases/v0.1.0.md#核验下载文件)

Owner 对 v0.0.12 发布页要求精简：面向用户只保留核心更新、下载与升级提醒，不单列源码/验证或第三方源码/许可长章节。详细提交、CI、签名与验收边界放开发证据；第三方材料及必要直接链接放仓库 README/第三方声明，不放发布页，不删随包许可。
