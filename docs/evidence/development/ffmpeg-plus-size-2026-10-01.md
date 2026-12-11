# FFmpeg 增强裁剪版：前三优先级构建与 Android 实测（2026-10-01）

## 授权、结论与范围

所有者在 [Lite 体积实验](ffmpeg-lite-size-2026-10-01.md) 后要求“帮我补前三优先级试试”：验证 Android H.264/HEVC MediaCodec 编码，补常用拼接/分段/滤镜，并补 MP3/Opus/WebP 编码及文字/字幕。阈值继续按严格 **25,000,000 bytes** 计算。

MB = 1,000,000 bytes。每套完整载荷均计算六个共享库和 `ffmpeg`、`ffprobe`；不是只计算 CLI 入口。外部依赖静态 PIC 链入相应 FFmpeg 共享库，DT_NEEDED 复核未发现遗漏的非系统动态依赖。

## 实际新增组件

- 常用输入/输出：`concat` demuxer、`segment` / `stream_segment` muxer、SRT/ASS/WebVTT 字幕读写、MP4 `mov_text` 编解码、原始 PCM 输出。`concat` 滤镜与文件清单 demuxer 的差异已明确，不再混称。
- 视频：`fade`、`xfade`，保留原缩放、裁剪、旋转、叠加与抽帧。
- 音频：`acrossfade`、`silencedetect`、`silenceremove`、`loudnorm`、`dynaudnorm`、`equalizer`、`acompressor`、`alimiter`。
- 编码：`libmp3lame`、`libopus`、`libwebp`、`libwebp_anim`，保留原 AAC/FLAC/PCM 等。
- 字体/字幕：`drawtext`、`subtitles`、`ass`；包含 FreeType、HarfBuzz、FriBidi、libunibreak、libass 所需实现。
- H.264/HEVC：软件解码保留；MediaCodec 编码使用本轮证实的异步配方，不加入 x264/x265 软件编码，也不承诺设备一定提供硬件实现。

仍未加入 AV1、VP8/VP9 软件编码、全套专业编解码、网络/直播协议和设备采集。网络协议仅 `file`、`pipe`、`fd`；这不是文件沙箱，正式接入仍需要输入、输出和权限边界。

## 来源、构建与许可

FFmpeg 保持已验证签名的 9.0.2 源码，NDK 28.2.13676358，目标 Android API 29 / arm64-v8a。外部组件均从具名上游版本构建，不使用宿主 Homebrew 媒体库冒充 Android 依赖。

| 依赖 | 版本 | 用途 |
| --- | --- | --- |
| LAME | 3.100 | MP3 编码 |
| Opus | 1.6.1 | Opus 编码 |
| libwebp | 1.6.0 | 静态/动画 WebP 编码 |
| FreeType | 2.14.3 | 字形渲染，选择 FreeType License |
| FriBidi | 1.0.16 | 双向文字处理 |
| HarfBuzz | 14.3.0 | 文字整形 |
| libunibreak | 6.1 | 字幕换行 |
| libass | 0.17.5 | ASS/SRT 字幕渲染 |

`scripts/experiments/ffmpeg/ffmpeg-plus-sources.py` 固定了归档 URL 和 SHA-256。FFmpeg 是此前 GPG 验签的固定归档；Opus 核对发布 SHA；其余来源是上游 HTTPS 下载后固定哈希，不冒充独立签名验证。未修改上游源码。

构建工具 Meson 1.9.1/Ninja 1.13.0 安装在实验目录自己的 venv，不改全局工具或项目 Gradle 依赖。关闭 FFmpeg GPL/nonfree/version3，最终 configure 报 LGPL 2.1 or later；随候选保留各依赖许可和归属。完整源码仍在本地实验目录，配方可重建；未来正式分发仍需对照实际链接/封装满足各许可义务，此实验不是商店发行许可结论。

### 字体不藏在体积之外

没有随包字体。实测 `drawtext` 指向模拟器现有 `/system/fonts/NotoSansCJK-Regular.ttc`，字幕使用 `/system/fonts` 和明确字体族。没有复制或分发系统字体。

这证明该设备的中文绘制链路可用，不保证所有 OEM 都存在相同文件/字体族。生产接入应发现系统字体或接受用户合法选择的字体，缺失时明确报错；不能将来悄悄加一套大字体却继续沿用 9.03 MB 数字。

### 默认同步 MediaCodec 没有通过，已找到有效配方

对相同合成输入比较同步与异步模式：同步仍失败；异步模式配合显式 `extract_extradata` 成功，各输出 30 帧并由 FFprobe 软件解码计数验证。最终全套测试使用下列配方：

```text
-c:v h264_mediacodec -ndk_codec 1 -ndk_async 1
-flags -global_header -bsf:v extract_extradata
```

HEVC 使用 `hevc_mediacodec`。这符合 [FFmpeg MediaCodec 官方选项](https://ffmpeg.org/ffmpeg-codecs.html#MediaCodec) 的异步/码流头说明。本轮未修改 FFmpeg 来假装同步模式已修复，不声称已定位全部上游/OEM 根因，也未证明同一设置在其他设备必然成功。

中途修正了两个真实裁剪配置遗漏：`movtext` 是 configure 的名字（CLI 名字是 `mov_text`）；仅有 PCM 编码器并不包含 `pcm_s16le` 输出 muxer。最终新增必需宏断言，避免“参数请求过”冒充“实际编入”。另修正了动画测试：有损的相似帧可以合并，不应要求容器必定保留每一帧；最终用不同原始帧的无损编码保留严格 10 帧和时长校验。

## 产物与复现

```bash
python3 scripts/debug/2026-10-01/ffmpeg-plus-sources.py
python3 scripts/with-host-slot.py -- python3 scripts/debug/2026-10-01/build-ffmpeg-plus.py --profile common
python3 scripts/with-host-slot.py -- python3 scripts/debug/2026-10-01/build-ffmpeg-plus.py --profile extended
python3 scripts/debug/2026-10-01/measure-ffmpeg-plus.py --profile common
python3 scripts/debug/2026-10-01/measure-ffmpeg-plus.py --profile extended
# 历史调用示例；复跑核对当前 AGENTS 的模拟器/真机授权范围和实际 serial。
python3 scripts/with-host-slot.py -- python3 scripts/debug/2026-10-01/probe-ffmpeg-plus-android.py --serial emulator-5554 --profile extended
python3 scripts/debug/2026-10-01/package-ffmpeg-plus.py
```

首次使用需先按 Lite 记录准备固定 FFmpeg 源码。共享依赖使用具名构建缓存。

## 仍未验收的范围

- Helix App/JNI 加载、权限、任务取消恢复、产物发布与最终 APK 增量：未接入/未测，本轮不扩展生产范围。
- 真机与多个 OEM、真实硬件编码加速、长视频、4K/HDR、发热、内存和质量：未测。模拟器的小样例耗时不是性能基准。
- 实际 16 KiB 设备、x86_64/多 ABI：未测。静态对齐 PASS 不等于设备矩阵 PASS。
- MediaCodec 同步路径仍有明确失败观察；只接受本轮通过的异步配方作为继续接入的候选。
