# 脚本入口与留存

`./scripts/check-all.sh` 是共享主机门禁入口，需要 JDK 17、Android SDK（ANDROID_HOME）和已配置的项目依赖。默认 `--debug` 执行 source → Debug 分析/测试/构建 → Debug artifacts，任一失败即停止；不运行 Release/R8 或设备测试。按变更选用，任务明确要求的门禁仍须执行；[CI](../docs/development/verification-matrix.md#history-ci)显式分档，不依赖本地默认值。

| 分组 | 入口 / 约束 |
| --- | --- |
| 源码与文档 | `check-all.sh --source`：脚本自测、文档、ADR、i18n、Secret |
| 日常源码迭代 | 默认或 `--debug`：源码检查、Debug Spotless/Detekt/Lint、JVM/Android Debug 单测（debugUnitTests）、AndroidTest 源码编译、双渠道 Debug APK、锁与 APK 边界 |
| 主机脚本测试 | `python3 scripts/run-host-tests.py`：统一发现 `scripts/tests/test_*.py`；导入/断言失败、空套件、全跳过不算通过。测试实际设备 runner 的解析/Mock 不启动设备；真实设备验证仍显式运行 |
| 完整编译与回归 | `check-all.sh --build`：Debug/Release 分析、测试、主 APK 与 Runtime 构建、Release smoke APK 编译、锁文件；`--all` 另含 source 和 Debug/Release 制品边界，用于发布准备或相关优化回归 |
| APK 边界 | `--artifacts` 检查已有 Debug APK 的 variant 与 CLI Runtime 边界；`--release-artifacts` 检查已有 Release APK。均须先成功构建对应候选，不自行打包 |
| 记录索引 | `python3 scripts/generate-completion-index.py`，文档门禁检查生成结果是否过期 |
| 有外部依赖的发行验收 | `assetGate` 需要指定待发行 runtime assets；实际分发的第三方制品需核对锁定哈希与法律义务，不能用无资产的主机门禁代替。旧独立 CLI APK 下载门禁已退役，最终主 APK 使用现行 integrated Runtime 边界检查 |
| 设备与长稳 | `run-*`、`accept-hxa-*` 保留稳定入口及既有 HXA 参数；不由 check-all 自动调用 |
| Android 权限工具 | [test-runtime-permission-tools.py](test-runtime-permission-tools.py) 在已安装 Developer Debug 和测试 APK 的 `Helix_API_36` 上运行。用 `--serial` 指定模拟器；两轮用例操作录音与日历系统授权并复核实际状态，结束时重置这两项测试授权。 |
| 临时调试 | 一次性编辑器按日期放入 `scripts/local/debug/YYYY-MM-DD/`（忽略）；需维护的诊断/测试工具经审查后跟踪；产物写入 build |

有效历史验收保留或迁入稳定入口；失效改写器与冗余兼容入口经授权按逐路径清单退役，旧命令从记录的Git提交恢复。一次性编辑脚本禁止在最终源码重复执行。设备操作遵守[根 AGENTS 授权范围](../AGENTS.md#verification-and-device-authorization)：项目模拟器有常设授权，真机与外部服务另行判断。隔离 runner 仍须自建独占实例并按所有权清理；日常模拟器更新按根规则执行，不套用独占实例自动关闭流程。`__pycache__/` 已由全局 gitignore 规则忽略，不提交解释器缓存。

Release 构建验证不等于签名发行、R8 行为验证、完整 SBOM/许可证验收或商店审核。CI 保留独立的提交区间 whitespace 检查。

## 本地提交与推送钩子

运行 `python3 scripts/install-hooks.py` 只查看状态；确认使用项目钩子后运行 `python3 scripts/install-hooks.py --install`。安装只设置本仓库的 `core.hooksPath`，不修改全局配置；已有其他钩子或其他 hooksPath 会拒绝覆盖。多个 worktree 共用仓库配置时默认拒绝修改；若维护者已启用 `extensions.worktreeConfig`，可用 `--install --worktree` 仅安装到当前工作区，不会自动修改共享扩展配置。未安装时钩子文件不会自行生效。一次操作可用 `git -c core.hooksPath=.githooks commit ...` / `push ...`，无需保存配置。

| 阶段 | 检查与依赖 |
| --- | --- |
| pre-commit | 保留 `check-staged.py`：暂存 blob 的秘密扫描、冲突和空白检查；不联网、不运行 Gradle。属性也取自暂存树，未暂存的 `.gitattributes` 不影响结论；Git 须支持 [`--attr-source`](https://git-scm.com/docs/git)。仅暂存 `.github/workflows/*.yml`/`*.yaml` 时额外要求 PATH 中的 [actionlint](https://github.com/rhysd/actionlint/releases/tag/v1.7.12)（已验证1.7.12），检查暂存内容与Actions表达式上下文；缺失或检查失败阻止提交，未暂存文件不会改变结论。普通提交无需该工具；不自动安装或联网，禁用可选shellcheck/pyflakes子检查。耗时由钩子输出，通常目标3秒内 |
| pre-push | `check-push.py` 读取 Git 提供的全部 ref/OID，删除不声称源码通过，标签解析到提交；在独立临时 Git clone 中检查真正推送的提交，不 stash/reset 用户文件，不依赖工作区是否干净。运行范围空白检查及现有 `check-all.sh --source`；已知纯文档/源码检查器变化到此结束，其他变化追加 `check-all.sh --jvm`（全部纯 JVM 模块测试）。不准备语音、不构建 APK、不重写锁、不运行设备或真实账号测试 |
| CI / 显式完整门禁 | main/dev 的 PR/push 独立执行 source 或 Debug 门禁，未知范围回退 Debug，保留 `verify` 汇总状态；Release/R8 留给显式 `--all` 或手动 CI `full`，发布者仍负责完整门禁与授权的本地设备验收；设备验证遵守根 AGENTS 的模拟器、真机与外部服务边界。仅已知本地 hook 文件变化可走 source，CI planner、工作流和构建门禁修改仍要求 Debug CI |

pre-push 正常快进使用 Git 传入的真实远端 OID 到待推送 OID，既不依赖工作区 HEAD，也不依赖可能过时的 tracking ref；此路径无需 GitHub API。新分支、非快进或本地缺少远端对象时保守追加全部纯 JVM 测试，并使用现有 CI planner 查找 main 上最近完整通过 `source/runtime-assets/android/verify` 的祖先。该回退查询需要已授权的 `gh`；离线、权限不足、历史不足或没有已验证祖先时阻断，可在人工核实后用 `CI_BASE=<祖先 SHA>` 显式指定；不退回 `HEAD^` 或静默当作文档。多 ref 按各自范围验证，同一提交不同目的分支不会漏掉更宽范围。共享 Gradle/依赖配置和未知文件均走 JVM。远端 push 仍从已通过完整 Android 检查的祖先计算范围，避免先前失败的代码被后续文档提交隐藏。

纯 JVM 测试复用 Gradle 依赖/构建缓存，但不保存可跳过测试的 hook 成功凭据；第一次解析依赖或编译可能耗时数分钟，需要本机可用的 JDK/SDK 与依赖访问。它不是 Android UI、原生代码、Lint 或 Release 验收；这些由独立 CI/发版门禁兜底。失败时读取输出的本地日志并修复后重推；环境缺失不算通过。删除 ref 不运行门禁，也不声称代码已通过。

每次推送都重新检查范围，并验证秘密扫描器可用；成功的 source 结果只按精确提交与 Git/Python/rg/检查器指纹缓存于忽略目录 `build/hooks/`，失败和取消不缓存，修改提交或工具后重新运行。日志和耗时也在该目录，重复同一提交无需重复全套 source。未暂存/部分暂存内容、未跟踪文件和用户原有索引不会被隔离检查修改。缓存不是远端 CI 证据。钩子可被 `--no-verify` 绕过，所以不删除远端必要检查，也不把本地钩子成功等同于可发布。

代码导航复用已安装的 CodeGraph、限定范围的 `rg`、Git diff 和宿主读取工具，见[开发上下文导航](../docs/development/context-navigation.md)；不维护第二套导航脚本，也不把 CodeGraph 设为源码门禁的必装依赖。

## Stable validation runners

Reusable entry points live directly in `scripts/`; logs and generated evidence belong in ignored `build/` directories.

- `with-host-slot.py -- COMMAND`: serialize heavy builds and owned device runs across worktrees.
- `run-owned-emulator.py`: general exclusive emulator runner; validates the frozen APK manifests and instrumentation target before launch. Retired standalone CLI/PRoot APKs and their library self-test hosts cannot serve as product targets.
  Use `--clean-install` for disposable fixtures with an incompatible installed test version; it removes only the two verified APK packages on the newly owned emulator before installing. It does not reset the source AVD or upgrade versionCode.
- `run-owned-acceptance-emulator.py`: acceptance runner with recovery/result collection support.
- `run-release-smoke.py`: isolated, test-signed, non-debuggable Release validation on an explicitly selected local device. `--suite core` exercises ordinary conversations, actual loopback requests, read-only tool backfill, persisted history after restart, cancellation and no replay. The default `basic` includes this required core journey plus small entry checks; Mobile Use suites remain separate. It verifies the core method actually ran, retains failures and APK identities, and removes only the fresh isolated packages it installed. CI compiles the test APK but never runs this device command.
- `run-acceptance-matrix.py`: product/terminal batches; task-specific fixture helpers remain under dated paths until separately promoted.
- `run-hxa103-browser-soak.py SERIAL --workload app --flavor consumer|developer --preset pilot --output FRESH_PATH`: use only on the current task's owned emulator with matching App/Test already installed. The 900-second pilot preserves device-side FD/thread/PSS gates; `precheck` and `p24h` are separate duration requirements. `--workload browser` targets the independent library fixture, not a Developer app. Non-PASS results exit nonzero; a pilot never proves 24-hour stability.
  A physical device requires current owner authorization and explicit `--physical-device` with its serial; connectivity alone grants nothing. The runner rejects emulator serials in physical mode, labels device kind, and preserves all duration/resource/failure gates. It never installs or resets packages; back up user data and inspect fixture scope first. CI remains host-only.
  `--detach` starts an independent session with closed terminal input and adjacent owner/launcher logs; the run's manifest/result remain authoritative. On macOS a temporary `caffeinate` follows the worker. Keep the host awake and the device connected. Completion requires the exact unskipped instrumentation method, device-measured duration, matching process evidence and original resource gates; per-sample `meminfo/` retains memory categories for diagnosis.

Use `--help` for runner arguments. Retired dated shims are recovered through Git provenance; retained callers use stable paths. Use the project-emulator standing authorization or current explicit physical-device authorization in [AGENTS](../AGENTS.md#verification-and-device-authorization); always select the verified target serial. Owned runners retain their exclusive-process requirements. Successful helper tests do not constitute device acceptance.

`scripts/debug/` contains retained diagnostics and task-specific fixtures. Consult [its README](debug/README.md) before execution; promote supported utilities here. Repository-wide tracking and deletion rules live in [Git 跟踪与留存](../docs/development/README.md#git-跟踪与留存), including the distinction between ignored outputs and irreplaceable local evidence.

## Experimental Gradle projects

Ordinary Gradle builds exclude the `spikes` modules. To reproduce experiments use `./gradlew -PincludeSpikes=true ...`, including for historical commands that name a Spike project. Product tests in `check-all.sh` do not opt in; `check-lockfiles.sh` still includes experimental projects for lock verification. The A2A Spike checks explicitly select their experiments. `gradle-projects.py` inventories all declared projects, including optional experiments.

Spike sources and historical evidence remain tracked. This changes default project participation, not product capability or experimental acceptance. Fixed-evaluation catalog checks live in `scripts/tests/test_fixed_eval_catalog.py` and run through `run-host-tests.py` (also `check-all.sh --source` / `--debug`); they validate catalog coverage, reproduction metadata and integrity, not model task success. Module or test counts are not an acceptance target.

## 测试与调试维护

[调试维护手册](../docs/development/debugging-playbook.md)集中说明动态结果门禁、主机/设备模板、常见误判与留存。`instrumentation_junit.py LOG`严格验证实际方法；`summarize-owned-runs.py DIR... --output FRESH_PATH`合并同一渠道的owned结果，校验原身份、退出和APK一致性。

## Maintained components and dependencies

- [Device baseline](device_baseline/README.md): source manifest generation, explicit-serial execution and strict result classification. Generated manifests live in `build/device-baseline/`.
- [Acceptance fixtures](fixtures/README.md): private helpers called by the existing acceptance runners; grouped by conversation, extension recovery, product evidence and performance.
- `run-mobile-use-force-stop.sh <adb-serial>`: builds and verifies the mobile-use Debug library test APK, then checks live session termination and recovery on the selected test device.
- `run-mobile-use-eval.py`: opt-in model evaluation with its original evidence and restoration checks; imports the shared instrumentation parser from `scripts/`.
- [FFmpeg experiments](experiments/ffmpeg/README.md): pinned Lite/Plus/Ready sources, licenses, host contracts and artifact preparation; frozen archive paths are documented there.

The shared host gates remain `check-all.sh` and `run-host-tests.py`. Task-specific
AndroidTest compilation and source-provenance checks use the explicit commands in
[the maintenance playbook](../docs/development/debugging-playbook.md), rather than
new copies of dated host wrappers. Current callers must use maintained paths;
original historical commands are recoverable through the
[curation inventory](debug/archive/2026-10-15-script-curation.json).

## Offline development reference reset

`python3 scripts/maintenance/prepare-reference-reset.py --database BACKUP_DB
--composer-input BACKUP_COMPOSER_DIR` audits a complete stopped-app backup, printing
counts only. It neither connects to a device nor changes the backup. Sidecars,
unknown formats and unsettled Turns must be resolved before preparing a reset.

Adding `--output-database NEW_DB --output-composer-input NEW_DIR
--acknowledge-reference-reset` creates separate review copies: old SUMMARY and
RECENT_MESSAGES quote bindings and draft selections are removed; queued inputs
with those references require withdrawal and reselection before resending. Authored
text, attachments, current HISTORY references and other settings remain. Content
files are not erased. This is an external development maintenance operation, not
an App compatibility reader; device backup/restore and data handling follow the applicable
[AGENTS authorization and safeguards](../AGENTS.md#verification-and-device-authorization). Never restore a partial output from a failed run.

`verify-preview-assets.py` 离线核对 KaTeX、Mermaid Tiny、独立 DOMPurify、许可文件和资源清单，并检查 Tiny 内嵌的 DOMPurify 版本。`check-all.sh` 在源码检查阶段调用它。构建后可为每个渠道各传一次 `--apk <路径>`，直接核对 APK 中的 Tiny、独立净化器和许可文件与资源锁是否逐字节一致。

`build-mermaid-preview.py` 从锁定的 Mermaid 源码构建 Tiny，并使用锁定的 esbuild 和 core-js 生成 Android WebView 资源。构建环境使用 Python 3.12 以上、PyYAML 及 `config/mermaid/mermaid.lock.json` 指定的 Node 版本，显式提供 `--source-archive`、`--pnpm-archive`、`--tool-archive`、`--runtime-archive`、`--store-dir` 和 `--output`。默认从已有 pnpm store 离线安装锁定依赖，首次填充可指定 `--fetch-dependencies`。脚本禁用依赖安装钩子，核对源码构建产物和最终资产摘要。常规 APK 构建直接使用已核验的生产资源。

`python3 scripts/prepare-vad-assets.py` prepares the fixed MIT Silero VAD endpoint
model for continuous dictation using the existing speech runtime. `--verify-lock`
checks reviewed source/license metadata without downloading; `--verify` checks
prepared assets and `--apk <path>` checks packaged model/license bytes. Recognition
models remain on demand; this does not record audio or contact a speech service.

## 电脑 ADB helper 原型

支持 Android 12+ 上当前安装的 **Hilex Pro Debug / Release 单 APK**（`com.hilex.agent.pro`），电脑需要 Python 3 和已授权的 ADB。启动不依赖 `run-as`，不替用户选择手机操作插件、改变会话范围或申请系统权限。Standard 当前不装配手机操作宿主，故不提供此入口。安装与验证步骤见[使用说明](../docs/development/computer-adb-helper.md)。

```sh
python3 scripts/start-adb-helper.py --serial emulator-5554
python3 scripts/start-adb-helper.py --serial emulator-5554 --stop
```

启动命令返回后 helper 继续在手机端运行；关闭电脑终端或断开 USB 不要求重新启动。默认进程收据在 ignored `build/adb-helper/<serial>.json`，可用 `--ready-file` 指定另一路径，停止时须提供同一路径。收据不含启动凭据；停止命令核对设备本次启动身份、原 PID 和进程启动时间，不误停重启后的进程或复用该 PID 的进程。启动失败仍逐项尝试停止本次进程、清理本次临时文件；清理失败与原始启动错误分别报告。

helper 复用手机操作插件的主屏／任务屏、观察、截图、输入与授权链。已连接的 Root 优先，否则手动启动的 ADB helper 优先于 Shizuku；只在新调用选择，既有帧不跨连接迁移，显示按下述机制恢复。宿主进程退出时 helper 释放并退出，断连不会自动重放输入；需要用户再次执行启动命令，再重新观察目标。原型不含应用内无线配对、自动重启看门狗或任意 shell 接口。设计依据及参考许可见 [ADR-PERMISSIONS-001](../docs/adr/permissions/001-session-authorization.md#decision-history--2026-11-06电脑-adb-启动-helper-原型)。

此原型的独立进程初始化和 Provider 交接使用 Android 非公开平台接口。既有 Debug 设备证据来自 API 36 模拟器和 API 34 真机；Android 12+ 是本轮明确保留的范围，不代表所有版本和 OEM 已验证。接口不匹配会报告启动失败，不自动改用其他操作后端重放任务。

ADB helper 的任务屏由 Helix 持有系统显示 token：helper 重启优先接上原屏并重新观察；原屏消失后只在显式 `ui_launch` 时迁移记录的原 task，不重新启动应用。恢复线索限同一 Helix 进程与当前授权，Helix 本身退出后不保证接回旧 task。显示配置变化仍可能导致 Android 重建 Activity。

任务恢复例外按原 task 消耗，不会永久开启“允许从主屏迁移”；恢复成功后用户再把任务移回主屏，仍须遵守该设置。跨 Helix 进程恢复、手机内无线 ADB 和纯无障碍独立任务屏不在本轮实现范围。

提交的核心验证入口：

| 核心契约 | 入口 |
| --- | --- |
| 原进程停止、跨启动身份与失败清理 | `python3 -m unittest discover -s scripts/tests -p test_start_adb_helper.py` |
| Debug 入口不进入发行产物 | 成功构建后运行 `scripts/verify-variant-boundaries.sh` 和 `scripts/verify-variant-boundaries.sh --helper-release-boundary`；`check-all.sh --all` 已包含两者 |
| 后端选择、固定绑定、任务恢复权限、拒绝与未知结果 | `:extensions:mobile-use:testDebugUnitTest` |
| Binder 断连不重放 | `AdbHelperTransportDeviceTest`（注入测试，不等于真实进程死亡） |
| 任务屏正常流程、跨轮保留与撤权清理 | `BackgroundDisplayDeviceTest#productionToolsReuseDisplayAcrossTurnsAndReleaseItAfterGrantRevocation` |
| 真实模型闭环 | `MobileUseCurrentModelJourneyDeviceTest`，显式 `helixRealModel=true`，仅使用已有授权模型配置与专用测试应用 |
| Root 身份与点击／派发前拒绝 | `RootMobileUseProbeDeviceTest#applicationGrantedRootObservesAndClicksFixture`，显式 `helixRootProbe=true`；已知服务拒绝环境使用独立方法 `authorizedRootWithBlockedServicesRefusesWithoutClicking` 并另传 `helixRootServiceRefusal=true` |

设备测试按根 AGENTS 的适用授权范围运行，并传 `helix.preserveUserSettings=true`。任务屏测试以 `helixAdbHelper=true` 或 `helixRootHelper=true` 明确后端；ADB 用例报告 `ADB_HELPER_START_NOW` 后再运行上面的启动命令。异常专项由外部控制器响应 `BACKGROUND_DISCONNECT_READY`（核对原进程后终止），`helixRecovery=true` 验证接管与迁移，`helixInFlight=true` 验证实际 DOWN 后中断与持久未决记录；二者不是普通冒烟，不能无人响应就当设备失败或通过。`RECOVERY_OBSERVE` 标记给出暂停阶段和 app cache 文件：外部核对／操作专用测试 task 后删除该标记才继续，`migrated` 阶段将已恢复 task 移回主屏，`recoveredPrimaryRefused` 阶段确认未被工具移走后移回新屏。`BACKGROUND_FOCUS_WAIT` 则在核对 UNKNOWN 后创建标记。阶段编排、持续采样、环境快照和历史原始证据留在 ignored 本地目录，不作为通用 CI 或重复提交的测试框架。

`ci-run-gate.sh` 保留检查范围和退出码，委托 `ci/run_gate.py` 记录阶段时长、最后输出任务及有界超时诊断。超时返回124，取消不算通过；GitHub Android job 提供绝对截止时间，为上传预留空间。性能比较必须区分 full/debug 与冷暖缓存，不能用本机假进程测试声称远端提速。

## CI分支基线与性能诊断

日常main/dev的PR和push保留独立source/Debug门禁及verify汇总；手动full保留Release/R8完整门禁。push先寻找当前分支最近十次成功运行中、四个job（source/runtime-assets/android/verify）均成功且为当前提交祖先的基线，找不到再查询main。失败、取消、source-only、缺job、错误分支、非祖先不算基线；API异常或未找到可靠基线回退Debug，不静默跳过。每分支最多十次job查询、最多两个分支；PR仍按完整merge-base差异，手动scope不受自动分类缩小。pre-push按实际推送ref范围检查，是独立本地策略，不替代远端分支规则。

可信main/dev的非PR成功步骤可写语音/运行时缓存，Gradle缓存维持可信分支写入限制；语音键排除不参与构建的ASR README，命中仍校验。60分钟Android job内给诊断上传预留时间，监督器记录阶段耗时、最后输出任务及有界资源/线程快照；失败/取消也尝试保存profile。双渠道Lint及双ABI检查保留，不从单次任务累计时间推断可删冗余。下一次自然运行核对语音和Lint缓存，不额外触发设备或full基准。
