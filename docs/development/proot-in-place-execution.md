# PRoot 原位执行

Owner 于 2026-10-21 要求在已授权真实工作区运行，代码和文档留在原处，由主应用读取输出并登记文件引用。此切片不完成 HXA-286/287/288 全部资源重构。

## 当前契约

- 模型以 `bash` 启动同步命令，用同一工具传 `run_in_background: true` 启动后台命令。两者均要求传入一条 `script`，在获准工作区由 `/bin/bash -c` 原位执行。同步工具以 `bash` 注册，请求绑定与审批均使用该名称。聊天请求在规范化和审批前冻结 `workspace` 引用，不跟随后续会话目录切换。运行在现有非导出私有 PRoot 进程，仍共享应用 UID/网络，不是安全沙箱。
- 当前支持 App/managed 中可直接访问的 POSIX 目录，以及系统当前已授权的全文件目录表中的 PATH 根；不新授予系统权限。主应用经原 Workspace 解析器解析，Runtime 复核允许根和目录身份，环境准备后再次校验；支持存在的嵌套 `cwd`。不挂载数据库、凭据目录或任意模型提供的 Android 绝对路径。
- 原位 `files` 引用必须属于本次挂载目录，保留真实层级、不复制、不改名。需要跨目录文件时，可先将所选文件显式复制到工作区，不能凭脚本自动扩展授权。
- 代码和文档直接留在原路径，不要求 `output/`。可在 `artifacts` 声明最多 64 个相对工作区根的文件路径；该参数不相对于 `cwd`。不声明的文件仍存在，可经已授权文件工具发现，不自动遍历整个项目猜测产物。
- Runtime 仅返回有界 stdout/stderr 与文件清单，文件清单包含大小和 SHA-256，不传回文件内容。主应用核对原目录及原文件版本后登记原 `scope:` 引用；未捕获、已变化或不可读的文件标为 `unavailableArtifacts`，不冒充成功登记。登记失败不覆盖文件、不执行补偿命令。观察与登记校验分别有有限时间窗口，取消不伪造完整结果。
- 内部日志和清单仍沿原 ZIP/PFD、原终态记录、收取/ACK 路径传输与恢复。原位归档不包含工作副本、代码或文档正文。内部归档以 `RUNTIME_EVIDENCE` 登记，不作为聊天 `OUTPUT` 文件展示；用户产物仍登记原文件引用。按原 jobId/executionId 收取日志和清单，不重新运行命令。有界日志预览与保存结果补读保持；后续新增的 `code_linux_job_read_log` 按原调用身份读取 saved/live 日志，范围见[结果日志收尾](result-log-closeout.md)，不读取任意文件。
- 命令通过独立输出文件名保留源文件，通过 `artifacts` 登记工作区产物。
- SAF 是文档 URI 能力，不能通用转换成 POSIX 路径。原生文件工具仍走 Provider；生产执行通道不把 URI 伪装为 POSIX，不默认物化或同步。文件工具通过文档 API 原位访问；需要 CLI 时，请选择可直接挂载的工作区，并按需复制实际输入。独立文件夹同步不是工作区前置。只读 RPC 可行性探针见[实验](../../scripts/experiments/saf-bridge/README.md)，它不是生产目录挂载或 Git 支持；URI/FD 与目录路径能力分开。
- 取消、失败或应用进程死亡不回滚已经修改的真实文件；清理作业临时目录不删除原位工作区。UNKNOWN 不重发，旧实例回包不改变新调用的目录绑定。权限、执行容量、租期和原调用身份继续沿现有路径校验。

## 验证边界

原位执行主体已通过 `scripts/check-all.sh --all`。首次最终复核遇到长驻 Gradle JVM 堆内存耗尽、结果转发挂起；确认仅涉及本轮进程后终止，并以单次 daemon、单 worker 重跑通过，没有将挂起记为成功。内部归档展示分类的最后修正另以 Debug 门禁验证，不重复运行 R8。

日常默认 `scripts/check-all.sh` 运行 Debug 主机门禁；显式 `--all` 保留 Release/R8、发布烟测和产物检查，CI 发布检查不变。Debug 通过不代表发布验收。门禁入口的 7 项测试已通过，覆盖默认 Debug、失败传播与显式完整检查。受影响 JVM 测试及 AndroidTest APK 编译结果记录在本地 `build/` 日志。构建与测试结果以当前实际命令结束状态为准。原位实现阶段未请求设备验证，当时未操作设备、账号或 Git 提交；后续所有者授权的补充验收与提交见下方收尾记录。

主机检查与 Android 实际挂载、Binder、Room 和进程恢复分别验收，设备边界见 [AGENTS](../../AGENTS.md#verification-and-device-authorization)。日志读取的验证范围见下节。

## 本轮主机结果

- `GRADLE_OPTS="-Dorg.gradle.daemon=false -Dorg.gradle.workers.max=1" scripts/check-all.sh`：最终 Debug 门禁通过，包含源检查、静态分析、测试、Debug 打包和产物边界。没有运行应用 R8/Release 打包。
- `./gradlew spotlessApply :runtime:proot-app:assembleDebugAndroidTest :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest`：编译通过；测试 APK 未安装、未执行。最终另由 Debug 门禁验证格式检查。
- App Consumer/Developer JVM 报告分别为 1453/1609 项，各有 5 项条件跳过，失败和错误均为零；PRoot core/IPC/app 分别为 189/45/31 项，全部通过。两个 App 变体存在共享用例，不将总和当作独立行为数量。
- 核心新增覆盖目录身份、原文件操作、链接与越界、引用大小与传输大小区分、取消、观察超时、缺失文件、冻结工作区和产物声明边界；真实 Android 挂载与 Room/Binder 链路仍未做设备验收。

## 后续补充验收

Owner 后续授权完成结果日志、模拟器与真实模型收尾，验证中修复 Android 可变目录 creationTime 见证及取消后日志交付问题。原位/Binder/Room、失败日志和原调用不重发等已执行范围见[结果日志收尾](result-log-closeout.md)；上文的“未做设备”只描述原位实现阶段，不覆盖这次后续验收。

## 2026-11-27 移除快照模式后的回归

在 API 36 Developer 上，修正验收包选择、首次准备参数和路径别名夹具后，常规组 40/40、独立验收包组 8/8 通过，零跳过。独立的 Owner 与双 Owner 进程终止、Runtime 进程终止和模拟器重启恢复检查通过。

该候选有两项宿主驱动检查失败。普通后台 Job 的设备准备步骤通过，但随后从界面提交的旅程没有取得唯一的 Job 接受回执。Goal 恢复检查重启后读到的 `run.endedAt` 为空。另一个 Goal 进程终止用例修正了 `ORPHANED` 分支的断言，要求拒绝确认并保留原记录。

普通后台 Job 测试服务显式发送 `Connection: close` 后，API 36 单项复验通过。测试模型共收到三次请求，主进程 PID 改变后原 Job 达到 `SUCCEEDED`，结果收取成功。Goal 恢复测试在准备和复核阶段均限时等待 `runtimeRecoveryReady`，随后读取 Room，核对原 run 的结束时间、租约中断、Goal 暂停和重复收取的结果。最终候选通过完整 Debug 门禁及双渠道 AndroidTest 构建。API 36 Developer 常规组 40/40、隔离组 8/8 通过。普通后台 Job、Owner / 双 Owner / Goal 进程终止、Job 完成后的 Goal 恢复、Runtime 终止和模拟器重启恢复均通过。

运行中 Goal 的准备阶段先结束 instrumentation，再从普通应用界面启动 Job，避免 Android 在 instrumentation 退出时连带终止 `:proot`。实测主进程更替后原 Runtime PID 持续存活，原 Job 达到 `SUCCEEDED`，按原终态提交两次收取后，输出仅写入一次，租约与计费记录一致。

日用 `Helix_API_36` 原先没有安装 Developer 包。一次重试因端口占用在启动前退出。换用空闲端口后，先安装已通过回归的候选，再用同一 APK 执行 `adb install -r`。安装回执为 `Success`，设备端 `base.apk` 的 SHA-256 与宿主候选一致。本次覆盖首次安装和同版本覆盖安装。

## 原位能力与 URI 边界

会话工作目录详情只读打开/枚举原目录，区分 PATH 与 SAF，写入只显示来源声明，不试写用户文件。
PATH 原位调用在准备和提交前重新解析同一个冻结引用、核对原路径/身份及当前启用根；Runtime 独立复核
应用工作区、自身外部文件目录或当前有系统权限的共享存储路径，并在环境准备后再验一次。仍映射到 `/workspace`，
没有增加第二套执行器、隐藏镜像、自动回写或全局文件执行锁。

可访问路径不等于完整 POSIX。仿真共享存储可能不支持执行位/链接/锁；无可靠 inode allocation identity 时，
既有持久工作区登记仍明确拒绝，不以 mtime/ctime 或猜测 URI 路径替代。临时直接执行、持久资源身份和 Git/构建
所需文件语义须分别验证。当前只读探针不证明写入或所有 Git 仓库/构建工具均受支持。
