# 终端、日志与后台命令

本页说明已交付 Linux Job、手动终端与多会话的当前结构和控制边界，交付证据见下方 HXA-194～199。决策见[执行域](../adr/runtime/001-execution-domains.md)、[终端与 Job](../adr/runtime/002-terminal-and-jobs.md)，最新未闭合条件看[实施状态](../development/status.md)。[HXA-236](../completion-records/HXA-236.md) 已接入 Linux 原身份 status/`jobs_await`、独立停止等待、观察上下文与可信执行器的进展判断。单设备范围已归档，分别验证了真实 Binder 阻塞时的容量、进程恢复和 fork 对父 Job 的控制隔离。AUTO 与用户提前释放原等待已由 [HXA-248](../completion-records/HXA-248.md) J2-1/J2-2 交付；实际身份、租期与验证边界见该任务，不由普通后台启动或 await 推导能力。

## 三种对象

一次性 Job 有固定输入与最终结果；异步 Job 增加持久身份、Runtime owner、租期和预算；手动 PTY Session 面向用户交互，不是模型复用的隐藏 shell。UI 观察不启动工作，后台 accepted 不等于成功，结束事件不自行唤醒模型。

Runtime 管理进程组、PTY、日志和退出事实；应用服务管理来源、授权与 Workspace 绑定；UI 展示、attach/detach 和提交明确用户动作。身份与 generation 不依赖 PID，连接状态与执行状态分开。

## 日志与资源

日志读取绑定 Job/generation、stream 和游标，重复读取幂等，跨 Job 拒绝；缺口与截断可见。慢 UI 不阻塞进程 drain，UTF-8 支持跨批解码。初始限制为每批 32 KiB、每 Job UI 缓存 256 KiB、每 Job spool 4 MiB、总 spool 16 MiB，调整须压力证据。日志预览不替代最终产物哈希与退出状态。

一次性 PRoot Job 的实现通过新日志事务提供 8 KiB 数据分片，整个 Parcel 限制 32 KiB；每 Job 另有 16 分片队列与 4096 分片索引上限。详情页仅复用已批准提交获得的 Binder 观察，不冷启动 Runtime；进程死亡后预览失效，最终结果仍走原有对账。分片不进入模型消息或工具结果，consumer 不包含 Runtime 日志实现。具体实现及资源边界见[有界日志证据](../evidence/development/bounded-command-logs-2026-09-18.md)。

异步租期默认 5 分钟、最大 30 分钟并受其他剩余预算限制，不自动续租。主进程死亡能否继续取决于已有后台 owner 与系统允许的路径；否则取消或对账。重启不复建 shell 内存、不重放命令。

## 后台 Job 工具入口

developer 已注册下列入口，沿既有 Dispatcher 的 schema、能力、会话权限、限制与审计执行；注册不会冷绑定 Runtime。初版交付见 [HXA-196](../completion-records/HXA-196.md)，后台启动和控制参数见[工具实现](../../app/src/developer/kotlin/com/hilex/app/proot/DetachedJobTools.kt)。

| 工具 | 参数与行为 |
| --- | --- |
| `bash`（`run_in_background: true`） | 与前台共用 `script` 和产物参数。`leaseSeconds` 默认 300、最大 1800。默认返回 accepted 和 originalCallId；`waitMode: AUTO` 在有界等待内完成时直接返回原结果，否则返回同一句柄。 |
| `code_linux_job_status` | 仅 originalCallId；只查询可信当前会话的原 Job，不续租、不导入。 |
| `jobs_await` | 同会话原调用 handles，ANY/ALL，有界等待；返回等待原因与原状态/待结算事实，不取消原任务、不续租、不导入。 |
| `code_linux_job_cancel` | 仅 originalCallId；幂等取消原 Job，终态仍需收取结算。 |
| `code_linux_job_collect` | 按 originalCallId 收取原终态与归档，按原 `artifacts`、文件版本和当前授权登记工作区文件，结算预算与占用。登记失败可重试收取。 |
| `code_linux_job_read_log` | 按同会话 `logRef`、`source`（`saved` 或 `live`）及 `stream`（`stdout` 或 `stderr`）读取日志。续页将 `nextCursor` 原样传入 `cursor`，沿用原引用、来源和流。 |

`collect` 与只读查询分开。宿主从原绑定和持久 ToolCall 参数解析产物路径，再检查当前授权。重复收取复用原回执，保留后续用户修改。未知/orphan 保留原身份与恢复审查，不能凭一次查询假定原进程退出；这不禁止其他任务执行。

Runtime 中断留下 ORPHANED 时，先在 Tasks 收取原结果。若旧进程是否停止无法确认，页面会提示重启设备后再次收取。宿主在提交前记录 Android 启动次数；旧记录首次收取时保存启动观察，必须在此之后实际重启。只有系统启动次数严格增加才能证明旧进程不再执行：此时结算原预算并释放占用，不导入未知输出、不重跑命令，执行状态仍为 ORPHANED。系统证据不可读或倒退时不自动释放。原 Turn 已结束时未知租期只结算一次，不以停止证明缺失为由永久保留预算。

原执行记录丢失时，只有 Runtime 校验原绑定后明确返回 NOT_FOUND、原 Turn 已终态或停驻于 INTERRUPTED，且上述重启证据成立，人工收取才可结算原预算并解除占用。宿主保存独立的记录丢失处置审计，页面显示 UNKNOWN 与结果无法恢复，不生成 Runtime 终态、输出回执或 ACK。Runtime 不可用、绑定失效、同次开机及结算失败仍保留占用；不能把通信失败当作记录不存在。此出口不重放命令。

后台任务运行期间，普通获准调用可继续执行；宿主显式包装的 Goal、Plan、Todo 内置 executor 继续处理绑定会话/Turn 的元数据。这个准入不按工具名称或自报 READ_ONLY/METADATA 自动授予，不修改 owner，也不绕过 Dispatcher 权限和各工具的绑定/取消校验。存在 pending 后台时间租期时，`goal_report` 与 `goal_update` 可以上报进度，不能提前上报 complete；先收取原 Job，再检查目标并报告完成。

后台 start 已进入现有聊天工具行与 Tasks 命令列表的详情入口。详情只读本地事实：启动回执显示“已提交，当前执行状态待查询”，不把旧 RUNNING 快照当成此刻仍在运行。显式 status/cancel/collect 核验原绑定后记录不可变终态；结果导入、预算结算与占用释放完成后另记结算凭据。成功、失败或取消的执行终态仍可能待结算，页面分别展示；仅有准备绑定不证明任务已启动。打开页面不冷绑定 Runtime、不查询、不 ACK、不重放。

Tasks 另有按原调用 ID 定位的后台命令行，链接原会话和命令详情；原 Turn 被收取或被 Goal 行合并后，Job 仍可见。待结算项独立于最近 Turn 窗口读取，已结算历史最多保留最近 100 个后台启动调用中的候选项。列表复用平台绑定/终态/结算凭据，准备状态及读取异常保持未知；不解析归档，也不参与 Turn 的 dataSync 前台服务状态。直接查询、取消和收取的用户操作入口已接入应用服务，复用原身份、授权和执行占用，写用户审计，不伪造模型 ToolCall。

启动回执正文文件缺失或无法校验时，列表和详情保持可打开；没有独立终态事实则显示未知，有已验证终态凭据则继续展示其执行及待结算状态。畸形本地 Job 身份在详情中显示读取失败，不因浏览触发重放。

## J1 观察与等待的阶段边界

当前 status/await 通过唯一 Dispatcher 的 completion 路径及有界查询通道运行；等待释放业务 worker，但未实际退出的 Binder 查询仍占物理容量。用户停止等待与请求取消原 Job 分开，查询回执不会覆盖更新的控制回执。结果仍按原批次顺序作为普通 ToolResult 回填；HXA-236 将原审计日志中的状态变化按当前会话/权限筛选，经同一 ContextCompiler 有界纳入已获准请求，不触发新推理或查询。可信 executor 的持久审计取代名称白名单来判定健康等待与无进展；[观察上下文记录](../evidence/development/hxa236-context-progress-2026-10-01.md)列出该切片的主机断言，后续设备覆盖见 [HXA-236](../completion-records/HXA-236.md)。

HXA-238 已取消终端/后台 owner 造成的全局 EXECUTION_BUSY：运行、未知或待结算的终端/Job 只保留自己的身份，不阻挡普通 JS、Bash、文件或其他获准调用。v0.0.4 的提交前泄漏修复仍保留，但旧 owner 不再是应用级锁。当前 BUSY 只用于物理容量、同一执行控制或原生 QuickJS 单例；运行环境维护排除在用进程。原进程及输出泵未退出时仍占自己的槽和后台服务，其他空闲槽可执行；结果未收取不占物理槽。准确验证边界见 [HXA-238 证据](../evidence/development/hxa238-execution-provider-2026-10-02.md)。

宿主维护执行身份集合，Runtime 按 Job 管理物理槽、日志、租期和前台服务。并发 cold bind 只构造一个 Runner；日志按 Job 独立排空；提交、取消、终态和清理均按原身份操作。权限失败不等于容量不足，业务失败也不授权重放或放宽权限。

## 手动终端与多会话

developer 用户主动开启可信 USER 入口，人工按键不逐字符出审批卡；模型、MCP、Skill、网页不能凭 session ID 写入 PTY。手动终端按 CPU 数最多四个，每终端同时仅一个写入连接，支持 detach/attach。Job 最多四个，与手动终端共享原合计六槽预算；预留和未实际退出的执行均占槽，已确认退出的历史/待收取结果不占物理槽。低内存/热压时收紧新终端准入，不停止现有执行。共享 UID 与文件系统可能导致业务结果竞争，但不因此全局互斥；路径相同不自动串行，最终业务结果由用户和 LLM 验收。

工具批次由同一 Scheduler 排队，健康前台按 CPU 数最多四个普通调用并发，后台/低内存/热压降至一；具体 QuickJS 单例等仍按资源协调。排队不同于 Runtime 容量满时拒绝新 Job，不存在另外一个“每会话最多两个 Linux Job”的限制。终端旧绑定仅在原身份退出证明、ACK 和 CAS 后释放；缺日志或 UNKNOWN 无退出证明不按空槽处理。

PTY 字节流与一次性 Job 日志不共用截断策略。Runtime 内的近期输出缓冲最多 256 KiB，每次追加/读取最多 8 KiB，游标绑定 Session/generation；读端落后于保留窗口时明确返回缺口，UI 必须重建解析器/显示并提示丢失内容，不能把不完整转义序列直接拼接到旧状态。EOF 仅表示输出已排空，不证明进程组已停止，也不释放持久占用。主机实现见 `PtyOutputBuffer`；生产服务、Binder 和 developer 渲染页面已接线；页面遇到缺口会换用新的解析器并提示。

手动输入缓冲最多 32 KiB/64 块，每块最多 8 KiB，整块接受或返回拥塞，不截短粘贴。单个 native writer 另持有至多一个在途块并处理部分写入；接受只代表入队，通信不确定时不自动重发。关闭缓冲拒绝新输入并返回待丢弃字节数，不能据此证明在途输入或 shell 已停止。`PtyInputBuffer` 管理字节边界，写入连接校验与进程关闭由会话 owner 承担，不作为授权来源。

`PtyInputConnection` 在同一 Session/generation 内串行处理连接与输入准入，只允许一个写连接，不隐式抢占。detach 撤销之后的输入，不丢弃此前已接收的队列，也不结束 shell；重连使用新标识，旧连接的延迟 detach/输入不影响继任者。队列跨重连保留其总量限制。close 拒绝全部连接并清空待写队列，但不证明在途 native 输入或进程已停止。该连接标识只是进程内写资格，应用服务仍须校验可信 USER 与原 Session；当前已接入产品 Binder 与终端 UI。UI 另有 32 KiB 固定字节环，合并逐键小事件，每次最多发送 8 KiB，另有一个在途块；单次超过 8 KiB 或超过剩余容量时整块拒绝。容量不按 IME 的碎片事件数计算，避免快速逐键输入过早拥塞。拒绝或未知结果不自动重发，页面关闭时丢弃尚未提交的 UI 输入。

生产 `ProotPtyProcess` 已提供私有 Runtime 的原生 PTY I/O、resize 和退出观察/回收。读写有界且串行处理 FD 生命周期；观察退出保留原 PID，完成对账再回收。初始组终止不是全部后台作业停止证明，不能据此释放持久 owner。真实 PRoot 及重复关闭证据见[原生 I/O 切片](../evidence/development/hxa-197-native-io-2026-09-20.md)；产品会话及渲染页面已调用该组件。

`PtySessionRecord`/`PtySessionStore` 已提供 Runtime 单写的持久身份和有界原子 CAS。启动意图先于 fork，未保存 PID 的中断也保持未知；停止证明与对账分开，未知/损坏记录不按空闲处理。生产会话 owner 已接线；记录本身不释放应用执行占用，宿主仍须按原身份对账。关闭方向复用锁定 PRoot 的 `--kill-on-exit` 与 SIGQUIT 清理 tracee，发送成功仍不等于停止；具体实现及设备边界见[生命周期切片](../evidence/development/hxa-197-session-lifecycle-2026-09-20.md)。

产品路径为 `AppContainer.manualTerminal` → developer 应用服务 → 私有 `ProotTerminalService` → `ProotPtySession`。开启前保存该终端自己的身份，consumer 不装配入口；原身份 ACK 后结算自己的绑定，不影响其他任务。起始目录的映射见下方[手动终端页面](#手动终端页面)。手动租期默认两小时、最大八小时，断开后三十分钟空闲回收。终端元数据独立于 Runtime 安装目录保存；修复/回滚/删除与执行互斥。早期服务接线见[产品会话证据](../evidence/development/hxa-197-product-session-2026-09-20.md)，最终页面/恢复交付见下方当前章节。

手动终端独立规定租期与空闲回收，不套 Goal 预算。接线前验证 PTY/native/rendering 版本和许可证；前台 PTY 可独立验收，不等待后台 Job。

环境首次准备与修复归[HXA-205](../completion-records/HXA-205.md)，包内Runtime资产/升级收尾归[HXA-193](../completion-records/HXA-193.md)，不与命令详情混成一个任务。

## 实施与验收

| 顺序 | 任务 |
| --- | --- |
| 命令详情与结果入口 | [HXA-194](../completion-records/HXA-194.md) |
| 日志观察（一次性 Job 已交付） | [HXA-195](../completion-records/HXA-195.md) |
| 后台 Job | [HXA-196](../completion-records/HXA-196.md) |
| 单手动终端 | [HXA-197](../completion-records/HXA-197.md) |
| 多会话 | [HXA-198](../completion-records/HXA-198.md) |
| 综合验收 | [HXA-199](../completion-records/HXA-199.md) |

公共 G1～G4 命令在[验收规则](../development/verification-matrix.md)，具体失败、取消、日志边界与恢复用例在对应任务，不在多个计划里复制状态。


## 手动终端页面

developer 的侧栏提供独立终端入口，无需创建或选择聊天；默认使用 `workspaces/app/terminal`，文件管理器还可显式指定新终端的目录。进入页面先连接保留的终端，仅首次进入且没有保留实例时自动新建；返回和旋转不重复启动，已证明停止的窗口关闭；缺失 Runtime PTY 的保留身份不作为不可用 UNKNOWN 窗口展示，原未知结果继续作为私有控制事实保存。启动失败仍有明确处理入口。页面通过 `ManualTerminal` 应用接口使用私有 PTY，不直接持有 PID 或执行许可。按 CPU 与物理容量最多四个手动终端；可共享文件目录，但各自维护 cwd/env、输出与控制身份。达到真实容量限制时需先释放对应占用，历史 UNKNOWN 不冒充已释放。

`ManualTerminalActivity` 在主进程且不导出；ConnectBot termlib 0.2.1 经固定制品校验和显式 close 补丁后在 `:runtime:terminal-renderer` 构建，consumer 不包含组件/native/专用页面。许可证与修改说明在页面可查看，版本与构建决定见 [ADR-RUNTIME-002](../adr/runtime/002-terminal-and-jobs.md)。

页面顶部合并为一行返回、终端切换、键盘、关闭和更多；终端切换菜单包含已有终端及有名额时的“新建终端”。起始 Workspace 目录、Runtime 阶段、停止原因和退出状态收进“终端选项 → 终端信息”，正常连接不再占用正文上方的独立信息/操作行。按钮保留至少 48dp 触控区，标题单行省略；信息和帮助支持滚动及长目录换行。错误、只读连接及当前窗口的停止中/未连接状态仍在正文直接显示，重连/启动只在适用时出现。连接期间单个只读观察循环更新状态；断开、终态或 UNKNOWN 后停止，不自动续租、重放输入或重启 shell。Activity 重建保留应用连接；离开页面撤销连接，原执行与持久占用由 Runtime/应用服务继续管理。视图卸载后在 callback looper 释放 emulator；输出和渲染不进入模型上下文。

中文 IME、真实 REPL、原目录写入、重建后的环境保留及停止结算已取得产品页面证据，见[页面接线验收](../evidence/development/hxa-197-terminal-page-2026-09-20.md)。生产主进程/Runtime 死亡与重启对账、长输出/超限输入、实际运行长命令的租期终止已通过双 API，见[收口证据](../evidence/development/hxa-197-recovery-closeout-2026-09-20.md)。197 单终端范围已完成；199 已补 API36 独占模拟器的实际 30 分钟脱离回收及默认两小时完整运行中到期，见[专项记录](../evidence/development/acceptance-199-206-2026-09-21.md)。HXA-199 已关闭其完成记录中的范围；剩余 OEM/Doze/热压/物理长稳和真实 16 KiB 等条件按当前 status 单独维护，不重新打开 199，也不以模拟器测量替代这些条件。

### 使用与停止

在普通终端输入 `su` 可进入设备 Root 管理器提供的 Android shell；输入 `rish` 可进入已安装的官方 Shizuku 管理器提供的 shell。输入 `id -u` 核对执行身份（通常为 ADB shell 的 `2000` 或 Root 的 `0`），输入 `exit` 或 Ctrl-D 回到原 Linux shell。两条命令仅支持交互式调用，启动 Android 子 shell 时采用系统环境；子 shell 中的 `cd` 不影响外层目录。Root 或 Shizuku 的授权按设备管理器实际提示处理。如果打开终端后才安装 Shizuku，请新建终端以发现启动器。如果 `rish` 返回 255，终端会另起一行提示检查 Shizuku 服务，并核对已发出命令的结果。API 36 上主动停止运行中的 Shizuku 服务会出现这个状态。单凭 255 无法确认具体原因或远端命令的效果。

在 `rish` 中需要获取某条 Android 命令的退出码时，请在子 shell 内紧接着读取 `$?`。回到外层 shell 后，`$?` 表示本地加载器的退出状态。API 36 上的 Shizuku 13.6.0 实测中，输入 `exit 37` 后外层读到 `0`；单独启动同一官方加载器也得到 `0`。

2026-12-03 的 Advanced Debug 模拟器验收覆盖 API 34 的 Magisk 30.7（`su`、UID 0）与 API 36 的 Shizuku 13.6.0（`rish`、UID 2000）。两条路径均取得 Android PTY，`exit 0` 后保留原 Linux shell 的 PID、工作目录和环境。API 36 另验证了拒绝授权后返回、缺少可用 `su` 或 Shizuku 时返回 127，以及在普通终端页面按 Ctrl-D 从 Android `/` 返回原 `/workspace`。在已授权的交互会话中终止 Shizuku 服务后，修复版实测返回 255，检查服务的说明和外层提示符各自另起一行。原 shell 的 PID、目录和环境均保留，仍可执行命令和写文件；服务保持停止。

HXA-237 的当前交互：点击可写终端正文显示软键盘，顶部“收起键盘”扩大阅读区域；滚动/选字不请求键盘，只读连接不可输入。静态环境/共享 UID/租期说明与许可证在“帮助”中，错误与执行状态不隐藏。底部默认提供 Esc/Tab/Ctrl-C/Ctrl-D 和方向键，“更多键”展开 Home/End/PgUp/PgDn/Del、常用 Ctrl 编辑组合和 shell 符号；方向键经原模拟器处理应用光标模式，输入仍受原有队列和归属限制。字体为 Inconsolata Regular（初始 13sp，可双指缩放），CJK 缺字使用系统回退，不改终端网格语义；设备效果按本任务实际验收单列。

「终端 → ⋮ → 运行环境」直接打开私有运行时的维护页。健康时显示安装状态，可从更多菜单检查环境或移除环境以释放空间。缺少环境、需要更新、安装损坏时，各自显示对应操作。安装记录丢失或损坏时，先核验可恢复的安装；用户选择恢复后再次检查身份。无法安全恢复时才提供删除并重新准备，确认时说明将删除环境内的软件、文件和未收取的作业结果，并立即用内置资源安装。移除环境会停在未安装状态。两种操作均保留工作区文件。新终端会话的创建独立于旧会话的恢复。

手动终端提示符随 `cd` 更新，目录后紧接字面 `$`，随后保留一个输入空格。根目录显示 `/$ `，当前 shell 的家目录显示 `~$ `；根目录同时是家目录时仍显示 `/$ `。一、两层目录保留完整路径，三级及以上保留最后两层，例如 `/workspace/项目/src` 显示 `…/项目/src$ `。中文、空格和长目录名均保留。进入 `su` 或 `rish` 后，Android 提示符在目录前显示 `host:`，例如 `host:/$ `。退出后恢复原 Alpine 目录提示符。可在子 shell 中用 `id -u` 核对身份。按目录层数缩短路径的先例见 [Bash 的 PROMPT_DIRTRIM](https://www.gnu.org/software/bash/manual/html_node/Bash-Variables.html#index-PROMPT_005fDIRTRIM)。

首次启动终端且缺少 Linux 环境时，Runtime 流式展开内置 RootFS，通过设备与安装结构检查后激活。以后启动复用已准备的环境。完整 tar 的 SHA-256 在[构建打包时核验](../../scripts/prepare-rootfs-payload.py)。

有 Android 共享存储访问权时，使用 `cd /sdcard` 或 `cd` 到主卷实际路径，访问的是同一份手机文件。例如，从主卷 `Documents/项目` 打开的新终端中，`/workspace/笔记.txt` 与 `/sdcard/Documents/项目/笔记.txt` 是同一原件。聊天 Bash 和后台 Job 使用同样的路径命名，但仍按原工具授权执行。切换目录不会触发额外的 Hilex 文件审批，也不会给 Agent 增加权限。只有文档 URI 的位置不能作为 Linux 目录挂载。

普通终端的 `df -h` 按这一 PTY 的 RootFS、工作区和绑定目录列出文件系统。`df -lh` 以易读单位列出本地文件系统。Android 独有且未映射的挂载点不出现在 guest 挂载表；显式查询不存在的路径仍输出错误并返回非零退出码。

普通 Alpine 终端、聊天 `bash` 和后台 Linux Job 使用 PRoot 模拟 root，以兼容发行包安装脚本。guest 内 `id -u` 显示 0；Android 内核仍使用应用 UID。查看或授权真实 Android root 和 Shizuku shell 应使用手动终端中对应的入口。

文件管理器指定的目录仅用于新建，重新连接会保留原 shell 的目录和环境。“起始目录”是创建时映射为 `/workspace` 的实际文件目录，不跟踪后续 `cd`；`pwd` 可查看当前目录。聊天中的 Bash/Linux Job 独立执行，在绑定的真实目录原位运行；应核对资源身份，不能单靠同名 `/workspace` 判断。二者共享 Runtime、UID 及可访问的共享文件，不共享 shell 的 cwd/env、输出或控制身份。界面统一使用“启动终端”“重新连接”“关闭终端”，不把 PTY 叫作聊天会话。需要另一个 shell 时使用“新建终端”；手动终端不是 Agent 输入接口，其屏幕输出不会自动发送给模型。

手动终端、Job 和共享容量由宿主与 Runtime 一致校验，不是 Android 固定上限；取消须等物理执行退出才能释放容量。覆盖安装故障及单步关闭的实现/验收见[故障记录](../bug-fixes/2026-10-19-terminal-package-replacement.md)。

返回其他页面或切换聊天会断开输入连接，不等于停止命令；脱离后持续输出不会延长三十分钟 idle 期限，总租期也不会自动续期。“关闭终端”一次终止所选终端及其子进程，内部确认退出并释放名额，不影响其他终端或 Job。到期/空闲停止的终端也可直接关闭，工作区文件保留。覆盖安装会结束旧 Runtime，不能恢复 shell 内存或重发原命令；有系统更新退出证明时可直接关闭旧终端再新建。若缺少退出证明，关闭会明确报告未完成，刷新或设备重启后继续原身份对账，不伪装成功。
