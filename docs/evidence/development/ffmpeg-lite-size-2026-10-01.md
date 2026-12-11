# FFmpeg 裁剪构建与体积实验（2026-10-01）

## 结论与范围

所有者授权：实际编译裁剪 FFmpeg，低于 25M 再考虑接入；超过则保留 Android 常见图片/视频能力路线。本次仅为构建/体积实验，不启用生产 Provider、Tool、Runtime 或 APK 依赖。

## 来源与工具链

| 项目 | 实际值 |
| --- | --- |
| FFmpeg | 9.0.2，固定官方发布源码，未修改其源码 |
| 源码归档 SHA-256 | `8c3850283eb25fa026482078a04051e0be17347b09ef81a0849bec15a96e002e` |
| 发布签名 | GPG 验证通过；固定指纹 `FCF986EA15E6E293A5644F10B4322F04D67658D8` |
| 目标 | Android arm64-v8a / API 29 |
| NDK | 28.2.13676358，复用已安装项目工具链 |
| 编译器 | Android Clang 19.0.1 |
| 构建方式 | shared libraries；size optimization；去除调试符号；保留架构汇编优化 |
| 平台库 | libandroid、libmediandk、libz、libdl、libm、libc，由 Android 提供 |
| 许可证构建选择 | 禁用 GPL / nonfree / version3；保留 LGPL-2.1 文本与 FFmpeg LICENSE.md |

来源与声明：[官方发布与验签说明](https://ffmpeg.org/download.html)、[9.0.2 源码](https://ffmpeg.org/releases/ffmpeg-9.0.2.tar.xz)、[FFmpeg 许可说明](https://ffmpeg.org/legal.html)。签名使用实验目录内独立 keyring，不修改用户默认 keyring。

本节 MB = 1,000,000 bytes；MiB = 1,048,576 bytes。压缩 ZIP 不是最终签名 Helix APK 的测量，原生库打包方式及宿主封装仍需接入后另测。

不是 Alpine ffmpeg 软件包依赖投影，不携带 Python、RootFS、SDL、X11、x264/x265 或其他第三方编解码大库。最终接入也不需要照搬现有 PRoot 环境。

## 保留功能与明确删除范围

- 软件解码：H.264、HEVC、MPEG-4、VP8/VP9、AAC、MP3、FLAC、Opus、Vorbis、常用 PCM、JPEG、PNG、BMP、GIF、WebP、rawvideo。
- 编码：AAC、FLAC、PCM、JPEG、PNG、BMP、GIF、MPEG-4、rawvideo；H.264/HEVC 通过 MediaCodec 包装层，不包含 libx264/libx265 软件编码器。
- 容器：常见 MP4/MOV、Matroska/WebM、AVI、MPEG-TS、AAC/MP3/WAV/FLAC/Ogg、图片序列与原始流；保留编码流直接复制。容器支持不表示其中任意编码都可读写。
- 滤镜：缩放、裁剪、旋转/翻转、补边、帧率、截取、时间戳、拼接、缩略帧、overlay、GIF 调色板，以及重采样、音量、混音、淡入淡出和变速。
- 输入协议仅 file / pipe / fd；关闭网络、采集设备、播放器、文档、调试信息与自动外部库发现。禁用网络不等于文件沙箱，正式工具仍需要 scope 与宿主授权。
- 未包含 AV1 软件编解码、VP8/VP9 软件编码、MP3 编码、WebP 编码、字幕烧录/字体渲染、复杂外部滤镜和完整格式生态；H.264/HEVC 硬编码可用性依赖设备。

MediaCodec 仅完成编译与静态符号/依赖检查，不能宣称已在手机上完成压缩。其 Java/NDK 模式与系统服务依赖见[官方编码器说明](https://ffmpeg.org/ffmpeg-codecs.html#MediaCodec)。Android ELF/ZIP 对齐与真实设备运行是不同验收，见[16 KiB 官方说明](https://developer.android.com/guide/practices/page-sizes)。

11 个合成检查：实际组件与禁网清单、MPEG-4/AAC MP4 编码探测、裁剪缩放旋转 JPEG、指定位置 PNG 抽帧、抽音轨并重采样 WAV、MP4→MKV 无重编码、GIF 输出、损坏输入拒绝、已有产物保留、H.264 软件解码 20 帧、HEVC 软件解码 20 帧。

H.264/HEVC 样例由机器上原有完整 FFmpeg 生成；**解码使用本次源码编译出的 host lite 二进制**，不是拿已有完整 FFmpeg 的结果冒充裁剪构建测试。host build 不包含 Android MediaCodec，此结果不替代 Android 运行。

## 产物与复现

构建入口：

```bash
python3 scripts/debug/2026-10-01/ffmpeg-lite-experiment.py prepare
python3 scripts/with-host-slot.py -- python3 scripts/debug/2026-10-01/ffmpeg-lite-experiment.py build --target arm64-v8a
python3 scripts/debug/2026-10-01/measure-ffmpeg-lite.py
python3 scripts/with-host-slot.py -- python3 scripts/debug/2026-10-01/ffmpeg-lite-experiment.py build --target host
python3 scripts/with-host-slot.py -- python3 scripts/debug/2026-10-01/smoke-ffmpeg-lite.py
```
