# ADR-RUNTIME-001: 执行域、打包、生命周期与结果对账

Status: accepted
Date: 2026-09-16; revised 2026-10-17
HXA: HXA-083, HXA-084, HXA-085, HXA-086, HXA-103, HXA-110, HXA-111, HXA-112, HXA-113, HXA-117, HXA-190, HXA-193, HXA-286, HXA-288
Deciders: Project owner（2026-10-15 要求按评审更新目标设计和任务；接受范围见 Decision，实施另计）

## Context

单应用体验需要清晰区分进程崩溃边界、UID 权限边界和模块凭据所有权。

## Decision

- 0.1.0 的 Standard（`consumer`，`com.hilex.agent`）和 Pro（`developer`，`com.hilex.agent.pro`）各自交付一个 APK。只有 Pro 依赖 `:runtime:cli-app` 和 `:runtime:proot-app` 两个 Android library，订阅与 Linux 服务分别在非导出的 `:subscriptions`、`:proot` 私有进程中按需运行。[应用构建配置](../../../app/build.gradle.kts) · [版本记录](../../../CHANGELOG.zh-CN.md)
- 本轮 isolated UID PRoot 验证未能承载现有 RootFS/工作目录模型；按所有者选择保留共享 UID 架构，不增加统一禁网开关、离线 Shell 或独立 Runtime APK。证据见[可行性记录](../../evidence/development/isolated-proot-feasibility-2026-09-16.md)。
- 私有进程共享应用 UID、文件系统权限和网络能力。PRoot 是可信开发者执行环境，不是恶意代码沙箱，不保证离线、只读工作区或订阅凭据隔离。两个渠道都包含 QuickJS。隔离模式使用 isolated UID，原生模式使用应用 UID 的独立私有进程；模式选择与授权见 [ADR-RUNTIME-003](003-quickjs.md)。
- 凭据由订阅模块管理，正常 API 不返回 token；同 UID 代码仍可能访问应用数据。可用模式不能虚构运行时隔离，限制写/网络须有真实机制或拒绝无法约束的调用。
- 冷绑定只由用户验证、修复、登录或获准执行发起，启动应用或被动刷新 Registry 不启动执行。Runtime 进程不执行主应用 AppContainer/Room 的启动恢复。
- 两个客户端以 `context.packageName` 和服务类构造显式组件。PRoot 与订阅服务在 Binder 事务内核对调用 UID、该 UID 唯一所属的宿主包和当前签名证书；身份不符即拒绝。协议版本均为 1。
- 私有 Binder/PFD 传输有界、校验完整性并绑定 Job ID、generation、目标与 owner。主应用拥有任务和授权，Runtime 拥有执行及退出事实，UI 仅发出用户意图与观察。
- 同步 Job 在 owner 丢失后遵守取消与结算；明确获准的 detached Job 由有期限 Runtime owner 管理，不把所有命令默认为持久后台任务。仅在 Android 实际允许的运行窗口启动/保活，系统拒绝、超时、停止后如实释放。
- Binder 断开、超时和进程死亡查询原 Job；未知副作用进入待核查，不盲目重放。终态、取消、失败、EOF 和未知结果都持久化，导回输出经身份、哈希、scope 与冲突检查。
- 安装/修复/更新必须对应真实当前环境，不沿用旧验证记录作为可用或授权证明。数据转换保留用户文件和结果；无需维护跨 APK 的安装与兼容执行路径。
- Pro 首次启动应用时不安装 Linux 环境。首次已获准的新作业或人工终端启动时自动准备缺失资源，注册、设置、查询和恢复均不触发安装。已有损坏或不匹配环境由用户明确维护；自动准备不授予命令执行权限，不改变原调用身份、预算、取消或容量结算。
- 安装事实来自当前激活记录、版本和必要文件；不保留手动验证记录、新基线确认或独立 APK 的双重删除流程。检查安装与真实任务执行分开表达；维护只在无相关执行占用时进行，取消确认不改变安装状态。

### 执行、观察与产物接缝（HXA-288）

按[统一执行任务](../../completion-records/HXA-288.md)收敛直接调用、观察、启动后观察；共同契约不将文件操作变成 Job，也不将所有工具拉进一个 Runtime。Runtime 负责原执行和物理退出，应用负责调用结算、授权和产物引用。

身份/归属及完成语义沿 [HXA-286](../../completion-records/HXA-286.md#共同契约与退出条件)与现行 ADR/实现；2026-10-24 后续计划以已有执行/Engine/Room 为基线，288 仅按真实缺口局部收敛，与 287 实际命令改动联验，不重建执行核心。调用返回、实际退出、输出收尽、结果落盘分别有证明；Runtime 负责执行/输出通道事实，应用原子命令负责持久结果。MCP/HTTP 和原生回调保留实际语义，不伪造 POSIX 退出码，不要求每个工具创建 Job。

原执行句柄、generation、owner、lease 与取消事实保留；等待到期、停止观察、请求取消、终态和真实退出不能相互替代。已退出证明之外不释放物理容量，收取/ACK 复用原身份，不重放原命令。结果与产物用途类型化后接入现有导入/发布路径，不建立第二 journal 或执行注册表。

cancel requested 与 confirmed 分开，确认受理不证明已退出或效果回滚。进程退出时仍未收尽的输出继续由原通道 owner 处理并标完整性，不能靠进程终态提前删除输出。每片验证迟到回调、大输出/截断、外部效果后落盘前崩溃及插件缺失；这些反例不留到最终冻结才验证。

共享 UID、隔离 UID、Binder、Root/Shizuku/无障碍和平台前台运行窗口仍按真实机制定义；ExecutionTarget 名称不证明隔离或授权。

### 调用与长期资源身份

HXA-286 定义、288 实现的公共接缝分别表达 turnId/toolCallId、jobId/executionId、长期 ExecutionResource 的 resourceId/实例 generation、控制权与生命周期 owner，产物沿原 artifactId/引用关联。资源可由其真实会话、项目或获准后台 owner 持有，实际适用类型由消费者决定；不得强迫所有资源以当前 ToolCall/Turn 作为存活上限。共享引用、物理容量和租期独立，停止一项观察或释放一个消费者不结束其他有效使用；句柄不是可转让权限。

恢复先按原实例对账，进程死亡可以使资源失效，不重建 shell 内存、不重放输入或把“有持久句柄”当“进程仍存活”。当前执行形态不是永久封闭的能力枚举，未来长期服务的控制仍可经普通受治理调用实现。本轮用已有 Job/原生共享资源证明边界，不新增服务管理平台或空 LSP/终端后端。

当前版本重启 reconcile 由既有主应用恢复入口协调，Runtime 提供原实例查询/输出/ACK；查不到或结果未落盘不证明零副作用，UNKNOWN 不盲重放。资源 owner 在真实使用结束且最后有效引用释放后清理，产物库按原持久引用/GC 回收；清理失败保留诊断，不误删其他消费者或复活旧 Turn。

### 目录与环境适配（2026-10-17 目标契约）

PRoot Job 在获准的真实工作目录原位执行，结果记录实际环境、cwd 和文件登记事实。Android 目录访问取决于实际挂载能力与授权；执行域及共享 UID 的边界见[终端与 Job 决策](002-terminal-and-jobs.md)。

未来新增远端后端须先有具体执行旅程，再验证 endpoint 认证、环境身份核验、传输授权、租期、去重回执和原实例对账；断连不证明未执行，不自动换实例重跑。保持一个 Turn 持久 owner，不预建远程服务/节点注册平台。共享契约见 [Harness 第 23.3.1 节](../../architecture/harness-refactor-plan.md#2331-目录资源与执行环境)，不能用远程产品 VM 恢复能力推断本机 shell 内存可恢复。

## Alternatives considered

多个独立 Runtime APK 增加安装与升级成本，不作为当前形态；把 PRoot 改成 isolatedProcess 不能自动提供可用 RootFS/文件访问；把生成代码放主进程不符合执行边界。官方 CLI 原生/PRoot 候选不单独保留为当前必做要求。

## Consequences

同一主题使用一份有效契约，避免并行实现各自解释权限和生命周期。代价是实现、UI、数据与恢复需要一起验证；accepted 表示决定，不代表相关任务全部完成。

## Verification

本次为现行决策整理，不新增功能通过结论。实现范围与实际命令结果以[实施状态](../../development/status.md)、对应 HXA 及完成记录为准；修改本契约后须覆盖成功、失败、取消、边界和恢复，不能用文档门禁代替设备/功能验收。

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## Decision history — 2026-10-15

顺序复核落地：286 前置身份、四个完成条件、取消和当前版本 reconcile/清理契约；288 先执行核心、再与 287 集成、后迁领域适配，保留非进程语义。仅更新设计，不新增 Runtime 或通过结论。

扩展性补充：HXA-288 补调用/资源/控制权/owner 分离及跨调用引用，保持 Android 存活、期限和真实退出约束。 本次只更新目标约束，未实现四类后续能力。

接受 HXA-288 的执行/观察/物理退出与产物接缝重组，原平台和权限边界不变。 本轮只更新设计与任务，代码和验收由对应 HXA 记录。

## References

- [目录与执行环境研究](../../research/topics/tool-and-plugin-competitive-review-2026-10-15.md#11-2026-10-17-目录工作副本与执行环境)

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## Decision history

- 2026-10-21：同步 Owner 明确授权的 PRoot 原位执行切片及主机/设备验收边界；默认真实目录与显式快照的具体契约继续集中在 RUNTIME-002，不扩展到 SAF POSIX 仿真或其他执行域。

- 2026-10-17，HXA-305：Owner 要求优化内置 PRoot 配置并默认可用。采用首次获准使用时准备、实际安装事实驱动及按需维护；移除旧手动验证和跨 APK 删除确认。维护/清理不得沿符号链接删除工作区内容。主机、设备与真实任务验收按任务分别记录。

- 2026-10-17：按 Owner 追加研究明确 Runtime 环境/工作副本/产物与安全边界，接受有真实消费者后的远程协议条件，当前只更新 286/288 目标，不改变同 UID 事实、不新增执行域。

- 2026-10-01：HXA-236/J1 按已接受 Harness 观察契约实施：观察与原执行 owner 分开，完整原句柄绑定后经唯一 Dispatcher 的 completion 面等待；只读查询不得取得 reconciliation permit，未退出 Binder 继续占用其物理查询槽。内部等待到期、外层超时、停止等待、停止原执行和结果收取分别结算；不重启原命令、不重置原额度。具体上限及实施/验证状态由 HXA-236 记账，accepted 不表示等待工具已上线。

- 2026-09-30 提交后复审修复：订阅 Job 在 backend 创建前建立停止意图，迟到 backend/HTTP Call 注册必须继承取消；状态提交与资源 close 分离，不能在状态锁内等待外部执行器关闭。已验证本地输出与 Runtime ACK 分开记账，待 ACK 身份在首次发送前落盘，重开/失败只重试同身份确认，不重新生成；回包须包含匹配完整终态身份和确认戳。CLI journal 必须有界读取与原子替换，失败不得降级覆盖旧记录。详见[追加修复](../../../reviews/2026-09-30/2026-09-30-post-commit-audit.md)，不扩大共享 UID 隔离或远端回滚保证。

- 2026-09-30 Runtime 矩阵修复：订阅取消先持久 CANCEL_REQUESTED，真实 worker 退出后才落 CANCELLED；请求取消不能提前确认/清理或放行新执行。查询、结果与确认回执绑定完整原任务/输入身份；轮询耗时使用单调时钟。恢复观察先查状态，运行中不读取成功专属归档，也不消耗故障重试额度。见[故障矩阵](../../evidence/development/runtime-fault-matrix-2026-09-30.md)，本地停止不推导远端副作用已回滚。

## Decision history — 2026-10-24：执行基线与后续接缝

当前物理容量、观察和真实退出、默认原位与日志回收已分别有交付；后续重构不以再次构建执行核心为前置，保留原权限、隔离、实例、容量和 UNKNOWN 语义。新后端/新能力与当前未覆盖验证分开，不以规划更新声称验收通过。

## Decision history — 2026-10-26：安装事实与展示资源分离

PRoot 适配返回安装状态事实和显式维护入口的打开结果；Android 字符串资源及本地化错误属于 UI，共用映射供设置与能力页消费。安装准备状态不授予执行资格，也不证明运行进程已连接。被动查询仍不绑定、安装或执行，维护仍由用户显式操作；Standard 不因共享展示契约取得 PRoot 能力。删除只传递资源 ID／已翻译文本的旧接口，实施与验证见[有界收尾](../../evidence/development/architecture-closeout.md)。

## Decision history — 2026-11-27：移除 Linux Job 快照模式

Owner 要求同步和后台 Linux Job 只在获准工作区原位执行。保留原件可另存结果，附件导入单独调研。[Claude Code 工作区写入](https://code.claude.com/docs/en/sandboxing) · [Codex CLI 工作目录](https://learn.chatgpt.com/docs/developer-commands?surface=cli)

## Decision history — 2026-11-29：运行时模块负责检查打包输入

Developer 通过现有模块依赖引入 PRoot。`:runtime:proot-app` 在准备制品时检查主机加载器、guest 工具与库，并校验锁定 tar 的大小、摘要及 XZ 往返；Standard 的构建图不需要这些输入。[Codex CLI 平台包构建器](https://github.com/openai/codex/blob/065e18b04021008e2e7d504db8dc50275f589f73/codex-cli/scripts/build_npm_package.py)同样由平台包核对目标原生组件，主 CLI 声明平台包依赖。摘要与往返校验沿用 Helix 的 RootFS 制品契约。

## Decision history — 2026-12-09：随包 RootFS 在构建时核验

构建时核对内置 Alpine tar 与锁定大小、SHA-256，并验证 XZ 往返。PRoot 模块的 `preBuild` 还检查实际打包输入中的 ELF 架构以及每个 `PT_LOAD` 段的 16 KiB 对齐。设备首次准备时流式解码并展开，限制解码资源、检查归档路径与结构，再核对设备 ABI、页大小、必要路径和 PRoot、loader 执行位，最后原子激活。显式诊断和激活恢复仍检查已安装副本的 ELF。后续终端与 Linux Job 复用已准备的环境。
