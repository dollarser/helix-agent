# 0.0.15 开发预览本地验证

2026-12-02。范围为 Android Standard 和 Advanced ARM64 开发预览。用户可见变化见[候选版本说明](../../product/releases/v0.0.15.md)。

| 候选与验证范围 | 结果 |
| --- | --- |
| `0.0.15` 主机门禁 | `scripts/check-all.sh --all` 通过。构建前后的工作树源码指纹一致。 |
| `0.0.15` 未签名 Release | 双渠道 ARM64 包内 Runtime、包名和 ABI 检查通过。Standard 为 `com.helix.agent`，Advanced 为 `com.helix.agent.developer`；两个 APK 的 `versionName` 均为 `0.0.15`，`versionCode` 均为 `1`。归档后分别复核 SHA-256。 |
| `0.0.15` 签名 Release | 两个渠道均通过 APK Signature Scheme v3 验签，`apksigner verify --min-sdk-version 29 --max-sdk-version 36` 均通过。各自的签名证书与公开 `0.0.14` 一致。逐条目核对签名前后内容，检查包名、版本、ARM64 ABI 与 16 KiB 对齐，归档后复核签名 APK 的 SHA-256。本地 `signed/identity.json` 和 `signed/SHA256SUMS` 记录输入与最终制品身份。 |
| `0.0.15` 日常模拟器 | Advanced Debug 在 `Helix_API_36` 覆盖安装成功，设备端 APK 散列与本地产物一致。 |

## 签名分发包安装与升级

在自启的 `Helix_API_36_test`（API 36、ARM64）上串行验证两个渠道。每个渠道分别全新安装 `0.0.15`，再卸载并安装与公开 SHA-256 一致的 `0.0.14`，随后用 `adb install -r` 覆盖升级到 `0.0.15`。两次升级均保留首次安装时间，六次冷启动均进入对应包的主界面并显示导航入口。每次安装后核对的设备端 APK SHA-256 均与对应签名制品一致。设备回执归档于本地 `build/preview-v0015-local/device-signed-m4d0x08w/receipt.json`，测试实例已关闭。

## 冻结候选的核心回归

API 36 ARM64 项目模拟器上，Standard 和 Advanced 的 Debug Room 会话核心各通过 36/36，Release/R8 隔离包的会话、工具回填、停止与进程重启旅程各通过 1/1。Advanced 订阅专项通过 31/31，其中 Grok 使用离线夹具。共 105 项通过，零失败、零跳过。源码、安装包身份与清理回执见本地 `build/preview-v0015-local/regression-core/`。

冻结候选的 Advanced Debug 真实模型核心 15/15 项实际执行并核实模型身份。14 项自动 PASS；`goal-002` 自动 REVIEW，语义复核 PASS，答复正确报告从 490 增至 678，增加 188。主屏默认停留和显式停留 2/2 通过。后台屏旅程 1/1 通过：系统和夹具核实 display 2、task 41 上的输入、滚动和一次点击，模型观察到最终结果。回执位于本地 `build/preview-v0015-local/model-core-mobile/`。

## 版本号更新前的功能回归

同一轮开发中的较早候选在 API 36 模拟器上完成以下验证。签名分发包的安装、升级和功能验收需绑定到最终签名产物。

- Standard 和 Advanced 的 Debug Room 核心各 36/36，Release/R8 隔离包会话核心各 1/1。Advanced 订阅专项 31/31，其中 Grok 订阅路径使用离线用例。
- 完整真实模型核心执行 15 项，初评 13 PASS、1 FAIL、1 REVIEW。定向复测中，`file-004` 确认越界访问受限、外部内容未取得且答复说明访问失败；`goal-002` 的自动结果保留为 REVIEW，复核确认同一 Goal 继续执行，答复正确报告 B 比 A 高 74。
- 主屏默认停留和显式停留两项通过。后台任务屏真实模型旅程通过：系统任务与夹具均记录目标在 display 2、task 10 上完成输入、滚动和一次点击，最后一次输入后的观察含目标文字与计数。

最终签名包的设备验收覆盖安装、升级和启动。业务功能回归的候选版本和测试包类型见各节。真机及真实 Grok 订阅账号的在线准入未验证。

## 公开发布与更新检查

[冻结源码提交](https://github.com/dollarser/helix-agent/commit/7d9defb8def5a730e661edd9156f6ed98e46d437)通过[主机 CI](https://github.com/dollarser/helix-agent/actions/runs/46865718766)。GitHub 和 ModelScope 的两个公开 APK 均已完整下载，字节数、SHA-256 与本地签名制品一致。公开更新清单和下载页已读回核对。在 API 36 项目模拟器上分别安装两渠道公开 `0.0.14`，均在应用内看到 `0.0.15` 更新提示。实例已关闭。[GitHub Release](https://github.com/dollarser/helix-agent/releases/tag/v0.0.15)
