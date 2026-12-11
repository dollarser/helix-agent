# FFmpeg linker 与模拟器输入修复（2026-10-04）

## 范围

所有者报告终端 `ffmpeg` 启动时缺失 linker 配置与 `libicu.so`，并要求后续模拟器默认支持电脑键盘及中文输入。本轮明确授权模拟器验证，不涉及真机、真实账号或外部媒体。

依据：[终端与 Job ADR](../../adr/runtime/002-terminal-and-jobs.md)、[HXA-240](../../completion-records/HXA-240.md)。这是既有 PRoot 媒体桥的修复，不新增执行域或重建 FFmpeg 载荷。

## 原因与修复

- 应用 UID 无法查询 `/linkerconfig` 目录，但可直接读取其中的 `ld.config.txt`；原目录检查遗漏了配置绑定。改为白名单内的精确文件绑定和存在性检查。
- guest `/opt/helix-media` 的程序位置未匹配 Android 配置中的系统执行路径。仅补配置文件仍缺 ICU；媒体包装脚本需要显式包含 ICU 所在 APEX 库路径。
- 固定 `LD_LIBRARY_PATH` 为媒体 APK 库目录、`/apex/com.android.i18n/lib64` 和 `/apex/com.android.runtime/lib64`。不继承外部库注入，不改父 shell 环境，不复制平台库，继续原样传递 argv。

## 模拟器输入默认值

- 当前电脑的 31 个 Helix AVD 配置已设 `hw.keyboard=yes`；修改前配置备份在 ignored 构建证据目录。
- 两个 owned emulator runner 在启动前应用硬件键盘默认值，启动后设置 `show_ime_with_hard_keyboard=1`，共用 `scripts/emulator_input.py`。
