# HXA-240：FFmpeg 复用 Advanced Bash / Linux Job（2026-10-02）

## 范围与裁决

FFmpeg 复用高级版已有的 Bash 与 Linux Job。

此决定替代 HXA-240 最初的独立媒体 Service / 五操作模板。`runtime/media`、新 Service/JNI、`media.capabilities/inspect/process` 注册、共用 App 依赖及无调用方的 workspace 发布草稿已退出生产源码，不是新的组件或发行包。原 Ready/Plus 文档继续作为编译实验历史。

## 生产接线

| 环节 | 当前实现 | 边界 |
| --- | --- | --- |
| 载荷准备 | `runtime/proot-app/vendor/ffmpeg-9.0.2-ready-av1-arm64-v8a.zip`；构建调用 `scripts/prepare-ffmpeg-proot.py`，校验固定 ZIP SHA、完整条目、逐文件哈希和 25 MB 原生上限 | 只有 developer 依赖该模块；不是在用户设备下载可执行代码 |
| 既有 Job | `ProotJobRunner` 准备桥接绑定和 PATH；原进程、Job 身份、预算、取消、日志与终态归档不变 | 不新增调度、全局锁或媒体进程服务 |
| 既有 PTY | `ProotTerminalLaunch` 使用同一桥接准备入口 | 手动终端写文件不自动冒充聊天 Job 产物；交付产物应走原 Job 收取 |
| 命令表达 | `GuestMedia.script` 提供 `ffmpeg` / `ffprobe`，以 `exec ... "$@"` 原样转发原生 CLI 参数 | 支持编入的多输入/输出和滤镜组合；没有五预设限制，亦不补出未编入组件 |
| 模型发现 | Bash 原工具说明增加 FFmpeg 与 `output/` 约定；可读取 `/opt/helix-media/bin/README.md` | 不增加一批常驻工具或重复 Skills 执行系统 |
| 输入 | `LinuxInputSnapshot` / `LinuxInputStreams` 经原 WorkspaceArtifactStore 流式复制并生成验证归档 | 单文件 64 MiB、总归档 128 MiB；不是原 1 MiB 文本预览上限，也不是无限媒体文件支持 |
| 输出 | `ProotResultStore` 从原成功 Job 的已验证归档收取 `output/`，`ProotProducedFiles` 发布到 app 托管的 `output/jobs/<jobId>/` 并绑定原 session/turn | 保留原归档、ACK、恢复路线；产物字节完整性不代表媒体语义验收 |
| 结果反馈 | 前台结果和后台 collect 返回产物目录、数量及至多 64 个引用，明确截断；全部合法产物仍登记 | 大列表不会撑破原结果响应上限；可按目录/会话继续查看 |

### ABI 与权限：明确的 Bionic-in-PRoot 桥

本轮没有改编译器目标，也没有把 Android 程序当成 Alpine/musl 软件包。guest 包装器调用 `/system/bin/linker64` 加载 APK 中的原始 Bionic CLI；PRoot 显式映射 `/system`、`/apex` 和设备存在的公开系统组件目录，以及 APK 原生库目录。未新增应用凭据目录绑定。可选 ABI 没有媒体载荷时，不因这个入口阻止已有非媒体命令。

PRoot 本来就是应用共享 UID 的可信代码执行环境，不是文件、凭据或网络安全沙箱。命令、字体、字幕和清单访问继续使用原 Bash/Job 权限，不因叫 ffmpeg 获得较低等级的授权。开启网络的其他 Bash 程序与本 FFmpeg 禁网编译范围是不同事实。

主机包装器用替代 linker 检查 argv 保真与退出码。Android 加载、SELinux、系统服务及 MediaCodec 需要在设备上检查。有关动态加载的修复见 [FFmpeg linker 与模拟器输入修复](ffmpeg-linker-emulator-input-2026-10-04.md)。

## 修复的衔接问题

1. 输入快照误用 `MAX_IMPORT_BYTES=1 MiB` 且先 `readAll()` 整份加载，阻挡普通视频。现在使用原 Job 已有文件/总量限制和流式散列；超限、中断、取消时清除本次部分归档及暂存，不提交半成品。
2. 多输入时 manifest 排序与 ZIP 写入顺序不一致。现在两者同序；输入别名仍保持已存在的“第一项 basename、后续完整 basename 加 -2/-3”约定，文档明确而不静默改名。
3. 原成功结果大多停在归档或 result.txt。现在显式 `output/` 下多个文件可按原调用、会话和 Turn 登记，输入和 stdout 不误当新产物；失败 Job 不走成功产物发布。
4. 收取后的用户编辑不能被重试覆盖。发布采用私有同目录临时文件和 create-if-absent；重收取只接受相同哈希。注册失败保留文件/原归档供同身份重试，不能重执行命令补收取。
5. 多文件结果摘要有界。响应限制不通过漏登记文件实现；超过 64 项明确返回总数和截断标记。
6. 原五操作草稿及额外进程接线已撤回，避免同一安装包维护两套 FFmpeg 和两套媒体生命周期。
7. 产物发布前重新读取原调用所属会话、工具可用状态和当前文件权限；延迟收取不沿用已经被 DENY 或工具禁用撤销的权限。首次写目录前、完成私有复制准备发布时、登记前均重验；失败保留原成功归档，不通过重执行命令恢复。

文件发布调用创建新 app 托管文件，现有用户目标不覆盖；默认不将 Job 临时文件发布。原任务归档上限包含输入、输出及日志，多段视频任务仍须规划原传输预算。上述行为不是任意文件系统上的原子覆盖承诺，也不是自动媒体质量评估。

## 使用入口

从高级版已有 Bash 工具发现，先按需运行 `ffmpeg -version`、`ffmpeg -filters`、`ffmpeg -encoders` 或 `ffmpeg -h filter=...`。复杂命令用原工具的脚本参数，避免碰到已有 argv 数量限制。读取 `README.md` 了解当前构建与输入别名；授权文件通过原工具 `files` 快照进入 `/workspace`。

```bash
mkdir -p output
ffprobe -v error -show_streams -show_format -of json input.mp4
ffmpeg -nostdin -n -i input.mp4 -frames:v 1 output/preview.png
ffprobe -v error -count_frames -show_streams -of json output/preview.png
```

示例表示模型可表达的标准命令，不是当前设备执行记录。短命令仍有原默认预算；长任务使用 `code.linux.job.start`、原 `jobs.await`/观察与结果收取。用户或模型负责核对输出格式、尺寸、时间、音画同步与语义，不因进程退出 0 就自动认为编辑目标已达成。

H.264/HEVC 的 MediaCodec 路径继续依赖设备，历史异步参数只是候选用法。没有 x264/x265/AV1 软件编码；没有 HDR 色调映射验收。已有字幕/文字功能需要系统可访问字体或获授权字体输入；不随包、不导出字体文件。

AGP 配置采用原模块的 DSL，Job 测试分别验证合法身份和非法 ID 拒绝。

## 构建与设备覆盖范围

普通构建直接消费固定的 Ready-AV1 vendor ZIP。Lite、Plus 和 Ready 独立保留构建与回归源码、来源及许可证，复建使用记录的源码 SHA 和工具链。

ARM64 设备夹具涵盖 PRoot 内 Android/Bionic 动态加载、多输入滤镜、字幕、AV1、系统字体、MediaCodec、Job 停止与重开、多文件收取和原会话归属。16 KiB 页兼容性和性能、热、内存需分别测量。

## 依据

- [HXA-240 任务](../../completion-records/HXA-240.md)、[现有终端/Job ADR](../../adr/runtime/002-terminal-and-jobs.md)、[独立候选历史](ffmpeg-ready-preintegration-2026-10-01.md)。
- [Termux PRoot-Distro](https://github.com/termux/proot-distro) 的 Android 系统目录/Bionic 执行设计仅作参考，没有复制其 GPL 实现。新增包装器/映射为本项目实现；实际平台兼容以本候选设备证据为准。
- [FFmpeg CLI](https://ffmpeg.org/ffmpeg.html) 用于参数/流映射和编入能力的操作参考，不把 FFmpeg 全部上游能力等同于本裁剪包。

### 新发现与修复

- 原 guest `/opt/helix-media` 路径不匹配 Android linker 的系统 namespace 路由。软件转码可用，但四种 H.264/HEVC NDK sync/async 探测均在 gralloc 初始化处 abort；平台日志明确显示不存在 sphal namespace、无法加载 mapper。相同已安装载荷在 app UID 下直接运行能输出 H.264，不能把这个差异归为硬件不支持。
- 将 guest 根改为 `/data/helix-media`，匹配平台已有 linker 路由；仅映射本 APK 原生库和临时命令目录，未绑定宿主 `/data`，未修改 linker 配置或扩大凭据映射。工具描述随新路径更新，不保留旧入口别名。固定 vendor ZIP 与编译组件未变。
- libass 没有自动系统 font provider。只给 `fontsdir=/system/fonts`，默认 Arial 缺失时可返回成功但不画出字幕。明确选用实际存在的 Roboto 后字幕出现。随包 USAGE 增加 `force_style=Fontname=...` / ASS family 与 drawtext `fontfile` 指引，设备断言比较解码后的像素，不能只看退出码或文件存在。
- MediaCodec 探测逐模式有界，且分别检查 ffprobe 的 codec、帧数及实际解码。H.264 sync 的 exit 0 空文件不计成功；HEVC sync 曾阻塞，原 150 秒测试 deadline 终止并完成终端清理，后续改为单模式 15 秒加 2 秒强制终止上限。这是条件能力探测，未将不可用模式静默替换成其他编码器。

### 验证覆盖与边界

软件用例涵盖 MPEG-4/AAC、中文与空格路径、流复制、多输出音频抽取、FLAC 解码、滤镜、系统字体、缺失输入和禁用 HTTP。后台 Job 从显式 PCM 快照生成 FLAC、ffprobe JSON 和解码 PCM；重复收取应复用同一批产物。

## 2026-11-12 后续：修复同步 MediaCodec，而非绕到异步模式

依据 [Android MediaCodec 状态契约](https://developer.android.com/reference/android/media/MediaCodec)，encoder 收到 EOS 后再 `flush()` 的行为未定义；该回退只为 decoder 定义。[FFmpeg MediaCodec 文档](https://ffmpeg.org/ffmpeg-codecs.html#MediaCodec)区分 sync/async 与 global-header 行为，并说明 NDK 路径仍依赖平台服务。对照固定 9.0.2 源码 `mediacodec_generate_extradata` 可见：sync 为取得全局头先送 dummy frame/EOS，再 flush 同一个 encoder；async 跳过这段。MP4 设置 global-header 后进入该路径，外部 `extract_extradata` 没有阻止初始化探测。

补丁已进入 `ffmpeg-ready/recipe.json`，固定 patch SHA 与目标文件修改前/后 SHA。`source_patches.py` 验证原始来源不变，单独生成并校验补丁源码树；非目标路径、源码漂移、patch 漂移和输出 SHA 不符均拒绝。分发 ZIP 含 patch、helper、recipe 与 LGPL说明；应用准备器和独立 APK verifier 的精确身份锁均显式更新，未放宽字节/ABI/组件断言。

严格媒体夹具在 H.264/HEVC 的同步和异步模式下分别核对 codec、帧数及完整解码。真实硬件的输入格式和尺寸限制按设备核查。
