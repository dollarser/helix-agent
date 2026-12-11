# SHA-256 审查：构建、CI、锁清单与开发工具

审查基线为 `6a63a7f84` 所在工作树。下文的“可达”指仓库入口能调用到该逻辑；“按需”指要显式选择配方、任务、工具或环境；“测试／历史”指证据适用范围。事故单独给出处。未执行构建、下载、推送或设备测试，也未重新计算发布物的摘要。

## 构建与发布消费链

“去除”按同时撤掉字段和相应消费逻辑评估。仅删除必填锁值时，严格解析、字典取值或摘要比较往往先令构建失败。仅删除报表字段时，则应沿报告读取端判断影响。

| 可达入口 | 计算点 → 消费者（仓库相对路径和行号） | 去除后果 |
| --- | --- | --- |
| Gradle Wrapper 获取发行包 | `gradle/wrapper/gradle-wrapper.properties:4` 的 `distributionSha256Sum` 由 Wrapper 在获取分发 ZIP 时校验。 | 下载的 Gradle 分发包失去项目固定的字节身份。已解压缓存不代表本次重新验包。 |
| Gradle 依赖解析 | `gradle/verification-metadata.xml:10–6996` 中 1,661 个 `<sha256>` 行按 component/artifact 指定允许值，由 Gradle 在启用依赖验证的解析路径消费。`:4–5` 配置校验元数据、关闭签名验证。 | 单删某制品唯一允许值可令严格解析失败；关闭这层验证会失去对应依赖字节的约束，固定版本坐标仍可解析到不同字节。 |
| 依赖版本锁漂移门 | `scripts/gradle-projects.py:29–36` 按 settings 中的项目枚举根及模块 `gradle.lockfile`，哈希整份文本；`scripts/check-lockfiles.sh:20–39` 在 `--write-locks` 前后比较路径和摘要。`settings-gradle.lockfile` 不在该列表表达式中。 | 无法检测同名锁文件在重新解析后内容变化；此门与上行制品字节验证各管一层。 |
| 原生源码获取 | `app/src/main/cpp/CMakeLists.txt:24–29`（llama.cpp）和 `config/quickjs/CMakeLists.txt:7`（`build.gradle.kts:526` 选用的 Zipline／QuickJS 配方）将预期值交给 CMake `URL_HASH`。 | 获取归档时失去字节固定；版本或 URL 仍标识来源。 |
| 构建期补丁 | `app/build.gradle.kts:6` 应用 `config/jgit/reject-insecure-tls.gradle.kts:49–55`；`runtime/terminal-renderer/build.gradle.kts:33–46,155–156` 对 termlib 源码 JAR、AAR 分别选预期值。 | 移除等值门后，未经该补丁评审的上游输入可进入变换；后续结构检查只能发现它们检查到的差异。 |
| GitHub Actions 缓存 | `.github/workflows/ci.yml:89,181` 的 `hashFiles` 对锁、脚本及配置派生缓存键；`:105,197–205` 调用资产构建／复验，`:111,210` 用恢复步骤的主键保存。`scripts/ci/fetch_locked_asset.py:13–36` 对大小及分块摘要复验，以摘要命名原始下载缓存，对临时下载验后发布。 | 去掉工作流键中的内容指纹会增加跨输入复用；去掉下载字节复验才会令同大小的错误内容通过该层。语音缓存命中也执行 verify。 |
| PRoot 下载、显式重建和重锁 | `runtime/proot-app/src/main/assets/runtime/runtime-lock.json:11–87` 按组件给值。`scripts/build-proot-assets.sh:40` 固定基础镜像 digest，`:96–130,344,361–373` 校验下载组件、最终 raw tar，并打印 gzip 产物指纹；`:390,427` 在显式生成模式写回 raw tar 值。`scripts/deterministic_tar.py:23,123` 说明归档如何稳定字节。 | 失去上游组件或最终 raw tar 的独立漂移检测。gzip 日志只关联传输产物；删日志不等于关闭 raw tar 门。自动接受重建值会使校验失去独立基准。 |
| RootFS 打包与 APK 复验 | `runtime/proot-app/build.gradle.kts:27–45` → `scripts/prepare-rootfs-payload.py:35–52`，边读边算并复核解码输出；`scripts/verify-integrated-runtime-apks.py:211–233` 解开 APK 内载荷再与内置锁比较。`build.gradle.kts:710–732` 传 packaged-runtime 参数；下游 `AssetGateMain.kt:31–33,45–58` 从锁取 ABI，以空的预期摘要表做 ELF 扫描。另一个参数化门 `build.gradle.kts:734–740` → `runtime/proot-core/src/main/kotlin/com/hilex/runtime/proot/core/tools/AssetGateMain.kt:99–105,164–166,210–211` 仅在提供 `--expect-sha256` 时逐文件比较；`scripts/build-proot-assets.sh:278–279` 此调用只传 ELF 条件和路径。 | 移除准备或 APK 复验会分别留下源 tar → 编码载荷、最终打包 → 解码内容的检查空档；ELF 架构和对齐检查无法鉴别所有字节变化。 |
| Alpine 与 FFmpeg | `runtime/proot-app/build.gradle.kts:18–23,61–79` → `scripts/prepare-alpine-tools.py:12–34` 核对 `runtime/proot-app/vendor/alpine/inputs.lock.json` 中 notice、包和提取成员 → `scripts/verify-integrated-runtime-apks.py:375–383` 核对 APK 成员。`scripts/prepare-ffmpeg-proot.py:13,25–53` 固定候选包，再验证 inventory 与实际运行文件；`scripts/verify-integrated-runtime-apks.py:182` 复核打包字节。 | 只保留包名、长度或成员枚举，会放过等长替换；只核对输入包则不能发现提取、重命名和打包后发生的偏差。 |
| CLI 锁和安装基线 | `runtime/cli-app/src/main/assets/cli/cli-runtime-lock.json:1` 为单行多制品清单；`runtime/cli-app/src/main/kotlin/com/hilex/runtime/cli/app/CliRuntimeLockCodec.kt:26–27,75–83,103–112` 校验字段、规范化并计算整锁身份；同目录 `CliEmbeddedBaseline.kt:10,34` 使用。`scripts/verify-{claude,codex,copilot-sdk}-android-spike.sh` 另走按制品 ID 取锁并校验归档的实验路径，详见索引。`runtime/proot-app/src/androidTest/assets/runtime-lock.sample.json:11–37` 仅由 `runtime/proot-app/src/androidTest/kotlin/com/hilex/runtime/proot/app/ProotLockSchemaDeviceTest.kt:25,37` 当样例读取。 | 去除必填字段会破坏 CLI 锁契约；撤掉归档比较会削弱相应实验的输入身份。测试样例的占位摘要不证明实际下载通过。 |
| ASR、下载模型、TTS | `app/build.gradle.kts:289–305` 接入 preBuild。`config/asr/dependencies.lock.json:4–20` → `scripts/build-asr-assets.py:29–31,54–55,84,140–141,177`。`config/asr/model.lock.json:10–25` → `scripts/prepare-asr-download-assets.py:21–26,58–66,78–79,93`。`config/tts/model.lock.json:8–38` → `scripts/build-tts-assets.py:23,68–84,94–95,148–152`。输入签名覆盖各自的锁、配方或上游 manifest，输出清单按文件验证。 | 删除下载比对会接受错误输入；删除输入签名可能复用过期准备结果；删除输出复验可能把残缺或被替换的缓存当作当前构建输入。生成 manifest 的摘要本身不提供独立的上游信任。 |
| VAD | `config/vad/model.lock.json:6,8` → `scripts/prepare-vad-assets.py:19–36,50–51,61–63`，分别检查模型与许可证的源、准备结果及 APK 内容；`app/build.gradle.kts:306–310` 和 `scripts/check-all.sh:25,75–76,86–87` 接入。 | 同大小模型替换或许可证内容变化可漏检；删 APK 比对则无法证明最终安装包所含字节。 |
| 预览资源与 Tiny 重建 | `config/math/katex.lock.json:4–65,68`、`config/mermaid/mermaid.lock.json:8–11`、`config/svg/dompurify.lock.json:8–9` → `scripts/verify-preview-assets.py:19–22,34,55,70–75` → `scripts/check-all.sh:24,72,82`。KaTeX 查工作树，APK 分支仅枚举 Mermaid 和 DOMPurify。`config/math/katex.lock.json:2` 另记上游包摘要，该校验脚本未消费。`scripts/build-mermaid-preview.py:27–41,94,135–146` 在重建时核归档、解析依赖图、源成员、esbuild 与最终 bundle。 | 去掉文件比对将失去对预置 JS、字体、许可证或 APK 成员的相应字节检查。去掉重建输入门则降低可复现性；归档的 SHA-512 integrity 仍是单独的条件。 |
| 发布、推送和扫描 | `scripts/build-release-apks.sh:24` 生成 `apks.sha256`；`scripts/archive-release-notices.py:38,138,151,164,177` 校验补充输入，输出依赖、BOM 和 APK 身份。`scripts/check-push.py:81–90,177–186` 把工具环境指纹传给快照检查。`scripts/public_oauth.py:8–20` 用路径和匹配值摘要限定扫描例外，`scripts/public-oauth-allowlist.json:3–4` 给允许值，`scripts/check-staged.py:9`、`scripts/scan-secrets.py:6` 消费。 | 发布清单删除后，下游失去按字节核对发布物的依据；推送缓存失去工具环境区分；仅移除公开客户端例外会增加误报，保留例外却移除摘要条件则会扩大豁免范围。 |

## 事故、测试与可证明的结果

- **已记录的构建故障**：Alpine 镜像选择被写入 guest 的仓库配置，raw tar 的字节随之变化。锁拦截了产物，阻断了新设备验收。修复稳定了归档内的仓库地址，并用独立 verify 复核新锁值；记录没有把其余差异归因给某个具体包。见 `docs/bug-fixes/2026-09-05-proot-rootfs-mirror-reproducibility.md:10–25,33–39`。
- **相关的运行时误判**：仅下载 URL／来源说明变化也曾触发更新提示。修复后按实际组件身份、版本、大小、哈希等判定。此记录解释了为什么应区分整份元数据指纹与产物字节身份。见 `docs/bug-fixes/2026-10-27-preview-state-and-plugin-import.md:20`。
- **测试证据**：`scripts/tests/test_optimized_apk_boundary.py:21` 构造错误摘要，`scripts/tests/test_fixed_eval_catalog.py:156–157,174–175` 对两个冻结数据集重新计算，`scripts/tests/test_preview_assets.py:41–64,125` 构造锁和资源。断言说明覆盖对象；本次没有执行这些测试。
- **验收证据强度**：`scripts/acceptance_reports.py:208–213` 只检查实机模式字段的十六进制格式；`scripts/accept-resource-pressure.py:50–52` 对比设备 APK 与主机 APK；`scripts/owned_acceptance.py:53,127,142–144` 另核对批次、文件与各阶段日志。前者只能说明报告提供了可解析身份，后二者的等值检查才能检出错配。
- **评测与恢复**：`scripts/agent_eval.py:30–39,61–81,100–104,126` 为输入与制品建指纹，并重读证据文件；`scripts/androidworld_eval.py:100–107,122–140` 把 manifest 身份绑定到断点与结果。撤掉比较允许拼接不同候选的证据。`evals/m10/fixed-evals.sha256:1`、`evals/m10/prompt-injection.sha256:1` 是数据基准；测试报告中的 prompt、fixture 或工具配置摘要回答的是同一批评测能否比较。

## 逐处索引

下表按仓库内入口分组。一个文件内的行号依次列出直接计算、调用、字段使用或锁值位置；数据清单给首尾行与命中行数。各组说明给出消费者和去除后果。具体构建阶段及其独立检查见上表。复合名称中含 `sha256` 的字段可能仅传递既有值。历史脚本保留在树中只证明可以定位其实现，运行前提和历史执行结果需另有记录。

### 锁值、证据字段和恢复清单

构建锁的直接消费者见上表。ASR benchmark 锁供 verify_inputs 和 prepare_corpus 使用；FFmpeg recipe 供 kit、build 和 artifacts 使用。删除冻结值会破坏独立输入比对。debug/archive 中的摘要用于历史文件身份与恢复核对，删除只减少恢复依据。session-export 夹具供 validate-session-export 复算导出文本；schema 和 template 约束报告字段。

| 文件及行号 | 相关函数、字段或输入（节选） |
| --- | --- |
| `config/asr/dependencies.lock.json:4,9,14,20` | 见消费链或下方数据说明 |
| `config/asr/model.lock.json:10,15,20,25` | 见消费链或下方数据说明 |
| `config/math/katex.lock.json:2,4–65,68` | `archiveSha256`, `licenseSha256` |
| `config/mermaid/mermaid.lock.json:6–674（116 个命中行）` | `archiveSha256`, `sourceSha256`, `executableSha256`, `resolvedLockSha256` |
| `config/svg/dompurify.lock.json:8–9` | 见消费链或下方数据说明 |
| `config/tts/model.lock.json:8,13,18,23,28,33,38` | 见消费链或下方数据说明 |
| `config/vad/model.lock.json:6,8` | `licenseSha256` |
| `evals/m10/fixed-evals.sha256:1` | 见消费链或下方数据说明 |
| `evals/m10/prompt-injection.sha256:1` | 见消费链或下方数据说明 |
| `evals/m10/run-metadata.template.json:4,10` | `datasetSha256`, `REQUIRED_SHA256`, `promptSha256`, `REQUIRED_PER_CASE_SHA256` |
| `evals/trajectory/evidence-v1.schema.json:32–33` | 见消费链或下方数据说明 |
| `gradle/verification-metadata.xml:10–6996（1661 个命中行）` | 见消费链或下方数据说明 |
| `runtime/cli-app/src/main/assets/cli/cli-runtime-lock.json:1` | 见消费链或下方数据说明 |
| `runtime/proot-app/src/androidTest/assets/runtime-lock.sample.json:11,25,37` | 见消费链或下方数据说明 |
| `runtime/proot-app/src/main/assets/runtime/runtime-lock.json:11,30,49,68,87` | 见消费链或下方数据说明 |
| `runtime/proot-app/vendor/alpine/inputs.lock.json:7–81（14 个命中行）` | `noticeSha256` |
| `scripts/debug/archive/2026-09-16-doc-maintenance-inventory.json:5–59（10 个命中行）` | 见消费链或下方数据说明 |
| `scripts/debug/archive/2026-09-16-wip-inventory.json:9–309（76 个命中行）` | 见消费链或下方数据说明 |
| `scripts/debug/archive/2026-10-05-obsolete-files.json:6–1194（199 个命中行）` | 见消费链或下方数据说明 |
| `scripts/debug/archive/2026-10-10-historical-version-retirement.json:6–433（63 个命中行）` | 见消费链或下方数据说明 |
| `scripts/debug/archive/2026-10-10-retired-scripts.json:4–3127（394 个命中行）` | `archiveSha256`, `gitSourceSha256` |
| `scripts/experiments/asr-benchmark/inputs.lock.json:7–470（93 个命中行）` | `corpusSha256` |
| `scripts/experiments/ffmpeg/ffmpeg-ready/recipe.json:8–17,36–38` | `before_sha256`, `after_sha256` |
| `scripts/fixtures/session-export-current.jsonl:2,4–6,8,10–12` | `sourceSha256`, `exportedSha256`, `promptFingerprint` |
| `scripts/fixtures/session-export-v1.jsonl:2,4–6,8,10–13` | `sourceSha256`, `exportedSha256`, `promptFingerprint` |
| `scripts/public-oauth-allowlist.json:3–4` | 见消费链或下方数据说明 |

### 说明与可复现配方

说明中的命令、参考值用于人工复算。删除说明只损失复算线索；确定性打包逻辑的改变则会改变锁定内容。

| 文件及行号 | 相关函数、字段或输入（节选） |
| --- | --- |
| `config/asr/README.md:3` | 说明或配方 |
| `config/jgit/README.md:4` | 说明或配方 |
| `scripts/debug/2026-09-10/README.md:62` | 说明或配方 |
| `scripts/debug/2026-09-16/hxa209-seccomp-poc/REVIEW.md:35,42` | 说明或配方 |
| `scripts/debug/2026-09-22/deep-review/README.md:7` | 说明或配方 |
| `scripts/deterministic_tar.py:5,23,27,123` | 解释 raw tar 与 gzip 的可复现性，实际摘要由外层构建脚本计算。 |
| `scripts/device_baseline/README.md:192` | `manifestSha256`, `SHA256_OF_THE_FROZEN_MANIFEST_BYTES` |
| `scripts/experiments/asr-benchmark/README.md:7` | 说明或配方 |
| `scripts/experiments/ffmpeg/README.md:12` | 说明或配方 |
| `scripts/experiments/ffmpeg/ffmpeg-ready/NOTICE.txt:51` | 说明或配方 |
| `scripts/experiments/quickjs-async/README.md:7,26` | 说明或配方 |
| `scripts/fixtures/connectors/README.md:6` | 说明或配方 |

### 构建、维护与独立工具

构建脚本、门禁和手动命令按各自入口消费。connector-samples 检查样本复制前后与清单是否一致，inspect-runtime-inputs 对路径和内容做聚合；移除后无法复核工作集。validate-session-export 校验导出字节与内容引用；移除会接受内容与引用不符的导出。reference reset 涉及旧引用列名，单列该字段不构成一次摘要计算。

| 文件及行号 | 相关函数、字段或输入（节选） |
| --- | --- |
| `.github/workflows/ci.yml:89,181` | 运行时下载与语音准备缓存键；内容验收由后续脚本承担。 |
| `app/src/main/cpp/CMakeLists.txt:27` | 说明或配方 |
| `build.gradle.kts:736` | 任务描述；实际传参见上方 PRoot 消费链。 |
| `config/jgit/reject-insecure-tls.gradle.kts:52,55` | 变换前核对锁定 JGit 输入，值不符会阻断补丁。 |
| `config/quickjs/CMakeLists.txt:7` | 说明或配方 |
| `gradle/wrapper/gradle-wrapper.properties:4` | Wrapper 下载 Gradle 分发 ZIP 的期望值。 |
| `runtime/terminal-renderer/build.gradle.kts:37,39,43` | 先按文件名选择 termlib 期望值，再校验制品。 |
| `scripts/archive-release-notices.py:23–26,37–38,56,128,138,151,164,169,177,179,205` | `sha`, `record`, `collect`, `main` |
| `scripts/build-asr-assets.py:29,31,54–55,84,140–141,177` | `digest`, `input_signature`, `verify_outputs`, `build` |
| `scripts/build-mermaid-preview.py:26–27,32–33,38,41,94,135,138,145–146` | `digest`, `verified_archive`, `member`, `prepare_workspace`, `build` |
| `scripts/build-proot-assets.sh:16,40,96–98,104,110,118,123,126,130,344,361–362,370,372–373,390,427,432` | 基础镜像、上游组件、raw tar 与压缩副本分别见构建链。 |
| `scripts/build-release-apks.sh:24` | `destination` |
| `scripts/build-tts-assets.py:21,23,69–71,94–95,148,152` | `sha`, `signature`, `build` |
| `scripts/check-lockfiles.sh:20,24,35,37,39` | 重新解析前后比较锁文件快照。 |
| `scripts/check-push.py:81,90,177` | `fingerprint`, `run` |
| `scripts/check-staged.py:9,41` | 调用 sanitize，仅对精确命中的公开客户端声明应用扫描例外。 |
| `scripts/ci/fetch_locked_asset.py:2,13,16,20,23–25,27–28,30,36,55,59` | `matches`, `fetch`, `main` |
| `scripts/connector-samples.py:34–35,50,60,66,68,92` | `digest`, `prepare`, `verified_inputs` |
| `scripts/connectors/inspect-runtime-inputs.py:15,28,38` | `manifest_sha256` |
| `scripts/fetch-hxa-125-samples.py:21,35,39` | 预设值校验下载样本，报告记录下载身份；删比较可引入其他样本。 |
| `scripts/gradle-projects.py:36` | `main` |
| `scripts/maintenance/prepare-reference-reset.py:20` | `referenceContentSha256` |
| `scripts/prepare-alpine-tools.py:13–14,23–24,34` | `verify`, `prepare` |
| `scripts/prepare-asr-download-assets.py:20–21,25–26,58–60,66` | `sha`, `inputs`, `prepare` |
| `scripts/prepare-ffmpeg-proot.py:13,24–25,31,44,53,90` | `digest`, `validated_entries`, `prepare` |
| `scripts/prepare-rootfs-payload.py:35,38,46,52` | `prepare` |
| `scripts/prepare-vad-assets.py:18–19,24,26,34,36,50–51,61,63` | `digest`, `specification`, `verify`, `prepare`, `verify_apk` |
| `scripts/prepare-workbuddy-samples.py:34–35` | `prepare`。样本准备清单及终端输出记录复制字节，移除后难以复核样本身份。 |
| `scripts/public_oauth.py:16` | `sanitize`, `replace` |
| `scripts/scan-secrets.py:6,25` | 调用 sanitize，仅对精确命中的公开客户端声明应用扫描例外。 |
| `scripts/validate-session-export.py:66,70,73,155` | `content_statistics`, `validate` |
| `scripts/verify-integrated-runtime-apks.py:174,182,219,233,383` | `verify_media_payload`, `verify_rootfs_payload`, `verify` |
| `scripts/verify-preview-assets.py:19,22,34,55,74` | `verify_math`, `verify_mermaid`, `verify_svg`, `verify_apk` |

### 按需实验与候选包验证

显式运行。FFmpeg 各阶段从锁定源码到 builder、配方、测量和成品形成证据链，改动后旧测量可能误用于新包。QuickJS 探针按固定归档构建。ASR benchmark 将语料、模型与设备结果绑定；删去核对会使输入漂移无从判断。spike 里的校验只作用于该工具读到的样本。

| 文件及行号 | 相关函数、字段或输入（节选） |
| --- | --- |
| `scripts/audit-dsh-subscriptions-spike.sh:64` | `package_json`。打印包配置、许可证和认证存储的文件指纹；仅审查命令，未读取其目标数据。 |
| `scripts/experiments/asr-benchmark/device.py:56,59,61,64–65,85` | `main` |
| `scripts/experiments/asr-benchmark/prepare_corpus.py:22,47,60,80` | `main`, `write` |
| `scripts/experiments/asr-benchmark/verify_inputs.py:9–10,19,26,36` | `digest`, `verify_inputs` |
| `scripts/experiments/ffmpeg/build-ffmpeg-plus.py:154` | `build` |
| `scripts/experiments/ffmpeg/ffmpeg-lite-experiment.py:22,48–49,88,99` | `digest`, `prepare`, `build` |
| `scripts/experiments/ffmpeg/ffmpeg-plus-sources.py:15,25–33,36–37,58–59,73–74` | `digest`, `main` |
| `scripts/experiments/ffmpeg/ffmpeg-ready/artifacts.py:24–26,29,52,92,109,121–125,143,165,174` | `verify_build`, `zip_bytes`, `measure`, `validate_test_evidence`, `package` |
| `scripts/experiments/ffmpeg/ffmpeg-ready/build.py:22,33,41,43,51,109–110,115,199` | `archive_for`, `snapshot`, `toolchain`, `build` |
| `scripts/experiments/ffmpeg/ffmpeg-ready/kit.py:25–26,33–34,61` | `digest`, `identity`, `tree_manifest` |
| `scripts/experiments/ffmpeg/ffmpeg-ready/source_patches.py:16,19,22,30–31` | `apply_patch`, `patched_source`。同时固定 patch 和修改前后文件，删其中一步会留下不同的输入／输出空档。 |
| `scripts/experiments/ffmpeg/measure-ffmpeg-lite.py:22–23,71,91,97` | `sha`, `measure`。测量报告绑定文件大小与实际二进制，删除后旧报告可能误用于新候选。 |
| `scripts/experiments/ffmpeg/measure-ffmpeg-plus.py:50` | 测量报告绑定文件大小与实际二进制，删除后旧报告可能误用于新候选。 |
| `scripts/experiments/ffmpeg/package-ffmpeg-plus.py:28,73,97,108` | 核对候选文件并生成包内清单，缺失后打包内容不能与测量结果对应。 |
| `scripts/experiments/ffmpeg/probe-ffmpeg-plus-android.py:101` | `setup`。部署前比较暂存文件与测量记录，删除后可能探测到其他构建。 |
| `scripts/experiments/ffmpeg/smoke-ffmpeg-lite.py:114,119` | `main`, `protect_output`。对受保护文件做前后比对，移除后无法检出意外修改。 |
| `scripts/experiments/quickjs-async/build-android.sh:18–19,66` | `probe`。桌面／Android 探针输入及输出身份随产物清单传给设备 runner。 |
| `scripts/experiments/quickjs-async/native.sh:6,10` | 固定源码归档或 Maven 输入的期望值交给 fetch 校验。 |
| `scripts/experiments/quickjs-async/run-android.sh:17,25–26` | `file`、`destination`。先校验本地产物清单，再核对 adb 传输前后的探针文件。 |
| `scripts/experiments/quickjs-async/run.sh:9,11–12` | 固定源码归档或 Maven 输入的期望值交给 fetch 校验。 |
| `scripts/verify-claude-android-spike.sh:12,19` | `archive` |
| `scripts/verify-codex-android-spike.sh:11,18` | `archive` |
| `scripts/verify-copilot-sdk-android-spike.sh:15,19` | `archive` |

### 测试断言与夹具

测试构造或破坏锁、制品、请求和报告身份，再调用被测工具；删除断言将失去相应回归覆盖。fixture server 等产生模拟证据，移除字段可能让对应恢复或验收用例无法运行。

| 文件及行号 | 相关函数、字段或输入（节选） |
| --- | --- |
| `scripts/experiments/asr-benchmark/test_inputs.py:20,33–34` | `setUp`, `freeze` |
| `scripts/experiments/ffmpeg/ffmpeg-ready/test_contract.py:126–128,131,153` | `test_passing_count_cannot_certify_another_binary`, `test_identical_payload_has_deterministic_zip` |
| `scripts/experiments/ffmpeg/ffmpeg-ready/test_media.py:338–340` | `main` |
| `scripts/fixtures/conversation/input-recovery.py:321` | `close` |
| `scripts/fixtures/conversation/input-server.py:46,55,61` | `chat` |
| `scripts/fixtures/extensions/restart-recovery.py:18,54–55` | `allPhasesSha256`, `verificationSha256` |
| `scripts/fixtures/product/collect-artifacts.py:45` | `content` |
| `scripts/tests/soak/test-run-ev04-mainapp-soak-logic.py:246–247,253–257` | `t_fixed_identity` |
| `scripts/tests/test_acceptance_matrix.py:67` | `test_plan_binds_current_methods_and_source_without_launching` |
| `scripts/tests/test_agent_eval.py:147–148,198,201,204,207,244,247` | `test_three_fixed_suite_formats_preserve_raw_and_strip_text`, `test_host_manifest_tracks_relocated_sources_and_build_changes_but_not_outputs`, `test_manifest_includes_untracked_and_tracked_deletion` |
| `scripts/tests/test_alpine_tools_package.py:21,30,38,43,46` | `test_clean_extraction_and_rebuild`, `test_corrupt_package_member_or_license_fails_before_writing` |
| `scripts/tests/test_androidworld_eval.py:85–86` | `test_resume_validates_identity_and_keeps_denominator` |
| `scripts/tests/test_asr_assets.py:52` | `test_prepared_cache_requires_complete_outputs_and_matching_files` |
| `scripts/tests/test_asr_download_assets.py:46` | `test_model_urls_are_pinned_and_match_the_qualified_size` |
| `scripts/tests/test_ci_asset_cache.py:19,30,42,65` | `test_verified_hit_needs_no_network`, `test_corrupt_hit_is_replaced_only_by_verified_download`, `test_bad_download_or_network_failure_never_publishes`, `test_relocated_asset_still_requires_exact_content_and_preserves_destination` |
| `scripts/tests/test_connector_samples.py:37` | `test_prepare_is_byte_exact_and_rejects_changed_targets_before_copying` |
| `scripts/tests/test_ffmpeg_proot_package.py:33` | `test_encoder_fix_recipe_patch_and_license_are_distributed` |
| `scripts/tests/test_ffmpeg_source_patches.py:20–21,35–36,64,71,78` | `sha`, `fixture`, `test_unapproved_path_is_rejected`, `test_wrong_output_digest_cannot_be_certified`, `test_packaged_patch_is_pinned_and_removes_encoder_preflight` |
| `scripts/tests/test_fixed_eval_catalog.py:56,118,126,137,148–149,156–157,174–175` | `test_live_goal_device_verifier_accepts_current_dataset_digest`, `test_review_artifacts_are_private_exclusive_and_bound_to_final_answer`, `test_metadata_template_requires_every_reproduction_fact`, `test_dataset_digest_is_stable`, `test_prompt_injection_matrix_covers_ingresses_and_authority_invariants` |
| `scripts/tests/test_optimized_apk_boundary.py:21` | `archive` |
| `scripts/tests/test_owned_acceptance.py:9,71` | `test_owned_artifact_and_method_integrity` |
| `scripts/tests/test_preview_assets.py:41–42,52,64,125` | `setUp`, `test_relocking_old_embedded_purifier_still_fails` |
| `scripts/tests/test_product_journeys.py:63–64,106–107,201–202,235–236` | `test_synthetic_evidence_cannot_be_promoted_to_real`, `test_unclosed_owner_in_real_mode`, `test_real_pass_despite_failed_raw_log_rejected`, `test_all_mandatory_skipped_returns_nonzero` |
| `scripts/tests/test_public_oauth.py:8,19–20,22,24` | `test_exact_declarations_only` |
| `scripts/tests/test_push_gate.py:94,156,160,183,188` | `test_same_head_different_destinations_keep_each_scope`, `test_all_refs_deletion_tags_and_exact_oid_are_processed`, `test_invalid_refs_baselines_and_api_failures_block` |
| `scripts/tests/test_real_task_baseline.py:24` | `setUp` |
| `scripts/tests/test_reference_reset.py:27` | `setUp` |
| `scripts/tests/test_rootfs_payload.py:29` | `fixture` |
| `scripts/tests/test_soak_runner.py:38` | `test_artifact_preflight_only_reads_paths_and_hashes` |
| `scripts/tests/test_terminal_reports.py:145–146,162–163` | `test_unclosed_owner_in_real_mode`, `test_terminal_real_pass_with_declared_metrics_and_failed_log_rejected` |
| `scripts/tests/test_vad_assets.py:28,51` | `test_model_and_apk_damage_are_rejected`, `test_lock_rejects_oversized_model_or_changed_license` |

### 按需设备验收与报告

执行条件依赖相应设备或批次。设备端 sha256sum 与主机摘要作等值断言的入口会在错装时失败；只把 APK、diff、日志或响应摘要写入结果的入口仅提供事后关联。删除前者会放过错配，删除后者会让报告难以复核。

| 文件及行号 | 相关函数、字段或输入（节选） |
| --- | --- |
| `scripts/accept-conversation-interaction.py:169,366` | `storage_methods`, `main` |
| `scripts/accept-hxa-125-sample.sh:8,22` | 主机计算指定样本，作为 instrumentation 参数供设备用例核对。 |
| `scripts/accept-resource-pressure.py:50–52` | `main` |
| `scripts/acceptance_reports.py:195–196,208–209,212–213,302–303` | `validate`, `build_markdown_report` |
| `scripts/collect-account-service-evidence.py:31` | `data`。验收记录保存本轮 APK 身份；删字段会失去按字节追溯候选的依据。 |
| `scripts/diagnostics/run-jni-reference-trace.py:44,134–135` | `agent_sha256`, `apk_sha256` |
| `scripts/owned_acceptance.py:53,103–104,127,142–144,166` | `verify_manifest_batch`, `sha256`, `collect_owned` |
| `scripts/run-a2a-process-kill.py:164–165` | 设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 |
| `scripts/run-acceptance-matrix.py:19,66,133` | `methods_for`, `main` |
| `scripts/run-android-test-attempt.py:46,66` | 绑定工作树 diff 与结果 XML，删除后不能复核本轮输出。 |
| `scripts/run-browser-autofill-soak.py:177,207–209,216` | `build_identity`, `snapshot_and_install` |
| `scripts/run-browser-goal-process-kill.py:122–123` | 设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 |
| `scripts/run-cli-goal-process-kill.py:35–36` | 设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 |
| `scripts/run-cli-owner-process-kill.py:34–35` | 设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 |
| `scripts/run-cli-result-owner-kill.py:57,88–89` | `verify_expired_cleanup`, `main`。设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 第 57 行另断言过期记录没有输出摘要。 |
| `scripts/run-ev04-mainapp-soak.py:33,189,198,206–207,210,414–415,421,423,433,463–464` | `build_fixed_identity`, `_installed_artifact`, `_local_apk_sha`, `build_identity` |
| `scripts/run-file-goal-process-kill.py:109–110` | 设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 |
| `scripts/run-file-publish-process-kill.py:64–65` | 设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 |
| `scripts/run-goal-deletion-process-kill.py:59` | 记录本地 APK 指纹；该行没有核对已安装 APK。 |
| `scripts/run-hxa103-browser-soak.py:12,258,264,266,288,296` | `_installed_artifact`, `build_identity` |
| `scripts/run-javascript-process-kill.py:183–184` | 设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 |
| `scripts/run-mcp-process-kill.py:150–151` | 设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 |
| `scripts/run-mobile-use-force-stop.sh:69,89,91` | `apk` |
| `scripts/run-model-stream-process-kill.py:156` | 记录本地 APK 指纹；该行没有核对已安装 APK。 |
| `scripts/run-owned-acceptance-emulator.py:45,181–183` | `run` |
| `scripts/run-owned-emulator.py:100` | `run` |
| `scripts/run-proot-goal-delivery-failure.py:38–39` | 设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 |
| `scripts/run-proot-goal-process-kill.py:213–214` | 设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 |
| `scripts/run-proot-owner-process-kill.py:36–37` | 设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 |
| `scripts/run-release-smoke.py:117` | 验收记录保存本轮 APK 身份；删字段会失去按字节追溯候选的依据。 |
| `scripts/run-ui-goal-process-kill.py:166–167` | 设备端已安装 APK 与主机候选逐字节身份比较；删除后错装也可继续验收。 |
| `scripts/verify-product-journeys.py:60–61,184–185` | `verify_product_journeys` |
| `scripts/verify-terminal-runtime.py:73–74,235–236` | `verify_terminal_runtime` |

### 评测、断点及数据身份

消费者为评测聚合、同批次恢复、分组比较或基线结果。删除比较可能混入其他数据、候选或检查器的结果；删除单向记录则损失溯源。

| 文件及行号 | 相关函数、字段或输入（节选） |
| --- | --- |
| `scripts/agent_eval.py:30–31,39,61,64,81,126,165–166` | `digest`, `fingerprint`, `source_manifest`, `artifact`, `validate`, `normalize_m10` |
| `scripts/androidworld_eval.py:14–15,100–101,104,107,122,134,140` | `digest`, `__init__`, `record`, `summary` |
| `scripts/device_baseline/manifest.py:185,191,208,212` | 排序后的类清单文本 → manifest 与终端报告，用于识别测试集合。 |
| `scripts/device_baseline/real_tasks.py:43,70,129` | `freeze_manifest`, `summarize` |
| `scripts/device_baseline/run.py:319,325` | `main` |
| `scripts/live_agent_core_review.py:41,43–44` | `save_review` |
| `scripts/run-agent-eval-host.py:80,83,92` | `main` |
| `scripts/run-agent-eval.py:41` | `main` |
| `scripts/run-hxa100-provider-evals.py:41,71,84–87,135–136,153,162` | `main` |
| `scripts/run-live-agent-core.py:159–160,175,179,204,207,210,225,246–247` | `sha256sum`, `goalDatasetSha256`, `datasetSha256`, `promptSha256`, `datasetPromptSha256`, `fixtureContextSha256` |

### 历史诊断与一次性验收

按文件所指历史用例手动运行。归档、snapshot 和 summarize 的输出供人工或后续汇总复核；删摘要会失去内容身份。verify、compare 或 recovery 中的等值断言另承担错配检测。此组不证明今天仍具备当时的工具链、设备或输入。

| 文件及行号 | 相关函数、字段或输入（节选） |
| --- | --- |
| `scripts/debug/2026-09-10/run-hxa184-modules.py:42,78` | `apk`。同一 APK 在运行前后重算并比较，删检查会漏掉轮次间变化。 |
| `scripts/debug/2026-09-10/run-physical-app-regression.py:21,26–27` | `apk`。比较复制出的 APK 与选定候选并记录结果，删除后难以检出候选错配。 |
| `scripts/debug/2026-09-10/run-physical-codex-chat.py:45` | `testSha256`。验收记录保存本轮 APK 身份；删字段会失去按字节追溯候选的依据。 |
| `scripts/debug/2026-09-10/run-physical-library-regression.py:14,21,49–51` | `apkSha256`。比较复制出的 APK 与选定候选并记录结果，删除后难以检出候选错配。 |
| `scripts/debug/2026-09-10/run-physical-permission-ui.py:38` | `apk`。验收记录保存本轮 APK 身份；删字段会失去按字节追溯候选的依据。 |
| `scripts/debug/2026-09-10/run-physical-reasoning-ui.py:38` | `apk`。验收记录保存本轮 APK 身份；删字段会失去按字节追溯候选的依据。 |
| `scripts/debug/2026-09-10/run-physical-recovery.py:28–29` | `apk`。验收记录保存本轮 APK 身份；删字段会失去按字节追溯候选的依据。 |
| `scripts/debug/2026-09-10/run-physical-root-policy.py:18` | `apk`。验收记录保存本轮 APK 身份；删字段会失去按字节追溯候选的依据。 |
| `scripts/debug/2026-09-15/verify-jgit-patch.py:36,38` | `artifact`。计算补丁产物摘要并比较各结果，省略后无法检出产物间差异。 |
| `scripts/debug/2026-09-16/archive-takeover-debug.py:29,32–33` | `source`、`destination`。复制后核对归档／快照，缺少比较时复制失真可漏检。 |
| `scripts/debug/2026-09-16/hxa209-seccomp-poc/build-poc-tools.sh:22` | `OUT`。分别输出主机探针与设备文件指纹，供实验者核对实际二进制。 |
| `scripts/debug/2026-09-16/hxa209-seccomp-poc/verify-owned.sh:25` | `p`。分别输出主机探针与设备文件指纹，供实验者核对实际二进制。 |
| `scripts/debug/2026-09-16/preserve-harness-worktree.py:18–19,41–42,45,73` | `digest`, `preserve`。归档清单保存每个输入的大小与指纹，删除后恢复时只剩路径等弱标识。 |
| `scripts/debug/2026-09-16/verify-jgit-android-artifact.py:8,24` | `original`、`artifact`。先核对上游 JAR，再登记补丁产物；删门会让不同输入得到相同资格。 |
| `scripts/debug/2026-09-17/inspect-latest-conversation.py:31` | `data`。为所取快照逐项建指纹，减去后难以复核分析输入。 |
| `scripts/debug/2026-09-17/p0/run-device.py:44` | 验收记录保存本轮 APK 身份；删字段会失去按字节追溯候选的依据。 |
| `scripts/debug/2026-09-17/read-conversation-evidence.py:26,29` | `raw`。校验按摘要寻址的路径和所读原始字节，缺失时错内容可冒充该引用。 |
| `scripts/debug/2026-09-17/read-conversation-limits.py:28` | `encoded`。把编码后的模型身份散列为偏好键，删计算无法查到同一上下文配置。 |
| `scripts/debug/2026-09-18/apk-upgrade-after.py:29–30,38,41,48,53,66–67,75–76` | `digest`, `installed`。升级验收按阶段记录日志身份，缺失后难以比对验证阶段的日志。 |
| `scripts/debug/2026-09-18/compare-196-apks.py:15` | `left`、`right`。比较两个 APK 的同名成员，删掉后会漏掉同名等长替换。 |
| `scripts/debug/2026-09-18/run-191-theme-device.py:70` | 验收记录保存本轮 APK 身份；删字段会失去按字节追溯候选的依据。 |
| `scripts/debug/2026-09-18/verify-196-owner-death.py:53` | `outputManifestSha256`。断言记录含输出 manifest 摘要；此处只证明字段存在。 |
| `scripts/debug/2026-09-20/check-theme-artifact-reuse.py:14` | `path`。重算候选文件以判定主题验证可否复用，删除后可能复用其他候选。 |
| `scripts/debug/2026-09-20/inspect-termlib-source.py:10,15–16,23` | `data`。读取归档后按固定预期值验源；缺失时未评审版本可进入探针。 |
| `scripts/debug/2026-09-20/inspect-termlib.py:23` | `data`。按下载项记录 URL、大小与摘要，缺失时无法复核实验输入。 |
| `scripts/debug/2026-09-20/prepare-termlib-close-probe.py:10–11` | `archive`。读取归档后按固定预期值验源；缺失时未评审版本可进入探针。 |
| `scripts/debug/2026-09-20/pty-spike/src/main/java/com/helix/spike/termlib/PtyRuntime.kt:32` | 重算 loader 与安装目录副本并比较（第 33 行）；删除后测试可使用不同 loader。 |
| `scripts/debug/2026-09-21/compare-product-file-fixture.py:10,24–25` | `source_sha256`。按计划重算 fixture 源，防止在源已变更后比较结果。 |
| `scripts/debug/2026-09-21/git-release-follow-up.py:103,119` | `releaseApkSha256`。报告绑定发行 APK 或签名前后两份 APK，删除后不能按字节区分候选。 |
| `scripts/debug/2026-09-21/run-git-release-matrix.py:32–33` | `unsignedSha256`, `signedSha256`。报告绑定发行 APK 或签名前后两份 APK，删除后不能按字节区分候选。 |
| `scripts/debug/2026-09-21/run-oauth-boundary-probe.py:29–30,33` | `source_sha256`, `class_sha256`。探针传入源码和编译 class 身份，缺失后难以确认测试实际加载的候选。 |
| `scripts/debug/2026-09-21/run-terminal-actual-duration.py:95,100,182,219` | `identity` |
| `scripts/debug/2026-09-21/snapshot-acceptance-source.py:18,24,30` | `source_sha256`。冻结源文件／探针输入供后续比对；缺失时结果难以绑定同一工作树。 |
| `scripts/debug/2026-09-21/summarize-product-matrix.py:12,39–40,51–52,68–70` | `source_sha256`, `verificationSha256`, `allPhasesSha256`。汇总或基线检查重算 APK，删除后不能独立复核声明的候选。 |
| `scripts/debug/2026-09-22/accept-hxa214-storage.py:36` | 冻结源文件／探针输入供后续比对；缺失时结果难以绑定同一工作树。 |
| `scripts/debug/2026-09-22/accept-hxa215-storage.py:39` | 冻结源文件／探针输入供后续比对；缺失时结果难以绑定同一工作树。 |
| `scripts/debug/2026-09-22/archive-branch-convergence-evidence.py:18–19,31,62–63,67–68,72,128` | `sha256`, `files`, `verify_existing_manifest`, `clone_archive`。归档清单保存每个输入的大小与指纹，删除后恢复时只剩路径等弱标识。 |
| `scripts/debug/2026-09-22/archive-worktree-evidence.py:18–19,31,90` | `sha256`, `files`, `main`。归档清单保存每个输入的大小与指纹，删除后恢复时只剩路径等弱标识。 |
| `scripts/debug/2026-09-22/deep-review/prepare-review.py:24,43` | 冻结源文件／探针输入供后续比对；缺失时结果难以绑定同一工作树。 |
| `scripts/debug/2026-09-22/deep-review/verify-review.py:17,41` | 重读生产源与探针输入比对冻结清单，移除会漏报审查期间漂移。 |
| `scripts/debug/2026-09-22/snapshot-main-worktree.py:24,48` | `state`, `main`。复制后核对归档／快照，缺少比较时复制失真可漏检。 |
| `scripts/debug/2026-09-22/summarize-branch-convergence.py:18,84,160` | `recovery_evidence`, `summarize`。汇总者重读证据并比较，省略比对会接受已被替换的输入。 |
| `scripts/debug/2026-09-22/summarize-input-delivery-acceptance.py:40,60` | `summarize`。汇总者重读证据并比较，省略比对会接受已被替换的输入。 |
| `scripts/debug/2026-09-22/verify-ui-refactor.sh:10` | 冻结源文件／探针输入供后续比对；缺失时结果难以绑定同一工作树。 |
| `scripts/debug/2026-09-27/audit-hxa227-baseline.py:17` | 汇总或基线检查重算 APK，删除后不能独立复核声明的候选。 |
| `scripts/debug/2026-09-27/summarize-hxa210.py:27,29` | `apkSha256`。宿主汇总写入制品或源输入身份；移除后丢失跨报告对应关系。 |
| `scripts/debug/2026-09-27/summarize-hxa227-device.py:25,33` | 结束时核对源清单／冻结输入，删比较可混入验收期间变化。 |
| `scripts/debug/2026-09-27/verify-hxa227-full-baseline.py:26,38` | `class_list_sha256`。类清单及来源写入基线，删除后无法定位同一套用例。 |
| `scripts/debug/2026-09-28/prepare-local-model.py:11,20,23–24` | 模型文件与预期摘要比较；移除会让准备或设备用例接受不同权重。 |
| `scripts/debug/2026-09-28/prepare-qwen17.py:6,10,13` | 模型文件与预期摘要比较；移除会让准备或设备用例接受不同权重。 |
| `scripts/debug/2026-09-28/prepare-qwen4.py:8,15,19` | 模型文件与预期摘要比较；移除会让准备或设备用例接受不同权重。 |
| `scripts/debug/2026-09-28/record-model-provenance.py:6–8` | 模型文件与预期摘要比较；移除会让准备或设备用例接受不同权重。 |
| `scripts/debug/2026-09-28/run-androidworld-pilot.py:52` | `source_sha256`。数据、源码或候选指纹随实验记录进入后续比较；删除后运行身份难以复核。 |
| `scripts/debug/2026-09-28/run-bfcl-diagnostic.py:30,35,41` | `path`、`answer`。数据、源码或候选指纹随实验记录进入后续比较；删除后运行身份难以复核。 |
| `scripts/debug/2026-09-28/run-p3-local-model-install.py:62,73` | 模型文件与预期摘要比较；移除会让准备或设备用例接受不同权重。 |
| `scripts/debug/2026-09-28/run-p4-first-success.py:61,74` | 模型文件与预期摘要比较；移除会让准备或设备用例接受不同权重。 |
| `scripts/debug/2026-09-28/run-p5-sglang-suites.py:157,161,178,180` | 数据、源码或候选指纹随实验记录进入后续比较；删除后运行身份难以复核。 |
| `scripts/debug/2026-09-28/run-real-model-followup.py:16,22` | 模型文件与预期摘要比较；移除会让准备或设备用例接受不同权重。 |
| `scripts/debug/2026-09-29/hxa225-host-evidence.py:13–14,54,60–61,65` | `digest`, `collect`。宿主汇总写入制品或源输入身份；移除后丢失跨报告对应关系。 |
| `scripts/debug/2026-10-02/freeze-hxa241-device-inputs.py:13,15,23,29,32` | `digest`, `snapshot`。记录设备批次 APK 或工作树差异的身份，移除会失去批次输入依据。 |
| `scripts/debug/2026-10-02/hxa241-emulator-acceptance.py:38,40,68,75,90` | `digest`, `prepare`, `suite`。记录设备批次 APK 或工作树差异的身份，移除会失去批次输入依据。 |
| `scripts/debug/2026-10-02/hxa241-final-suite-after.py:45` | 结束时核对源清单／冻结输入，删比较可混入验收期间变化。 |
| `scripts/debug/2026-10-02/hxa241-recovery-acceptance.py:34` | 记录设备批次 APK 或工作树差异的身份，移除会失去批次输入依据。 |
| `scripts/debug/2026-10-02/summarize-hxa242-host.py:19,21–22,69,73–74,81,88` | `identity`, `main`。宿主汇总写入制品或源输入身份；移除后丢失跨报告对应关系。 |
| `scripts/debug/2026-10-03/summarize-hxa243-host.py:20,22–23,88,115,118,125,130,156,158` | `identity`, `collect`, `main`。宿主汇总写入制品或源输入身份；移除后丢失跨报告对应关系。 |
| `scripts/debug/2026-10-10/discovery-guidance-comparison.py:62,86` | `testSha256`, `appSha256`。验收记录保存本轮 APK 身份；删字段会失去按字节追溯候选的依据。 |

## 覆盖与限制

逐文件索引列出 234 个 Git 跟踪文件。按 Git 跟踪路径检查 `scripts/`（含 debug、archive、experiments、fixtures 和 tests）、项目构建脚本、CMake、Wrapper、工作流以及直接引用的锁文件。索引覆盖显式算法名、`shasum`、`hashFiles`、固定十六进制值，以及已定位的 helper 和间接消费者。重复锁值按消费链归并。`gradle.lockfile` 固定解析版本，Git 对象 ID、Action 的提交 pin、SHA-512 SRI、CRC 和设备 build fingerprint 有各自语义。

本机忽略的 `scripts/local/debug/` 与 `scripts/local/archive/` 另有历史脚本。以本机行号为例，`scripts/local/archive/2026-09-20/run-ordinary-terminal.py:88–93` 和 `scripts/local/archive/2026-09-21/run-dual-terminal-main-death.py:100` 计算终端执行记录的指纹供前后比较；`scripts/local/debug/2026-12-06/log-rework-final-matrix.py:63` 读取已安装 APK 摘要；`scripts/local/debug/2026-12-09/vision-final-device-check.py:8–10,22` 核对候选与图像字节。这些检查移除后，历史工具分别失去识别执行记录变化、错装或传输差异的依据。它们没有本基线可重现的 Git 行号；本清单不把本机文件逐名登记为仓库入口。未遍历已删除的 Git 历史、私有 profile、密钥、签名材料、实际会话／账号数据、生成物、二进制包或第三方实现。供应商目录只引用项目消费的锁元数据。外部构建工具内部算法、动态加载的未识别 helper 与本机一次性命令不在穷尽保证内。本次为静态审查，设备验证状态为 `not requested`。
