# Hilex

**简体中文** | [English](README.en.md)

Hilex 是开源的 Android AI 助手。你可以让它对照网页、修改文档，或把一段对话整理成手机上的文件。模型、工作目录和授权范围由你选择。

[第一个任务](#第一个任务保存并核对一份待办清单) · [更新日志](CHANGELOG.zh-CN.md) · [使用与开发文档](docs/README.md)

## 下载与选择渠道

**0.1.0 正式版 · Android 10 及以上 · ARM64**

| 下载 | 适合的任务 |
| --- | --- |
| [Standard APK](https://github.com/dollarser/helix-agent/releases/download/v0.1.0/helix-v0.1.0-consumer-arm64-v8a.apk) | 对话、浏览网页、处理文档、管理本机知识库 |
| [Pro APK](https://github.com/dollarser/helix-agent/releases/download/v0.1.0/helix-v0.1.0-developer-arm64-v8a.apk) | 包含 Standard 的功能，还可操作其他应用或使用 Linux 终端 |

两个版本都支持自配 API 和设备内模型。设备内模型和离线语音权重按需下载。[发行说明](https://github.com/dollarser/helix-agent/releases/tag/v0.1.0) · [SHA-256 校验清单](https://github.com/dollarser/helix-agent/releases/download/v0.1.0/SHA256SUMS) · [ModelScope 镜像](https://modelscope.cn/datasets/dollars/Helix)

**从预览版过渡。** 可直接安装上表中的 0.1.0 APK。正式版与预览版可以共存，旧会话和设置仍留在预览版中。要继续访问这些数据，请保留预览版。修订版 0.0.16 也可从应用内找到同渠道正式版。

## 第一个任务：保存并核对一份待办清单

1. 对照上方校验清单核对 APK，然后打开文件，在 Android 安装器中确认安装。首次启动时，可跳过暂时用不到的通知、省电和悬浮窗权限。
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
- 新笔记和资料保存在 `Documents/Hilex/library/`，资料列表也会读取 `Documents/Helix/library/` 中属于当前应用的文件，会话及账号凭据保存在应用私有空间。读写共享文件时，请按 Android 的提示授予存储访问权限。
- JavaScript 原生访问默认开启，原生脚本可以使用应用的文件和网络权限。在「设置 → 权限与安全」关闭原生访问后，新脚本在隔离进程中运行。脚本调用工具有独立开关，每次调用都遵循会话权限。
- 停止任务会保留已经发生的改动。结果未知时，先检查文件或目标应用，再决定是否重试。升级前请另存重要内容，并核对[本地备份能恢复哪些数据](docs/adr/workspace/008-content-backup.md)。

## 在 Hilex 对话里看抖音回复草稿

留在 Hilex 对话里，也能看见抖音的输入框。左图中，Hilex Pro 在后台屏选中一条视频评论，拟好回复并输入。右图中，Hilex 从抖音消息页进入用户私信，写下「你好呀，祝你今天心情愉快！」。两次都停在草稿，等待用户决定是否发送。

| 回复视频评论 | 给用户写私信 |
| --- | --- |
| [<img src="docs/assets/readme/douyin-comment-draft-zh.png" width="400" alt="中文 Hilex 对话中的抖音后台屏，评论回复框内写着「这条分享很有意思，感谢分享！」">](docs/assets/readme/douyin-comment-draft-zh.png) | [<img src="docs/assets/readme/douyin-message-draft-zh.png" width="400" alt="中文 Hilex 对话中的抖音私信窗口，问候语停在输入框，旁边可见发送按钮">](docs/assets/readme/douyin-message-draft-zh.png) |

## 帮助与贡献

- [使用与开发文档](docs/README.md) · [当前状态](docs/development/status.md) · [架构](docs/architecture/overview.md) · [设计决策](docs/adr/README.md)
- [报告问题](https://github.com/dollarser/helix-agent/issues)：附版本、渠道、Android/设备、模型和复现步骤，移除密钥、凭据与私人内容。
- [贡献指南](CONTRIBUTING.md) · 维护者 [dollarser](https://github.com/dollarser)
- [从源码构建](docs/development/environment.md) · [测试与 CI](docs/development/verification-matrix.md#history-ci)

## 许可证

Hilex 自有源码采用 [Apache License 2.0](LICENSE)。第三方库、运行时、工具和模型权重保留各自许可证；归属与分发要求见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，该文件不是完整发行 SBOM。确切附件、校验值和对应源码链接见各版本发布正文。

Hilex Pro FFmpeg：[对应源码、构建配方及许可](https://github.com/dollarser/helix-agent/releases/download/runtime-assets-20260917/helix-ffmpeg-9.0.2-ready-av1-20261113-notice-source.tar.gz)；其他随包组件见[第三方声明](THIRD_PARTY_NOTICES.md)。
