# Hilex

**简体中文** | [English](README.en.md)

**开源 Android AI Agent，让模型在你的手机上完成实际任务。**

Hilex 将手机操作、浏览器、文件和工具放进同一会话。你选择模型、项目与访问范围，查看执行过程，继续处理生成的文件与结果。项目独立开发，自有源码采用 Apache-2.0，不依赖 OEM 预装集成。

[最新下载：GitHub Releases](https://github.com/dollarser/helix-agent/releases) · [ModelScope](https://modelscope.cn/datasets/dollars/Helix) · [更新日志](CHANGELOG.zh-CN.md) · [文档](docs/README.md) · [反馈](https://github.com/dollarser/helix-agent/issues) · [贡献](CONTRIBUTING.md)

## 下载与选择渠道

> **开发预览，Android 10+，ARM64 APK。** 尚非稳定发行，使用开发签名。升级不保证可以覆盖安装或保留历史数据，请先另存重要内容；卸载会删除应用私有数据。功能、签名及升级条件以下载版本的说明为准，版本变化见[更新日志](CHANGELOG.zh-CN.md)。

对话、查网页、处理文档或管理本机知识库，选 **Standard**。还需要操作其他应用或使用 Linux 终端，选 **Hilex Pro**。两个渠道都能使用自配 API 和设备内模型。设备内模型和离线语音权重按需另行下载。

**v0.0.15 开发预览 · 2026-12-02 UTC**

Advanced 支持刷新订阅账号的模型目录，手机操作可在指定应用内查找控件。 [版本说明](docs/product/releases/v0.0.15.md)

[Standard ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.15/helix-v0.0.15-consumer-arm64-v8a.apk) · [Advanced ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.15/helix-v0.0.15-developer-arm64-v8a.apk)

[0.1.0 候选说明（未发布）](docs/product/releases/v0.1.0.md)

## 第一个任务：保存并核对一份待办清单

1. 对照版本说明里的 SHA-256 核对安装包并安装。首次启动时，可跳过暂时用不到的通知、省电和悬浮窗权限。
2. 登录内置模型服务，或配置自己的 API，也可以下载设备内模型。远程服务可能按用量收费。
3. 新建会话，选择可写的工作目录，发送下面这段话。

```text
把下面的待办按上午、下午、晚上分组，保存为“明日待办.md”：
上午十点开会，下午寄快递，晚上买牛奶。
不要补充我没说过的时间。保存后读回，确认内容一致。
```

4. 在文件管理器打开 `明日待办.md`。核对三件事都在，且只有会议写了具体时间，确认后即可分享文件。

## 还可以这样用

- **修改文档。** 添加一份 DOCX 或 PPTX，从输入框的「＋ → 选择插件」选中「文档」。告诉 Hilex：“把付款期限从‘30 天’改成‘45 天’，另存为‘合同修订版’。”打开新文件核对改动。会话附件导入的是副本。[文档操作指南](docs/product/workspace.md#处理文档)
- **核对资料出处。** 将 Office 文档分享到本机知识库，在会话中选定这份资料提问，再从引用打开对应的 Word 段落或幻灯片。模型只收到所选或检索到的资料内容。[工作区指南](docs/product/workspace.md)
- **查网页做对照。** 请 Hilex 对照两份网页资料，把结论写入项目目录。之后可以在同一项目新建会话，继续处理这些文件。[项目指南](docs/product/projects.md)
- **口述笔记。** 用听写把想法放入输入框，校对草稿后再发送。首次使用在线语音会请求确认，收到的回复也可朗读。

### 操作手机

在 Hilex Pro 中，从输入框加号选择“选择插件”，选用手机操作（Mobile Use）。缺少配置时进入相关设置，返回后重新检查；不要求一次获得所有后端权限。默认范围为全手机，也可指定应用，具体调用仍经过范围与审批检查。

任务中点悬浮窗的会话入口，可以继续原对话、回答问题或审批操作。可复用的步骤按应用保存为 Markdown，在手机操作设置的“已保存的操作经验”中查看或删除。

Root、Shizuku 和无障碍能力不同，不能保证操作所有应用。Hilex Pro 的电脑 ADB helper 由已授权的电脑启动，无需 Root 或 Shizuku；适用系统、安装包要求和操作步骤见[使用说明](docs/development/computer-adb-helper.md)。

## 权限与数据

- 使用远程模型或语音时，任务所需的消息、文件片段、图像或工具结果会发送给所选服务。使用设备内模型时，联网工具仍可访问网络。
- 笔记和资料保存在共享的 `Documents/Helix/library/`，会话及账号凭据保存在应用私有空间。请按任务需要授权目录。
- v0.0.13 默认开启 JavaScript 原生访问，保留此前关闭的选择。原生脚本能使用应用的文件和网络权限；要让新脚本默认隔离运行，可在「设置 → 权限与安全」关闭原生访问。脚本调用工具有独立开关，每次调用都遵循会话权限。
- 停止任务会保留已经发生的改动。结果未知时，先检查文件或目标应用，再决定是否重试。升级前请另存重要内容，并核对[本地备份能恢复哪些数据](docs/adr/workspace/008-content-backup.md)。

## 界面预览

左图是用冰箱里的食材做晚饭的对话。中图和右图记录了同一次手机操作：Hilex 打开抖音，读出隐私提示中的选项，把是否同意留给用户。点击图片可放大。

| 日常对话 · 快手晚饭 | 手机操作 · 打开抖音 | 抖音中的隐私提示（局部） |
| --- | --- | --- |
| [<img src="docs/assets/readme/daily-chat-zh.png" width="250" alt="用户询问怎么用番茄、鸡蛋和冷饭做晚饭，Hilex 给出三步做法">](docs/assets/readme/daily-chat-zh.png) | [<img src="docs/assets/readme/mobile-use-zh.png" width="250" alt="Hilex 打开抖音，说明基本功能模式与同意并继续两个选项">](docs/assets/readme/mobile-use-zh.png) | [<img src="docs/assets/readme/douyin-privacy-zh.png" width="250" alt="抖音提示页上的两个按钮：不同意但仅使用基本功能模式、同意并继续">](docs/assets/readme/douyin-privacy-zh.png) |

下图来自已登录抖音的真机。Hilex 在对话中调用手机操作工具，使用 Shizuku 后台屏打开抖音的「消息」页。右下角的小窗显示当时的消息列表。

[<img src="docs/assets/readme/douyin-background-zh.png" width="250" alt="Hilex 对话正在执行手机操作，右下角后台屏预览显示抖音消息页">](docs/assets/readme/douyin-background-zh.png)

## 帮助与贡献

- [使用与开发文档](docs/README.md) · [当前状态](docs/development/status.md) · [架构](docs/architecture/overview.md) · [设计决策](docs/adr/README.md)
- [报告问题](https://github.com/dollarser/helix-agent/issues)：附版本、渠道、Android/设备、模型和复现步骤，移除密钥、凭据与私人内容。
- [贡献指南](CONTRIBUTING.md) · 维护者 [dollarser](https://github.com/dollarser)
- [从源码构建](docs/development/environment.md) · [测试与 CI](docs/development/verification-matrix.md#history-ci)

## 许可证

Hilex 自有源码采用 [Apache License 2.0](LICENSE)。第三方库、运行时、工具和模型权重保留各自许可证；归属与分发要求见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，该文件不是完整发行 SBOM。确切附件、校验值和对应源码链接见各版本发布正文。

Hilex Pro FFmpeg：[对应源码、构建配方及许可](https://github.com/dollarser/helix-agent/releases/download/runtime-assets-20260917/helix-ffmpeg-9.0.2-ready-av1-20261113-notice-source.tar.gz)；其他随包组件见[第三方声明](THIRD_PARTY_NOTICES.md)。
