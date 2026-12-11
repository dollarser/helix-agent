# ADR-RUNTIME-002: 命令日志、后台 Job 与手动终端

Status: accepted
Date: 2026-09-16; revised 2026-10-26
HXA: HXA-195, HXA-196, HXA-197, HXA-198, HXA-286, HXA-288
Deciders: Project owner（2026-10-15 要求按评审更新目标设计和任务；接受范围见 Decision，实施另计）

## Context

终端 UI、日志传输、执行所有权与授权不能混在一个 Session 对象里。

## Decision

“脚本调用工具”开启时，宿主为有原任务身份的 Linux 脚本提供工具调用入口。每个子调用按原会话权限独立裁决。后台 Job 的入口受原 Turn 生命周期、Job 状态与审批期限约束。

- 一次性 Job、异步 Job、手动 PTY Session 分开建模；观察页面不启动执行。后台启动返回 accepted 不是完成，结束事件不自动唤醒模型。
- 日志批次绑定 Job/generation、游标、stream、字节和结束/截断标志；重复读取幂等，跨 Job 拒绝，缺口可见。慢读端不阻塞进程 drain，UTF-8 跨批解码。初始限额：IPC 每批 32 KiB、每 Job UI 缓存 256 KiB、spool 每 Job 4 MiB/总 16 MiB；参数变化需压力证据。日志预览不代替最终结果与产物哈希。
- Pro 工具 `code_linux_job_read_log` 每页按当前会话解析原调用；模型按原 `logRef`、来源和流回传 `nextCursor` 续读同一脱敏快照。失配后可选择从首页重读。
- Runtime 拥有进程组、PTY、租期、日志和退出事实；应用服务拥有任务来源、授权与 Workspace 关联。Session 身份/generation 不等同 PID，连接状态与执行状态分离。
- 异步 Job 有持久身份、显式 Runtime owner、租期和累计预算，初始默认 5 分钟/最大 30 分钟并受其他剩余预算限制，不自动续期。主进程死亡后继续必须已有有效后台路径，否则取消/对账。
- 手动终端为 Pro 用户主动开启的可信 USER 入口，人工按键不逐字符审批；模型/MCP/Skill/网页不能借会话 ID 获得写入 PTY 权限。当前设计不提供模型交互输入接口。
- 手动终端按 CPU 最多四个，PRoot Job 最多四个，共享原合计六槽预算；低内存/热压收紧新终端准入。各终端支持 detach/attach、单写入连接，终端、独立 JS 与普通工具不全局互斥。共享 UID/文件系统会造成业务结果竞争，由用户与 LLM 验收，不以同目录或写操作类别禁止执行。
- 旧终端的任何历史结果、UNKNOWN、停止证明、未结算身份和 Job 恢复失败，不构成手动新建 PTY 的门禁。宿主按新 identity 分配控制记录，不按历史身份占用固定物理槽；Runtime 只按实际活跃执行资源和维护互斥准入。旧记录不得因新建而删除或伪造停止。新启动需观察该新 PTY 的实际 Shell 提示符才报告就绪，不通过重发命令或改状态宣告恢复。真实环境损坏、OS 权限、物理容量仍需明确失败与相应处理。

- 重启后不重建原 shell 内存、不重放命令。手动终端不套 Goal 预算，其租期/空闲回收、PTY/native/rendering 版本和许可证必须有接线前设备证据。前台 PTY 可以独立验收，不等待后台 Job 成功。
- 历史 HXA-197 首片手动终端采用应用 Workspace 内实际目录直接映射 `/workspace`，不提前启用独立会话目录绑定。手动租期默认两小时、最大八小时，不自动续期；断开连接后三十分钟空闲回收。停止记录独立于可删除的 Runtime 安装目录，环境维护与执行互斥。页面、模型和 Agent Goal 不持有 Runtime 进程资源；具体交付与设备边界以 197 任务记录为准。
- 宿主维护多条原执行身份，而不是单个全局排他 owner。每条 identity 只约束自己的提交/控制/结算；保留身份或未收取结果不占用其他任务准入。普通线程、Runtime 物理槽直到真实退出才释放；唯一原生 QuickJS 服务的存活身份只阻止该单实例引擎的新调用。identity 文件损坏不得伪造为空闲，普通无关工具仍可执行；控制入口校验原 session/turn/call/job，不凭身份授予权限。
- HXA-248：已获准 detached lifetime 的 Linux Job 可在初次提交后 AUTO 有界等待（最多 15 秒），快任务收取原结果，未完成返回同一原调用句柄。等待模式与 lifetime 正交；后台资格不足的 one-shot 保留原有限执行/取消契约。提交仍经过原 deadline runner 和 execution ownership，等待复用 J1 物理观察通道；释放业务等待不释放实际 Runtime 容量、不重放命令、不续租。DSH 取消累计任务额度门禁不取消 Runtime lease。用户提前释放原 AUTO 等待已由 HXA-248 J2-2 交付；只结束原观察，不停止 Job、不续租或重放，资格及竞争边界见下方 2026-10-09 决定。

### HXA-197 渲染组件与构建兼容

采用 ConnectBot termlib **0.2.1**（固定 tag commit `27e024fccb2d722b47c57f5da1b4da9bca477b68`）作为 Pro 专用显示/输入组件；它不拥有 PTY 或执行许可。Apache-2.0 与 bundled libvterm MIT 文本、归属及修改说明随应用打包，并在终端页面可查看。

`:runtime:terminal-renderer` 从校验过的发布 sources JAR 编译 Kotlin，应用已通过独立设备探针的显式 close 补丁；native 库与资源来自同版本 AAR，不同时打包其原始 classes.jar。构建校验固定 SHA-256，源码只生成到 build 目录。关闭顺序为停止输入/输出生产者、卸载视图、在 callback looper 释放 emulator；依赖版本更新必须复核补丁与制品。

组件要求 compileSdk 37；本次明确升级 compileSdk 至 37、Compose BOM 至 2026.09.00，保持 targetSdk 36 和 minSdk 29。CI 同时保留用于既有兼容探针的 API36 SDK。原生 ABI 为 arm64-v8a/x86_64；16 KiB ELF/ZIP 静态检查和真实 16 KiB 设备运行分别记账。OSC 自动剪贴板、图片及链接自动打开不启用，模型不获得终端输入能力。生产页面验收以 197 任务和证据为准，构建接线不代表验收完成。

当前抽屉开启的手动终端使用应用私有 `workspaces/app/terminal` 目录，不依赖选中会话；文件管理器传入所选本地目录的规范绝对路径，终端在该目录原位启动。系统文档树经现有共享存储权限和目录描述符校验定位到同一本地目录时，提供相同入口；仅有文档 URI 时继续使用原生文档操作。终端 detach/attach 与租期不变，关闭或切换聊天不停止终端，仍受物理容量和运行环境维护约束，不再全局排斥 Agent 任务。

人工“关闭终端”一次操作终止所选 PTY 及其进程树，内部等待退出证明后按原 identity/generation ACK 并释放名额；不要求用户先停止再结算，不影响其他终端/Job，不删除工作区或重发命令。租期、停止意图、缺失 PID、版本号或安装时间本身均不是退出证明。关闭未能确认进程结束时报告未完成，保留原身份以供重试。

覆盖安装后，Android 的原 `:proot` 包更新退出记录、晚于终端创建的 PackageManager 更新时间、同 boot 与一致的 wall/elapsed 时钟共同证明旧物理占用结束，允许显式关闭。API34+ 要求 `REASON_PACKAGE_UPDATED`；API30–33 的旧系统原因还需与安装时刻相符。无系统证据、API29 或时钟不一致时不猜测，仍可由严格递增 boot count 证明设备重启。恢复后原命令结果保持 UNKNOWN，不伪造退出码或恢复 shell 内存。当前 PTY 格式固定为 1，包含明确的更新证明；不保留旧格式兼容读取或通过版本号推测退出，原 origin、CAS 与授权保持。

### HXA-240：FFmpeg 复用 Pro Bash / Job

所有者选择复用既有执行通道，而非独立 `runtime/media` 或五种固定操作。固定 Ready-AV1 仅随 Pro 的 PRoot 模块打包；guest `ffmpeg` / `ffprobe` 用原样 argv 调用 APK 内 Android/Bionic CLI。公开 Android 系统路径与 APK 原生目录的显式 PRoot 映射是 ABI 桥接，不把 Bionic 程序当成 Alpine/musl 包；不新增 Service、JNI 执行器、后台任务引擎或全局锁。

媒体载荷映射到 guest `/data/hilex-media`，匹配 Android linker 的系统 namespace 路由，使平台 sphal/gralloc 能被 MediaCodec 解析。该映射只绑定 APK 原生库和命令目录，不绑定宿主 `/data`、凭据或修改 Android linker 配置。

PRoot 沿用共享 UID、原 Job 进程组、取消、预算、日志和恢复语义。模型选择 FFmpeg 的输入、滤镜与编码策略。原位作业通过 `artifacts` 登记实际文件；按原 session/turn 幂等结算，重试收取不会重新执行命令。

Standard 不因本裁决加入 PRoot/FFmpeg，已有图片与视觉功能不变。编译组件、设备能力、输出文件完整性和媒体任务正确性分别反馈；未经过当前设备验证的 MediaCodec/Bionic-in-PRoot 路径不写成已验收。正式制品继续核对全部依赖、来源许可和 25 MB 增量门槛。

### Job 操作面与类型化结果（HXA-288）

启动、status/await、collect/ACK、cancel 原 Job 和停止等待按共同结果契约收敛，保留各自身份、effect 和生命周期。模型可发现的操作与 UI 观察共享原持久事实，不能凭 toolName/任意 JSON 猜 Job 已完成或已收取。

[HXA-287](../../completion-records/HXA-287.md) 已交付完整 Turn 宿主。[HXA-288](../../completion-records/HXA-288.md) 的原位执行、Job 观察与产物登记已验收；执行角色、视觉披露和请求路径投影的局部评估已结束。原 jobId/executionId 与长期 ExecutionResource/resourceId、实例 generation、当前控制 callId 分开；调用返回、进程退出、输出收尽和结果落盘分别记录。进程退出不是输出 drain/EOF 或 collect/ACK 的完成证明，截断/缺口明确；cancel requested/confirmed 不冒充实际退出。按原身份重启 reconcile，迟到旧实例不改新实例，未知效果不得重发命令，原输出/资源 owner 完成其清理责任。

本任务整理既有 Job 能力，不启用模型写入手动 PTY、不新增持久 Shell 平台。原日志、租期、进程组、物理槽与未知效果保护继续适用；产物 publication 复用现有 Workspace 归属与幂等收取。

### 模型持久终端的后续接入边界

当前手动 PTY 已由 HXA-302 验证实际 R8 输入、页面重建后原实例重连和停止；非调试子进程 exec 前 procfs 暂不可见采用对原未 reap 子进程的有界等待。后续迁移保留该行为，不改变 dumpability、重启命令或把身份不可见当作已退出。它不授予模型输入权限，也不承诺进程死亡后 shell 内存继续存在。

HXA-288 不把 PTY/持久进程生命周期绑定到单次工具调用，也不将所有控制操作建成新 Job。未来模型终端需单独定义创建、输入、读取游标、关闭和人工接管，绑定原实例/generation、Workspace 及当前调用授权；复用 Runtime 能力不继承人工 USER 入口的免逐键审批资格。

输入写者协调只针对具体终端，原资源容量仍有界，不引入全局 Agent/终端锁。当前手动终端和 Job 行为不变，模型输入仍未启用；进程死亡后身份可对账、内存不可假定恢复，后续产品另定租期与失效体验。

### 工作目录、输入与产物（2026-10-17 目标契约）

`bash` 的前台和后台执行均在已授权、支持直接挂载的真实工作区执行。调用前冻结工作区引用，Runtime 复核目录身份；单次命令的嵌套 cwd 不修改会话目录。手动 PTY 的目录独立于聊天。进程死亡后的原 Job 恢复继续按持久事实处理。

文件、命令和终端在支持的工作区共享真实目录。URI-native 消费者直接使用 Provider。PRoot 传输有界日志与显式 `artifacts` 的登记信息，核验后登记原路径。进程取消时已经发生的文件修改保留。

命令按挂载目录中的真实层级访问文件。需要保留原件时可指定不同的输出路径。登记失败沿用原 receipt 收取，保留执行身份和版本检查。

## Alternatives considered

通用持久 shell 替代全部 Job 会破坏身份与结算；仅最终输出不足以支持交互；每个按键做 Tool Approval 无法形成可用终端。

## Consequences

同一主题使用一份有效契约，避免并行实现各自解释权限和生命周期。代价是实现、UI、数据与恢复需要一起验证；accepted 表示决定，不代表相关任务全部完成。

## Verification

按[终端开发计划](../../architecture/terminal.md)分别验收日志、后台 owner、PTY 与多会话。accepted 不代表这些切片全部已交付。

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## Decision history — 2026-10-15

顺序复核落地：Job/长期资源身份及返回、退出、收尽、落盘的判据前置到 286，288 分核心/集成/适配验证取消迟到与恢复；不因此启用模型 PTY 或给普通工具附加 Job。本次仅更新文档任务。

扩展性补充：澄清模型持久终端的未来接缝，人工权限、资源生命周期和每次控制调用分开；HXA-288 仅验证现有资源边界。 本次只更新目标约束，未实现四类后续能力。

将现有 Job 的结果/控制整理纳入 HXA-288；与模型持久终端候选分开，不再把二者混为同一个远期任务。 本轮只更新设计与任务，代码和验收由对应 HXA 记录。

## References

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## Decision history

- 2026-12-06：手动终端直接接收本地目录的规范绝对路径。宿主按当前 Android 权限和允许根检查目录，PRoot 进程启动前再次校验；显式目录缺失或不可用时返回 `WORKSPACE_UNAVAILABLE`。抽屉省略目录，首次需要启动时才创建默认目录。

- 2026-12-06：文件管理器的“打开终端”在这次选中的目录新建 shell，保留其他窗口。页面重建或回到前台时按原窗口身份重连；普通抽屉入口仍可恢复已有终端。容量已满时沿用现有容量提示。VS Code 文件资源管理器也支持从选中文件夹打开集成终端。[VS Code Integrated Terminal](https://code.visualstudio.com/docs/terminal/basics#_terminal-basics)

- 2026-12-09：按用户要求，Alpine 和 Android 提示符均去掉目录与 `$` 之间的空格，保留 `$` 后的输入空格。启动就绪探针同步匹配 `/workspace$ `。
- 2026-12-05：手动 `su` 和 `rish` 的 Android 目录提示符统一加 `host:`，以便在同一 PTY 中辨认宿主环境；退出后恢复 Alpine 提示符。API 36 Pro Debug 实测 Shizuku UID 2000 下的 `host:/ $`、切换目录后的 `host:…/etc/security $` 和退出后的 `/workspace/nested $`；缺少可用 `su` 或 Shizuku 时也返回原终端。API 34 模拟器使用 MagiskSU 30.7 授权 Hilex Pro 后，同一往返测试实测 Android UID 0、真实 TTY 及上述三个提示符；`exit 0` 返回后原 Alpine 进程、目录和导出变量均保留。
- 2026-12-04：人工终端提示符显示当前 shell 工作目录的最后两层，较深路径前加 `…/`，目录后显示 ` $ `。根目录优先于家目录 `~`。新 PTY 须观察到启动目录的实际提示符才就绪。`su` 使用原有前台授权路径；`rish` 使用远端系统环境，仅为交互 shell 指定提示符。依据见 [Bash PROMPT_DIRTRIM](https://www.gnu.org/software/bash/manual/html_node/Bash-Variables.html#index-PROMPT_005fDIRTRIM)、[MagiskSU 的环境设置](https://github.com/topjohnwu/Magisk/blob/v30.7/native/src/core/su/su.cpp#L427-L444) 和 [rish 的参数与环境](https://github.com/RikkaApps/Shizuku-API/blob/5ab1d6f844ca6d24fff691bdaa3bc44c308ce1ca/rish/README.md)。

- 2026-12-03：Advanced 人工终端从普通 PRoot 开始。用户可输入 `su` 调用设备的 Root 管理器，或输入 `rish` 进入 Shizuku 系统 shell，`exit` 或 Ctrl-D 返回原 shell 和工作目录。系统授权归 Helix 应用，其他进程保持各自当前身份，QuickJS 沿用 isolated UID。子 shell 使用 Android 环境与实际 UID，授权拒绝、工具缺失或服务断开时显示实际错误，原命令不会自动重试。既有工具调用审批、单写者和终端恢复规则继续适用。Termux 在 PTY 中运行设备提供的 `su`，Shizuku 的 rish 支持 PTY 和窗口变化；其公开接口没有用旧会话 ID 重连已失联远端 shell 的保证，部分信号退出映射为 0。外层 `$?` 记录本地加载器状态：API 36 上的官方 Shizuku 13.6.0 加载器在子 shell 主动 `exit 37` 后也返回 0。需要命令状态时应在 Android 子 shell 内读取，操作效果须另行核对。[Termux PTY](https://github.com/termux/termux-app/blob/8629e632fcb95da272221be327db653fb24befe9/terminal-emulator/src/main/jni/termux.c) · [rish 环境与终端](https://github.com/RikkaApps/Shizuku-API/blob/5ab1d6f844ca6d24fff691bdaa3bc44c308ce1ca/rish/README.md) · [rish 退出处理](https://github.com/RikkaApps/Shizuku-API/blob/5ab1d6f844ca6d24fff691bdaa3bc44c308ce1ca/rish/src/main/cpp/rikka_rish_RishHost.cpp#L255-L279)

- 2026-10-27：PLC110 覆盖安装后实测，运行制品字节未变，仅 URL/来源元数据更新却触发 `UPDATE_REQUIRED`。安装可用性按 schema、ABI、组件集合、版本、大小、哈希及包清单判定；来源与许可仍保留在原安装凭据及当前随包说明中，不改写旧凭据，不因来源说明变化重装环境。实际文件检查和制品变化更新要求保留。旧内部格式残留用经验证的一次性外部转换处理，不添加 App 兼容读取链；后续所有者批准统一旧状态重置：启动只检测，明确确认后处理主库与不兼容插件/终端控制文件；确认前再次核实运行进程与文件身份，无法证明旧执行退出时保留记录并要求重启核查，不删除 Linux 环境或共享内容。实现与设备验收分别记录，不以检测页出现代替实际重置验证。

- 2026-10-22：将产物发布说明明确限定到显式 snapshot，原位模式仍只登记原文件引用；移除正文中过时的“设备验收仍待”状态，以当前有界证据表达范围，不改变执行和授权契约。

- 2026-10-21：Owner 进一步明确默认真实工作区原位执行，取消 Job 默认工作副本与文件回传。按现有私有 PRoot 进程、目录解析和身份验证接线，保留显式快照；新增原路径产物登记及日志/元数据传输。协议版本随两端同步升级，不以主机编译冒充设备验收，不新增 SAF POSIX 仿真或自动写回。

- 2026-10-21：Owner 要求简化 PRoot 结果归档。当前快照 Job 只归档显式 `output/` 产物、既有 `result.txt` 输出和有界 stdout/stderr，不再回传全部输入副本及中间文件；拒绝产物符号链接。ZIP 保留为内部完整性校验与原作业恢复传输载体，普通产物仍按原格式独立发布，模型仍直接收到文本和文件引用。这不切换当前快照后端、不自动回写源文件，也不重跑命令补结果；真实工作区原位迁移继续按既有联合验收完成。

- 2026-10-19，容量取舍：Owner 要求评审两个手动终端及疑似两 Job 限制。源码确认手动绑定固定 2，工具 Scheduler 默认 2，PRoot Job 已有全局 4 槽且没有另设每会话 2 限额。采用现有四 worker 上限按 CPU 准入、资源压力降至一；手动终端单类最多四、Job 最多四，合计保持旧 4+2 的六槽预算。预留/实际退出边界、UNKNOWN、原身份 ACK/CAS 和环境维护保护保留；已证明退出的历史不再占新建名额。参考 VS Code 独立多终端和 Android MemoryInfo/热状态，四核模拟器不能证明物理手机容量或长稳；不声称竞品无限并发。

- 2026-10-19：Owner 将默认真实工作区原位、按消费者能力物化、独立终端和双路径验收纳入 286/287/288；当前快照 Job 保持至完整实现，近期小优化不提前切执行后端，工作区规则归原 WORKSPACE-004 第 9 节。

- 2026-10-19：Owner 要求说明后台保留、聊天 Job 与手动终端的关系及起始目录，并继续压缩顶部占用。采用单行导航/终端选择/键盘/关闭/更多，普通目录和阶段移入按需信息，异常状态直接可见；“新建终端”随终端选择展开，不再为两个终端常驻第二行。参考 [VS Code 终端管理](https://code.visualstudio.com/docs/terminal/basics)、[Android app bar](https://developer.android.com/develop/ui/compose/components/app-bars) 和 [48dp 触控规范](https://developer.android.com/develop/ui/compose/accessibility/api-defaults)，采用移动端单行信息层次和完整触控区，没有复制参考源码。帮助明确返回只 detach、关闭结束所选进程树（包括 `&` 后台子进程）、租期/空闲限制和 `cd` 与创建映射的区别；聊天 Job 身份和输入副本保持独立。布局调整不新增永久后台任务、模型 PTY 或自动续期。

- 2026-10-19 追加：Owner 报告手机覆盖安装后终端 UNKNOWN/无法新建，并明确关闭应一次终止终端中的全部进程。日常 API36 ARM64 相同版本/签名覆盖安装已复现；修复在原 PTY 生命周期中增加上述包更新证明和单步关闭，拒绝将失败 ATTACH 当只读连接，保留丢失 START 回执的原身份。Android 退出原因与更新流程参考 [ApplicationExitInfo](https://developer.android.com/reference/android/app/ApplicationExitInfo) 和 [AOSP InstallPackageHelper](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/services/core/java/com/android/server/pm/InstallPackageHelper.java)；没有复制上游代码或新增执行域。设备复现不外推手机/OEM 通过，修复验收单列。

- 2026-10-19：Owner 再次要求手动终端独立于聊天。源码核对侧栏入口不传聊天 ID，默认目录与 PTY 身份已独立，关闭/切换聊天不结束终端；本轮将 UI 的“启动/停止会话”和“结算并关闭”改为终端操作名称，帮助明确无需创建或选择聊天，并纠正架构页残留的旧启动步骤。没有新增模型 PTY、改变人工入口授权、Advanced 限制、租期或进程恢复语义；源码核对不作为新设备验收。

- 2026-10-17，HXA-304：真实模型验收发现 `job.collect` 只返回结算/产物元数据，模型无法读取已成功作业的标准输出。收取原已验证归档后返回有界 stdout/stderr（每流 4096 字符）及 available/truncated 标志，读取失败不伪造空输出；重复 collect 读取原本地归档，不重跑、不重复导入。没有 `output/` 产物时不提供不存在的 artifactDirectory。原授权、receipt、结算与 ACK 顺序保持；类型化结果终态仍由 288 继续替换。

- 2026-10-17，原则澄清：近期先展示实际映射、不切 Job 默认模式只是该补丁范围。重构按当前任务语义与扩展性重新选择 live/snapshot 及实现，不以旧输入命名、存储或默认行为作为兼容要求；每条替换路径验证后删除旧实现。

- 2026-10-17：按 Owner 目录研究区分 live PTY、snapshot Job、cwd 与产物/回写；由 286/287/288 完整路径迁移并验证源变化、旧实例、重复 collect 和发布后通知失败。本次仅规划，不继承已有手动 PTY/R8 证据为新映射通过。

- 2026-10-16：Owner 要求复核后续重构。将 HXA-302 手动 PTY/R8 修复纳入现有基线，288 迁完成/退出/输出/持久语义而不重做终端；模型 PTY 和常驻 stdio 仍需具体场景、输入/流式通道/账号/生命周期验收，不随资源接口自动启用。当前同 UID 私有进程约束保持，不新增执行域或虚构凭据隔离。

- 2026-10-16，HXA-302：人工打开终端页面即查询并连接保留实例，仅首次进入且无保留实例时启动。后台返回和旋转不重复启动；UNKNOWN、待结算及启动失败保留显式处理入口。菜单收纳帮助、运行环境、刷新与停止，实际 PTY 身份、租期、容量、单写者和模型未启用边界不变。

- 2026-10-09，HXA-248 J2-2：用户后台释放只对仍在 AUTO 原启动观察中的已批准 detached Job 可用；在原 Binding 检查后停止该观察，不停止其他 jobs_await，不取消进程，不续期或重放。UI 资格来自持久调用与当前观察注册的联合提示，服务仍复核；进程死亡不由 UI 布尔值恢复观察。

- 2026-10-09，HXA-248：所有者授权按竞品对照继续 J2-1→J2-2、模拟器/真实模型验证及逐任务提交。接受上述同身份 AUTO 等待契约；固定 Codex 源码和 Claude Code 文档的采用点/Android 取舍见 HXA-248，不复制参考代码。接受设计不等于实现和设备验收已完成。

- 2026-10-04：修复所有者报告的 guest FFmpeg linker/ICU 启动失败：直接映射可读的 `/linkerconfig/ld.config.txt`，不以其目录的可访问性为前提；只在媒体包装脚本内设置固定的 APK 与 ICU APEX 库搜索路径。仍复用原 Job/PTY、原样转发参数，不改 RootFS、不复制平台库、不新增执行域。

- 2026-10-02：按所有者“复用高级版已有的 Bash／Linux Job”裁决，HXA-240 撤回未验收的独立媒体运行时接线，采用既有 PRoot 内 Bionic CLI 桥；生产状态以 HXA-240 当前证据为准，历史 Ready/Plus 设备记录不是本桥接的验收。

- 2026-10-02 复核：终态记录可能先于物理进程/输出泵清理，前台服务必须等该 Job 的物理槽结束才撤销；不能把 `state.isTerminal` 单独当作退出证明。并发 cold bind 的 Runner 构造保持单例。两项只维护运行稳定性，不恢复用户结果锁。

- 2026-10-02：按所有者新裁决取消终端/Job 全局排他与业务结果锁；应用身份集合、per-execution 控制、PRoot 四槽与多 admission 前台服务共同接线。日志四路独立排空；环境修复仍排除使用该 Runtime 的进程，单 PTY 写者和原生 QuickJS 单实例协调保留。旧 v1 身份读取后原样保留而非清锁；设备与实际容量测量按 HXA-238 单独验收。后文 2026-10-01 的全局互斥说明是历史决定，不再是当前行为。

- 2026-10-01：HXA-236 后续实施以实际可信观察 executor 的 Dispatcher 证据驱动进展判断，不用名称白名单；观测时间变化不是进展，健康等待仍告警并受原 lease/预算控制。未知、来源失败与终态重复查询不获得无限等待豁免。观察/终态/结算及 qualified disposition 事实沿原存储事务保存，旧回包不将 UNKNOWN 处置改成成功。
- 2026-10-01：所有者反馈 v0.0.4 JS/Bash EXECUTION_BUSY，确认手动终端 START 前连接异常遗留持久准入。仅在原活跃启动许可内且能证明尚未提交时，按精确 owner/generation 回滚保留及 binding；START 回执未知保持占用。活跃/待结算手动终端与代码执行继续互斥，升级不凭旧 UI 缺记录强制清除未知 owner；[缺陷证据](../../bug-fixes/2026-10-01-execution-busy-pre-submit.md)。

- 2026-10-01：HXA-237 按所有者要求将静态说明/组件许可证收进帮助，实时错误/只读/执行状态保留；可写连接点击正文显示 IME、显式收起，并增加终端原生方向/编辑键与有界符号输入。developer 内置未修改 Inconsolata Regular（OFL-1.1），固定上游提交与 SHA，许可证随帮助入口可见。不改变手动 USER 输入权限、原执行身份/租期，不因帮助关闭或软键盘隐藏停止终端。

- 2026-10-01：HXA-236/J1 的任务操作面采用一个有界查询槽与一个有界控制槽；查询/刷新等待不阻塞用户停止等待或取消原任务，取消与收取等控制仍互斥。晚到查询只释放自己的观察槽，不覆盖更新的控制回执。逻辑超时不释放未退出的物理 IPC，停止等待不等于停止执行；不新增第二执行管线。

- 2026-09-30 提交后复审修复：前台 Job 的 Stop 在轮询/查询中断时也要投递给原任务；纯观察预算耗尽不是用户取消。取消回执只说明投递/观察事实，未证明退出不释放 owner。Process 创建成功后即进入清理所有权，不等待 PID、日志线程或 watchdog 成功；任何后续初始化失败仍等待真实退出。未知效果与物理退出分别保留，主机反例不代替设备进程故障验收。

- 2026-09-30 Runtime 矩阵修复：同步前台 Job 的底层执行也可超过客户端等待，提交前同样保存原物理 owner。取消/超时/ORPHANED 不自动释放；完整身份匹配的有效终态或可信更新 boot count 仅用于证明旧物理占用结束，不宣告任务成功。损坏日志不等同 never submitted；输入传输使用现有归档上限。PTY 连接为一次性交付，拒绝/中断释放注册、迟到 callback 不复活连接。验收见[故障矩阵](../../evidence/development/runtime-fault-matrix-2026-09-30.md)。

- 2026-09-29：所有者要求终端独立于聊天；抽屉启动目录改为独立目录，显式目录入口保留原语义。

- 2026-10-21：Owner 要求不可恢复的旧终端有重置出口，并明确只限终端数据，禁止清除全应用数据。首次进入遇到不可连接的旧 shell 且有容量时创建独立空白 shell，不重放旧命令；重进不重试不确定的自动启动。清空显示只重建解析器并保留游标，不改 shell history/审计。停止并关闭先确认，再按原身份 STOP → 停止证明 → ACK/释放。显式“停止并重置所有终端”停止捕获到的旧会话，只移除有证明的入口并在全部结束后启动空白 shell；不能证明时明确重置未完成并保留原身份。聊天、账号、Provider、模型及工作区不删除，必要执行凭据保留。不调用系统全应用清除 API。

- 2026-10-21 追加恢复边界：日志缺失的原终端先持久记录精确 execution/generation 与当前系统启动次数；严格更晚的设备启动后，且原日志仍 NOT_FOUND，才可释放原宿主绑定并保留独立恢复凭据，结果仍 UNKNOWN，不伪造 Runtime ACK。首次观察已经在重启之后还需后续一次重启，读取不到启动次数时不猜测。开启终端时会自动回收有证明的旧绑定，避免只提供文档建议。维护页另有“删除并重新准备”，沿原停止证明与共享维护准入，只重建 `filesDir/runtime`（展开环境、环境内软件/文件及未收取 Job 结果），保留目录外的数据。未知占满时先观察/刷新、由用户重启设备，再打开终端按启动证明恢复；同一开机内不能可靠停止的身份不靠删除元数据冒充重置成功，也不擅自清除其他数据。正常新建不要求重建环境。本轮只主机验证，不执行清除或设备操作。

- 2026-10-21：Owner 授权补齐失败终态日志。已有归档与原 Job 证据路径支持失败/取消的有捕获终态，只登记内部证据，不把失败输出发布为成功文件；同会话 `code_linux_job_read_log` 复用既有实时日志分页与持久归档，读取不启动/重放/ACK，预览 EOF 与业务终态分开。关键词全局搜索不在本轮。

- 2026-10-26：Owner 多次报告手动终端无法打开，要求旧结果任何状态均不阻止新建。移除 UI 历史计数门禁、宿主固定槽与启动前旧状态清理依赖、Runtime 历史活跃计数及后台 Job 恢复前置。原身份和未知事实保留，物理容量仍由实际 Runtime 控制。删除无效的“刷新／停止并重置全部”恢复入口；保留所选终端关闭、重连和运行环境维护。失败后的单一新建入口使用新身份并核实实际 Shell 提示符；不强杀旧终端或自动清 Linux 数据。PLC110 当前未连接，真机根因及有效恢复仍须日志和实测，模拟器结果不外推。

- 2026-10-27：Owner 明确手动终端不展示已停止历史。确认物理退出（`canSettle`）后关闭对应 UI 页／列表项；优先切回仍运行的终端，没有可用项则显示新建入口，不自动创建。STOPPING 与未确认的 UNKNOWN 保留原身份，不能靠隐藏冒充进程退出。此展示关闭不自动 ACK／删除 Runtime 记录，不删除 Agent 执行审计或工作区；必要生命周期事实留在原存储。新建使用独立 identity／PTY／shell，持久显示编号继续递增，仅工作目录可共用。所选“停止并关闭”仍需确认实际退出；返回界面不终止运行 shell。此前有关已停止历史页及 UI 关闭自动结算的描述不再作为当前交互。

### 2026-10-27 — Four reusable manual windows

Owner revised the earlier monotonic display numbering decision. Manual terminal names are reusable slots 1–4, independent of execution UUID/generation and PTY/process identity. Closing or confirmed exit releases the display slot; assigning the same number never attaches an earlier execution. The existing runtime atomic physical admission remains authoritative, including cancellation and process-exit accounting.

The manual window list is not an execution-history viewer. A retained host identity without a recoverable runtime PTY is not presented as an unusable UNKNOWN window; the identity and original outcome remain private control facts. Known starting/running/stopping sessions retain their slot while physically active. Explicit close stops the exact known session; losing its runtime record permits detaching the unusable window, not declaring exit proof or killing a guessed PID. No database reset, compatibility reader, or identity deletion is required. Workspace deletion and reconciliation continue to use retained control facts rather than the window list.

### 2026-12-01 — Fresh terminal creation during history recovery

A verified START identifies the new shell even if refreshing another window subsequently fails. Unreadable display numbers are rebuilt from connectable sessions. A malformed shared admission file is recovered on the next identity update using the [private storage recovery contract](../platform/003-storage-encoding.md). The runtime still decides whether it has a physical slot for START. Retained history alone cannot consume that slot.

### 2026-10-27 — Reclaim proven-ended manual terminal state

Manual windows are transient command surfaces, not permanent result archives. Reclaim only the exact manual owner whose Runtime proves process-tree exit, never-started, reboot, or package replacement. Missing PID, elapsed time, display number and UNKNOWN alone do not authorize deletion. Existing reboot evidence can settle a missing journal; unproven identities remain private and do not become dead windows.

When views detach or manual sessions are refreshed, persist a short retry entry, acknowledge the original stopped identity with no remaining writer or observer views, release exact host ownership, remove the session's temporary tree and journal, and remove the empty owner file and retry entry. Keep acknowledgement until host settlement; a failed or interrupted step retries idempotently. A deterministic metadata quarantine resumes interrupted deletion without accepting a new generation. Read-only views have their own detach/death tokens without input rights. Existing explicit settlement remains distinct from automatic, reader-aware reclamation.

Deletion uses fd-relative no-follow operations in the existing private Runtime native library; host tests compile that same source on macOS/Linux. It is limited to `terminal-sessions/<id>.pty`, its reclamation staging file, the matching empty manual owner, and `runtime/inst_*/tmp/pty-<id>` for that proven identity. Preserve workspaces, shared documents, shell home/history, runtime installations and all Agent Job results/audit. No broad temporary-directory sweep, process kill, migration or additional user controls. Reclamation failures are internal logs, not a failed new-window admission.

### 2026-10-27 — Agent outstanding-result budget and transient cleanup

Separate physical execution capacity, outstanding execution/results and short-lived reconciliation receipts. The existing 128-entry/1 MiB outstanding budget includes pending/running jobs, unresolved ORPHANED outcomes and unread unexpired results. Collected receipts and evidence-expired markers retain identity without consuming that budget; do not raise physical or journal limits to compensate for history. Collected receipts expire after seven days; uncollected evidence expires after thirty days, followed by a seven-day expired-identity window. Unknown outcomes and physically running executions are not age-evicted.

After actual process exit, remove only launch scratch (`input.zip`, `tmp`, `proc.txt`, interrupted record staging); keep output archives and execution identity until collection/retention permits removal. Restart admission retries eligible cleanup. Complete payload removal before stamping reconciliation or expiry; failures retain retryable facts and are logged internally. Result descriptor acquisition shares the journal lock with cleanup; an already-open descriptor remains readable after unlink. This does not remove host-persisted results, Room audit, workspaces or shell history, replay commands, or treat PID absence as exit proof. ORPHANED acknowledgement cannot authorize payload deletion.

- 2026-10-27 device refinement: a capacity-refused manual start can leave an empty control header without an execution identity. Entry/reclamation removes only that exact empty header, including its interrupted native quarantine; an occupied or changed identity remains untouched. This is transient allocation cleanup, not deletion of execution audit or a new compatibility path.

### Decision history — 2026-10-31：按能力原位访问

Owner 明确选择真实路径直通、SAF 原生文件访问优先，复制/同步不是默认前置。
复用 `/workspace` bind；主应用按当前启用根与冻结目录双重检查，前台/后台 Job 在实际提交前重验原路径、
目录身份和权限；Runtime 另验可访问根和真实目录读取，绝不从文档 URI 猜真实路径。
文件页仅为 PATH 来源提供终端入口，不再把所有 `ws-`（包含 SAF）都当作本地目录。

URI-only 的只读命令 RPC 仅在隔离实验中验证；不注册生产工具或开放永久 Broker，不假装为目录挂载。
DocumentsContract 不保证独占创建、原子替换 rename、锁等 Git 所需语义，透明桥接仍需独立的 native/文件系统方案，
不采用 root/FUSE/SELinux 变更或默认全目录镜像。细节见[原位契约](../../development/proot-in-place-execution.md)。

### Decision history — 2026-11-01：源码原位与可选私有构建输出

真实路径按用户已有系统权限和明确选择解析，包含平台报告且实际可访问的存储卷；不凭 URI 或路径名字扩大 OS 权限。
共享存储不承诺执行位/符号链接/锁等完整 POSIX。沿现有 PRoot 工具链和私有临时目录提供
`HELIX_BUILD_DIR=/tmp/helix-build`、`XDG_CACHE_HOME=/tmp/helix-cache`、`TMPDIR=/tmp` 默认值，
调用者可显式选择 out-of-tree 构建输出；不改项目配置、不自动迁移依赖、不默认同步或复制源码。
任务输出目录属于本次私有临时目录，终端属于当前私有终端目录；不保证永久保留，产物需走显式保留/发布流程。
例如支持该模式的 CMake 可用 `cmake -S /workspace -B "$HELIX_BUILD_DIR"`；不据此宣称所有构建系统兼容。

运行中的有界日志缓冲放在私有非备份目录，避免系统清理 cache 时丢失正在消费的预览；仍遵循原有四任务/总计16 MiB限制，Runtime 重启使预览代际失效，持久输出仍以结果存储为准。测试必需的归档/恢复状态同样不放可随时回收的 cache。

## Decision history — 2026-11-01：Python/Node 任务工具桥与脚本资源

Owner 明确授权在现有运行器上补脚本统一工具调用，不替换 PRoot、Jobs 或真实工作区。当时要求用户开关与逐次选择同时满足（2026-11-30 移除逐次选择），此时，按次随机 abstract Unix socket/proof 只通过瞬时 IPC/环境传入；不进 Job 记录、fingerprint、日志或模型参数。接受同 UID 且属于原 Job PID/startTicks/进程树的 socket peer，原进程身份不可读时仅有界等待，不重新启动。Python `import hilex; hilex.call(name,args)` 与 Node `import {call} from 'hilex'` 进入同一网关；SDK 不重试，传输中断按结果未知处理。Node abstract socket 的官方适配依据见 [net IPC](https://nodejs.org/api/net.html#ipc-support)。stdout/stderr 在实时与归档之前跨块过滤完整 proof 和截断前缀，原始输出预算与持续 drain/进程组停止不变。

前台桥随原调用结束关闭；后台 Job 只能在原 Turn 活跃、原持久 Job 未终结及批准 deadline 内保留，不能借短提交调用结束扩大权限或跨任务恢复。主进程/Runtime 重启不恢复临时能力，也不重放未确认请求。PRoot 与应用共享 UID，不声称强凭据隔离。Skill 仅将经固定 tree hash 校验的脚本资源暂存到 Job `/tmp/skill`，仍在用户选定的真实工作区执行，源资源无写回。stdin/日志/产物沿原运行器交付，不新增第二套任务循环。

## Decision history — 2026-11-12：媒体 linker namespace

HXA-240 API36 实测暴露 `/opt` guest 路径缺少 Android sphal namespace；媒体 guest 根改为 `/data/helix-media`，仍只绑定本 APK 载荷，不扩大宿主数据映射。字体选择与 MediaCodec 模式必须验证实际帧，不能仅依赖进程退出码。

## Decision history — 2026-11-12：同步 MediaCodec 生命周期修复

固定 FFmpeg 9.0.2 载荷增加可复建、逐文件 SHA 绑定的窄补丁：不再为 global-header 先发 dummy EOS 后 flush encoder。Android 仅定义 decoder flush，真实编码包及原 extradata BSF 保留配置数据。同步模式仍执行同步 API，未通过改成 async 或弱化输出验证掩盖失败。原始源码树保持不变，补丁树独立校验，制品身份锁显式更新，LGPL/组件/ABI/25MB门槛不变。

## Decision history — 2026-11-23：永久删除会话时终止独立后台 Job

普通 Turn 结束后，独立 PRoot Job 继续使用原会话、Turn 和工具调用绑定。永久删除该会话时，宿主按原执行身份查找仍受管的 Job，通过原 Runtime 请求停止并核实退出，之后才擦除绑定。若仍在退出、无法确认身份或无法证明进程已退出，保留会话及原绑定供重试。删除期间新进入的 Turn 须重新检查。此过程不依赖 Goal、提醒或当前工作目录。归档不触发清理。

[Hermes Agent 的会话关闭](https://github.com/NousResearch/hermes-agent/blob/76d832d3857551a029c4b39c23945eb47c16fe5b/run_agent.py#L4299-L4326)按会话筛选已登记进程；[Codex 的进程管理器](https://github.com/openai/codex/blob/ccf9be8cc458bd6b8336fe84d68d8893f2691a5e/codex-rs/core/src/unified_exec/process_manager.rs#L1797-L1813)终止所属命令。这两个关闭入口均无逐项确认物理退出的保证。Helix 的额外核验沿用自身 Runtime 契约，因为永久删除会擦除日后核对退出所需的绑定。

## Decision history — 2026-11-26：Developer PRoot 日志续读

`code_linux_job_read_log` 首页省略 `cursor`，仅在还有下一页时返回 `nextCursor`。每次续读重新验证同会话原调用与 Job 绑定，并按请求读取所选日志。游标校验覆盖原 `logRef`、saved/live 来源、stdout/stderr 流、当前脱敏文本的 SHA-256 和下一页 Unicode 码点位置。相同快照可重复读取同一页；日志增长、流或来源切换、位置不符时拒绝拼接，调用者可选择从首页重读。读取操作保持只读和原有授权边界。该选择参考 [MCP 分页](https://modelcontextprotocol.io/specification/2025-11-25/server/utilities/pagination) 的不透明续页契约，内容版本按本地实际可见的日志计算。

## Decision history — 2026-11-27：移除 Linux Job 快照模式

Owner 要求同步和后台 Linux Job 只在获准工作区原位执行。保留原件可另存结果，附件导入单独调研。[Claude Code 工作区写入](https://code.claude.com/docs/en/sandboxing) · [Codex CLI 工作目录](https://learn.chatgpt.com/docs/developer-commands?surface=cli)

## Decision history — 2026-11-28：模型以一条 shell 字符串启动 Linux 命令

同步入口（当时注册为 `code_linux_run`，对模型公开为 `bash`）和后台入口 `code_linux_job_start` 统一采用必填 `script`。普通程序与含展开、替换或管道的命令均以原字符串传给 `/bin/sh -c`。审批展示待执行的完整命令。运行时内部需要直接启动程序的调用方可继续传类型化参数数组。后台租期、取消与收取沿用原 Job 身份。

Claude Agent SDK、OpenCode 和 Gemini CLI 的 shell 工具均接受单字符串，Codex Rust 按配置选择 shell 字符串或直接参数数组。内置模型对照中，统一字段和说明的候选在两道展开题中首次执行正确 6/6，双字段及增加并排示例的两组均为 0/6。逐题数据与版本化源码见 [HXA-288](../../completion-records/HXA-288.md#linux-命令输入的模型对照2026-11-28)。

## Decision history — 2026-11-28

### 命令启动、等待与恢复

前台超时、后台租期和 AUTO 等待窗口按审批时相同的规则读取显式数值。启动前先打开所需文件描述符，占用被拒时退回租期。Binder 客户端可确认命令尚未提交时结算占用；提交结果未知时保留原执行身份与占用，等待可核实的终态。`ORPHANED` 向恢复层报告 `Unknown`。AUTO 在等待窗口内完成时，启动回执须同时容纳收取结果与等待状态字段。

### 同步 Linux 工具的规范名

同步 Linux 命令的唯一工具 ID 为 `bash`。工具目录、模型请求、权限规则、审批、执行与新调用记录共用此名，移除 `code_linux_run` 的注册和别名转发。这样模型从目录发现的名称与用户在审批和审计中看到的名称一致。后台工具 `code_linux_job_start` 继续按原调用身份观察与收取，两种入口都要求 `script`，由 `/bin/sh -c` 执行。

OpenCode v1.2.0 用 `Tool.define("bash", …)` 定义内置工具，将 `BashTool` 注册到工具目录，再以 `tools[item.id]` 组装模型工具表。这为注册 ID 与模型工具名共用 `bash` 提供了同层先例。Helix 的执行 shell、审批与 Job 生命周期由本 ADR 规定。[工具定义](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/tool/bash.ts#L55) · [注册目录](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/tool/registry.ts#L101) · [模型工具表](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/session/prompt.ts#L777-L782)

## Decision history — 2026-11-30：任务内脚本按需请求工具

`bash`、`code_linux_job_start` 与 `skills_run` 移除模型侧的工具桥参数。宿主按用户开关与原任务身份提供入口，子调用继续经过 Dispatcher 的权限、审批与审计流程。独立手动终端没有原会话调用身份。官方先例及授权边界见 [QuickJS ADR](003-quickjs.md)。

## Decision history — 2026-11-30：后台 Linux Job 区分运行器失败与命令退出

[Claude Code Bash](https://code.claude.com/docs/en/tools-reference#bash-tool) 按命令及其退出码解释结果，并可在后台继续运行；公开文档未规定启动失败的结构化字段。[Hermes terminal](https://github.com/NousResearch/hermes-agent/blob/76d832d3857551a029c4b39c23945eb47c16fe5b/tools/terminal_tool.py#L3218-L3225) 单独返回后台启动错误，而[进程观察器](https://github.com/NousResearch/hermes-agent/blob/76d832d3857551a029c4b39c23945eb47c16fe5b/tools/process_registry.py#L1426-L1435) 读取实际子进程的 returncode。Helix 采用这一区分，不沿用异常文字或 `-1` 哨兵。

运行器在产生 `FAILED` 的分支将已知事实作为闭集 `failureReason` 与终态一起原子写入 journal 并纳入 `terminalCommit`：执行器拒绝、loader 不可用、启动进程失败、不能确认子进程 PID、其余生命周期异常。最后一类仅说明运行器异常，不说明命令是否已启动。AUTO start 完成时复用 collect 的同一结果；观察到已知终态的后台提交也引用原记录。没有实测退出码就保留 `exitCode: null`；无原因的记录不推断，不把取消、超时或 ORPHANED 改写成启动失败，不向模型返回异常正文、路径或堆栈。

## Decision history — 2026-12-04：Advanced Android 系统 shell

同步 `bash`、后台 Job 与人工终端在启动 PRoot 时独立绑定 `/system`、`/apex`。在设备上可访问时加入 `/vendor`、`/product`、`/system_ext`、`/odm` 与 `/linkerconfig/ld.config.txt`。两项必需目录缺失会使启动失败。媒体组件仅提供自己的库和命令目录。保留 guest PATH 和原位 `/workspace`，单个 Android 命令可用绝对路径，多条命令可用 `PATH=/system/bin /system/bin/sh -c 'getprop ro.product.model'`。子进程使用应用 UID，Android 的权限和 SELinux 继续决定每项命令的结果。人工 `su`、`rish` 的单独授权仍见上文。

Termux PRoot-Distro 默认按设备路径可访问性绑定 Android 系统目录，isolated/minimal 模式收窄绑定。Helix 采用其中系统分区和 linker 配置的做法，用户文件继续经当前工作区映射，无需绑定整个 `/data` 或外部存储。Android 为每个应用分配 UID，运行原生可执行文件也受应用沙箱约束。[Termux PRoot-Distro 固定版本](https://github.com/termux/proot-distro/blob/97fca3bf73e4ffcb96ee7b4e25dc6560d95bdf72/README.md#L802-L844) · [Android 应用沙箱](https://source.android.com/docs/security/app-sandbox)

设备验收通过 Advanced Debug 的 `LinuxRunToolE2eDeviceTest.anApprovedLinuxCallEditsTheOriginalAndRegistersTheVerifiedResult`。API 29 与 API 36 均通过同步 `bash` 启动系统 shell，核对工作目录、应用 UID 和 Android API 报告的型号。API 36 在单独移除 `libhelix_ffmpeg.so` 并重新签名的测试包上通过同一用例。API 36 Advanced Debug 另通过 `ProotMediaJobDeviceTest` 和 `ProotMediaTerminalDeviceTest`，分别从后台 Job 和人工 PTY 核对同一工作目录、应用 UID 和型号。后台 Job 将 PCM 转为 FLAC 并解码比对，连续两次收集均得到三个已注册产物；人工终端将 `输入.wav` 转为 `输出.flac`，通过 ffprobe 检查编码和采样率。

## Decision history — 2026-12-04：终端运行环境单页维护

Owner 决定从终端菜单及能力页直接进入同一 Hilex 风格的私有维护页。打开页面读取安装事实；健康时隐藏次要操作。更新和修复复用现有安装机制，用户可从更多菜单移除环境以释放空间。恢复安装标记需复验目标身份并持有维护与安装锁；无法确认可用安装时才提供破坏性重置。重置、移除分别说明立即重建与延后准备的后果。终端历史记录不触发安装维护。

## Decision history — 2026-12-05：Linux 命令与手动终端共用手机路径

手动 PTY、同步 `bash` 和后台 Linux Job 保留各自启动时绑定的 `/workspace`。对于已获 Android 访问权且实际挂载的主共享存储，使用 `/sdcard` 和系统报告的当前用户卷路径指向同一原件，不写死用户编号，不限于 Download，不导入或自动回写副本。其他卷没有 `/sdcard` 别名；URI-only 资源仍使用原生文档操作。重连不改变旧执行身份或目录。普通终端不为访问共享文件启动 `su` 或 Shizuku。

路径命名参考 [Operit 的同卷双路径绑定](https://github.com/AAswordman/OperitTerminalCore/blob/e4646680663789002b43bbfffa6e69e65c35e614/src/main/java/com/ai/assistance/operit/terminal/provider/filesystem/FileSystemProvider.kt#L24-L42)；[Mika](https://github.com/wangzan101/Mika/blob/15f863d306d2f897bb3c451539b2ccaeb2e74553/app/src/main/java/com/wangzan101/mika/cap/sandbox/ProcRunner.kt#L35-L70) 则绑定工作区，不默认暴露整卷。Hilex 选择兼顾原位编辑与可粘贴路径，但不将 PRoot 映射当作权限隔离：复用现有 Android 共享存储授权；Agent 调用仍经现有 Dispatcher、Policy 与审批，不可可靠执行限制时拒绝。不新增存储批准、包安装专用工具、自动提权或第二套软件源。安装依赖属于有持久副作用的普通 Linux 命令，成功与否应通过命令结果及后续实际使用核验。

内置 Alpine 的 `/etc/resolv.conf` 在可复现归档中为空，musl 不会自动使用 Android 解析器。新 shell/Job 在普通活动网络上按 Android 报告的 DNS 地址生成当次绑定，不写入 RootFS 或覆盖用户配置。网络配置在启动时取样，切换网络后新执行重新读取。活动 Private DNS 或 VPN 不自动投射明文 DNS，不声称支持该条件下的透明解析。仓库继续使用发行版签名与 HTTPS 验证。

设备验收使用 Pro Debug。API 29 和 36 的手动终端重连、同步 `bash` 与后台 Job 均通过两个名称原位修改同一文件的检查。撤销权限后两个系统均拒绝新 shell 读取，API 29 还验证仅授读权时可读且写入失败。API 36 普通网络中，真实 Agent 确认 `figlet` 缺失后使用默认 Alpine 官方仓库安装；首次同步命令拉索引超时，重新检查包状态后安装 `figlet-2.2.5-r3` 返回 0，独立执行和下一轮复用均返回 0。`apk` 报告两项目录权限更新错误，验收仅覆盖此包实际使用。

## Decision history — 2026-12-05：Alpine 默认模拟 root 身份

手动终端、同步 `bash` 和后台 Linux Job 在启动 Alpine 时统一传 `-0`。Alpine 安装脚本据此可以创建 guest 用户并处理发行包的目录元数据。通过 PRoot 启动的 `id -u`（包括 Android 的 `id`）可显示 0；宿主内核仍以应用 UID 执行，Android 文件授权和 Agent 会话策略仍决定访问边界。人工终端的 `su`、`rish` 继续走原生桥和各自授权。模拟的 guest 账号和所有者不构成用户间隔离，也不保证每个发行包的服务管理或权限语义。

Mika 的 [ProcRunner](https://github.com/wangzan101/Mika/blob/15f863d306d2f897bb3c451539b2ccaeb2e74553/app/src/main/java/com/wangzan101/mika/cap/sandbox/ProcRunner.kt#L45-L60) 和 Operit 的 [TerminalManager](https://github.com/AAswordman/OperitTerminalCore/blob/e4646680663789002b43bbfffa6e69e65c35e614/src/main/java/com/ai/assistance/operit/terminal/TerminalManager.kt#L1232-L1262) 均在 PRoot 启动入口使用此参数。[Termux proot-distro](https://github.com/termux/proot-distro/blob/97fca3bf73e4ffcb96ee7b4e25dc6560d95bdf72/README.md#L1792-L1807) 也说明模拟身份的内核和服务管理限制。API 36 同包对照中，`figlet` 两项所有者告警消失且能读取字体，Redis 安装脚本创建了 guest 账号，独立进程的 Unix socket 读写成功；目录仍显示为 0:0。包可用性按实际需要的功能验证。

接入 `-0` 时，原手动桥使用 `getuid()` 构造套接字名，导致 guest 与宿主算出不同的地址。改为用同一终端的会话 ID 和命令名定位；宿主仍用内核提供的对端 UID、会话 ID 和前台进程组确认请求来自当前人工终端。

最终 Pro Debug 在 API 29 和 36 各通过手动终端、`bash` 和后台 Job 的 guest UID 0、内核应用 UID 及独立 Android 进程身份检查；共享存储授权、撤权、API 29 只读、Agent 拒绝策略以及缺少 `su` / Shizuku 后返回原 shell 均通过。API 36 另通过真实 Shizuku 拒绝与授权测试，进入 Android UID 2000 的终端后能返回原 guest。此次没有已授权的 Android root 设备，未复测成功取得真实 UID 0。API 36 真实 Agent 经独立对话轮次确认 `figlet` 缺失，校验并离线安装 Alpine 签名包（退出 0、stderr 为空），后续核对包归属并成功渲染字体。完整 Debug 门禁通过，日用 API 36 已覆盖安装同一生产候选。

## Decision history — 2026-12-06：统一命令启动入口与默认 guest shell

模型用 `bash` 提交一条 `script`。省略 `run_in_background` 或传 `false` 时在原调用内等待；显式传 `true` 才请求可独立存续的后台 Job。前台 `timeoutSeconds` 与后台 `leaseSeconds` 分别约束执行。后台 `waitMode: AUTO` 的 `waitMillis` 只限制本次观察时长。返回原句柄后，查询、等待、取消和收取仍绑定原调用。同步执行授权不能隐式批准后台存续，超时或进程恢复均不自动改为后台或重放。

Claude Code 的 `Bash` 和 Gemini CLI 的 `run_shell_command` 在同一工具上提供后台参数；Codex 的可续跑命令在有界等待后返回进程会话。Helix 保留显式后台授权，以适应 Android 进程死亡、执行 owner 和租期约束。[Claude Code](https://code.claude.com/docs/en/interactive-mode#background-bash-commands) · [Gemini CLI](https://github.com/google-gemini/gemini-cli/blob/8ba1fdb293b6647f5f66a0a2fe91cb590d16b6/docs/tools/shell.md) · [Codex](https://github.com/openai/codex/blob/a4f5ee362b77f5d11d0ddd4a82d408f2d8fe08dc/codex-rs/core/src/tools/handlers/unified_exec/exec_command.rs#L363)

OpenCode 的 `bash` 使用所选系统 shell，说明工具名本身不能证明解释器。在 Helix 的锁定 Alpine 镜像中 `/bin/sh` 指向 BusyBox，GNU Bash 已随包提供。聊天命令执行 `/bin/bash -c`，新建手动终端执行 `/bin/bash --norc -i`，让用户在终端复现聊天命令时获得相同的语法，并保留既有工作目录提示符。终端的交互环境和进程与聊天独立。脚本的显式解释器、原生 argv、Android 的 `su` 和 `rish` 仍由各自环境决定。[OpenCode v1.2.0](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/tool/bash.ts#L55) · [GNU Bash 启动参数](https://www.gnu.org/software/bash/manual/html_node/Invoking-Bash.html)

## Decision history — 2026-12-06：同一本地目录共用终端入口

从文件页打开终端时沿用既有目录描述符校验，将系统文档树中已证实可直接访问的目录交给同一个终端入口。切换浏览来源不会改变启动目录，终端在启动时仍独立复核访问范围。

## Decision history — 2026-12-09：`bash` 的当前目录拼写

`bash` 省略 `cwd` 或传入精确的 `"."` 时，都在请求绑定的工作目录 `/workspace` 启动。其他非空值仍按既有工作区相对子目录规则校验。`artifacts` 始终相对 `/workspace` 解析，即使脚本在子目录中运行。Gemini CLI v0.24.0 的 shell 工具省略 `dir_path` 时使用 `getTargetDir()`，提供相对路径时用 `path.resolve` 相对该目录解析并校验工作区范围，因此 `.` 也指向同一目录。Helix 采纳这一常用拼写，让模型可以显式表达当前目录，同时保留请求绑定的目录身份。[Gemini CLI shell 工具（v0.24.0）](https://github.com/google-gemini/gemini-cli/blob/v0.24.0/packages/core/src/tools/shell.ts)

API 36 Developer Debug 的定向合成视频用例在新会话中显式传入 `cwd="."`，成功将三张不同的帧写入工作区。三次 `view_image` 均成功，最终请求的写入回执记录了三个图片块，模型按顺序识别了全部标记。三帧只属于该用例；抽样方式和数量由任务决定。

## Decision history — 2026-12-09：新建和重进终端复用本次读取

新建 Bash 时，从同一条 PTY 读取回复核对执行身份、运行状态和提示符。首次连接从空游标读取时，可直接显示这次读到的最多 8 KiB 输出，再按游标续读。提示符可跨连续分页，遇到输出缺口须重新匹配。带游标重进时按原执行身份从运行端续读。页面列举窗口和回收时，只在本轮内复用同一执行身份的查询结果。每次连接仍由运行端裁决写入权，释放容量仍要求退出证明。

API 36 Developer Debug 专项通过了原会话重连、输出溢出后续读、超限输入拒绝、关闭后容量回收，以及未知记录和损坏记录下的显式新建。侧栏实测在已安装环境下各重复新建、返回三次，均确认了命令结果和预期的 Bash 进程身份。独立安装测试覆盖干净激活、升级回滚与损坏归档等六项；同机前后交替实测未观察到稳定的首次安装提速。

## Decision history — 2026-12-09：脚本接口统一使用 Hilex 名称

Python 通过 `import hilex` 调用 `hilex.call`，Node 从 `hilex` 包导入 `call`。Bash Job 与手动终端均通过 `HILEX_FFMPEG_BRIDGE` 暴露媒体桥状态。

Android 安装或覆盖升级 Developer APK 时，将三个 SDK 文件与 PRoot loader 一起解包到包管理器拥有的只读安装目录。Job 将目录与文件绑定到解释器的标准包路径，不再从 assets 复制文件，不触发 Alpine 重新展开。`libhilex_sdk_*.so` 是安装条目名，内容由 Python 和 Node 解释。工作区和 Skill 使用相同导入语句；解释器可导入 SDK，实际调用仍需该 Job 的工具桥授权。

Node 22 的 [ES 模块解析](https://nodejs.org/docs/latest-v22.x/api/esm.html#resolution-algorithm-specification)从导入文件逐级查找 `node_modules`。Python 3.12 的[隔离模式](https://docs.python.org/3.12/using/cmdline.html#cmdoption-I)忽略 `PYTHONPATH`，仍可读取系统 `site-packages`。API 36 Developer Debug 的[设备用例](../../../app/src/androidTestDeveloper/kotlin/com/hilex/app/runtimebridge/ScriptLinuxBridgeDeviceTest.kt)覆盖两个解释器的工作区文件、固定快照 Skill、依赖探测和关闭委托后的拒绝。覆盖安装后，设备用例也验证了以只写模式打开三个 SDK 文件均被拒绝。

## Decision history — 2026-12-10：统一 Pro 媒体挂载路径

媒体载荷使用 `/data/hilex-media`，`bin` 和 `lib` 继续分别绑定命令目录和 APK 原生库。工具说明、双语帮助与运行时使用同一挂载路径。独立 API 36 模拟器上的 Pro Debug 已通过[媒体工作流测试](../../../app/src/androidTestDeveloper/kotlin/com/hilex/app/proot/ProotMediaWorkflowDeviceTest.kt)和[帮助读取测试](../../../app/src/androidTestDeveloper/kotlin/com/hilex/app/skills/HilexDocsDeviceTest.kt)，覆盖实际视频截帧、MediaCodec 输出帧及双语手册指引。

## Decision history — 2026-12-10：终端技术手册仅保留英文

Pro 终端仅提供 `/data/hilex-media/bin/README.md`。`hilex-docs` 保留中英文用户帮助，两种语言的 FFmpeg 章节均指向这份英文技术手册。
