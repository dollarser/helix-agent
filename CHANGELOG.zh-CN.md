# 更新日志

**简体中文** | [English](CHANGELOG.md)

面向用户整理重要变化，最新版本在前，不直接堆叠 Git 提交记录；分类方式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)。开发预览不承诺稳定的数据或 API 兼容性。下列已发布日期采用 UTC；未发布候选不填写发布日期。

## [0.1.0](https://github.com/dollarser/helix-agent/releases/tag/v0.1.0) - 2026-12-08 (正式版)

[版本说明](https://github.com/dollarser/helix-agent/releases/tag/v0.1.0)

[Standard ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.1.0/helix-v0.1.0-consumer-arm64-v8a.apk) · [Pro ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.1.0/helix-v0.1.0-developer-arm64-v8a.apk)

### 新功能

- 点击聊天输入区的圆圈可查看上下文用量。自动压缩按输入占比触发，发送前仍为本轮回复保留空间。
- 在「全部会话」展开项目，点齿轮配置或删除项目；删除后保留成员会话。新草稿可清除默认项目。
- Pro 可从文件管理器在所选目录新开终端，并在 Mobile Use 设置中直接查看和授予所需系统权限。
- Hilex Pro 的 Linux 终端可通过 `su` 或 `rish` 进入设备授权的 Android shell。普通终端提示符随当前目录变化。

### 改进

- Standard 和 Pro 使用独立的正式包名，可与同渠道预览版并存。修订版 0.0.16 可发现正式版；原版 0.0.16 用户可从发布页直接安装。原有对话和设置保留在预览版中。
- 同名备份导出会新建 ZIP。回收站支持分页浏览，清空时只删除已确认的条目，部分失败后可单独重试失败项。
- 独立 SVG 预览使用 DOMPurify 3.5.1 清理内容，网络客户端更新至 OkHttp 5.5.1。

### 修复

- 知识库会隔离标识重复的文档。空闲会话中发送的消息直接进入新一轮对话，避免短暂显示为排队。
- 从文件预览导出为新文档时，系统保存窗口会收到文件的 MIME 类型，并以原文件名（含已有扩展名）作为建议名称。

## [0.0.16](https://github.com/dollarser/helix-agent/releases/tag/v0.0.16) - 2026-12-03 (开发预览)

[版本说明](docs/product/releases/v0.0.16.md)

[Standard ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.16/helix-v0.0.16-consumer-arm64-v8a.apk) · [Advanced ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.16/helix-v0.0.16-developer-arm64-v8a.apk)

### 改进

- 此过渡版支持从同渠道 0.0.15 覆盖安装，并可发现后续同渠道的正式版。正式版独立安装。

## [0.0.15](https://github.com/dollarser/helix-agent/releases/tag/v0.0.15) - 2026-12-02 (开发预览)

[版本说明](docs/product/releases/v0.0.15.md)

[Standard ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.15/helix-v0.0.15-consumer-arm64-v8a.apk) · [Advanced ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.15/helix-v0.0.15-developer-arm64-v8a.apk)

### 新功能

- Advanced 手机操作支持按应用包名查找控件。当两个应用同时显示同名按钮时，可将搜索范围限定在目标应用。

### 改进

- Advanced 可在登录 Codex、Claude、GitHub Copilot、Google Antigravity 或 Grok 订阅后刷新账号的模型目录。连接检查读取目录，选择具体模型后可单独测试它能否回复。
- 已选择的订阅模型需要重新登录时，模型设置会提示下一步。对于无法列出模型的来源，可手动输入模型 ID 进行测试。
- 手机操作完成并确认结果后，目标应用默认停留在主屏或后台任务屏。需要切回 Helix 时，可在请求中说明。

### 错误修复

- 修复未登录订阅账号时，模型列表仍显示预设模型的问题。账号返回空目录时列表保持为空，读取失败时显示错误。
- Grok（X Premium）订阅现在通过订阅代理获取模型和发送对话。使用 xAI API Key 的用户仍可单独配置该来源。

### 文档

- [版本说明](docs/product/releases/v0.0.15.md)说明了如何检查订阅连接、测试模型，以及如何让目标应用停留在当前屏幕。

## [0.0.14](https://github.com/dollarser/helix-agent/releases/tag/v0.0.14) - 2026-12-01 (开发预览)

[版本说明](docs/product/releases/v0.0.14.md)

[Standard ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.14/helix-v0.0.14-consumer-arm64-v8a.apk) · [Advanced ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.14/helix-v0.0.14-developer-arm64-v8a.apk)

### 新功能

- 旧数据库不兼容时，可确认只重建数据库，无需重启手机。重建会清除库内的会话、任务、配置和授权记录，并取消关联提醒；库外的登录凭据、模型和 Linux 文件会保留。

### 改进

- 再次发送相同消息或手动重跑定时任务时，Helix 会创建新请求并核验授权。旧结果仍可核查，同一请求重复送达时只执行一次。
- 当前轮正在运行前台 JavaScript 脚本时，点「停止」会请求中断脚本。Helix 会记录中断是否得到确认，并将效果仍不确定的操作标记为待核查。

### 错误修复

- 修复旧草稿保存期间无法新建会话的问题。旧会话迟到的附件确认也不会发送或清空新草稿。
- 覆盖安装后，只要主库可用，旧终端记录损坏也能进入应用。Advanced 有空闲容量时仍可新建终端窗口。
- 原生 JavaScript 服务空闲时，即使执行登记损坏，也可直接运行新脚本。服务忙碌时，正在运行的脚本仍可完成。

### 文档

- 版本说明列出了重建数据库会清除和保留的数据，并说明如何手动检查更新、下载对应渠道的 APK。

## [0.0.13](https://github.com/dollarser/helix-agent/releases/tag/v0.0.13) - 2026-11-30（开发预览）

[版本说明](docs/product/releases/v0.0.13.md) · [v0.0.12 → v0.0.13](https://github.com/dollarser/helix-agent/compare/v0.0.12...v0.0.13)

[Standard ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.13/helix-v0.0.13-consumer-arm64-v8a.apk) · [Advanced ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.13/helix-v0.0.13-developer-arm64-v8a.apk)

安装前请另存重要资料。覆盖升级可能失败或丢失历史数据，卸载会删除应用私有数据。

### 新功能

- 对话中可按页阅读 PPT/PPTX 和讲者备注，编辑 DOCX/PPTX 文字并选择覆盖或另存，也可将静态 HTML 报告导出为 PDF。
- 知识库可搜索选定的 Office 资料，并从引用直接读回 Word 内容块或演示文稿中的指定页。
- Advanced 手机操作支持在浮窗里继续对话、回答待处理问题和审批操作，也可按应用保存和复用 Markdown 操作经验。

### 改进

- JavaScript 脚本可用 `await` 和 `Promise.all` 等待多个独立的工具调用，每项调用都遵循当前会话的权限。引擎能定位错误时会显示脚本中的行号，包括 `await` 之后发生的错误。
- JavaScript 原生访问默认开启，已手动关闭的设置会保留。原生脚本可使用应用权限访问文件和网络，在运行环境设置中关闭原生访问即可默认使用隔离模式。
- 大文本文件可分批转换，结果可逐批追加到已有文件，并保留批次交界处的换行。
- 文件管理器支持递归搜索，浏览器可重开标签页、重试下载。手机操作预览根据窗口宽度调整清晰度，并复用未变化的画面。

### 错误修复

- PPTX 表格保留空列；同页文本框和单元格出现相同原文时，编辑会提示歧义。PDF 导出正确处理透明度，知识库按实际识别的 Office 类型打开原件。
- Advanced 的后台 Linux 作业会分别报告已知的运行器故障和命令退出状态。无法取得实际退出码时，退出码显示为未知。
- 浮窗打开期间切换会话会保留新选择；选择后台屏时会立即检查后端能否使用。

### 文档

- 文档插件说明补充了原件覆盖与另存、表格文字定位及 PDF 半透明颜色示例。

## [0.0.12](https://github.com/dollarser/helix-agent/releases/tag/v0.0.12) - 2026-11-18（开发预览）

### 新功能

- 支持使用邮箱和密码登录、注册时省略用户名，以及登录后免密码改名。

### 改进

- 头像和用户名集中在账号资料页。注册成功后返回登录并保留邮箱；注册、找回密码和绑定邮箱使用单卡验证。
- 模型目录缓存五分钟，刷新失败时保留缓存。模型下架时保留原选择并提示切换。非图片附件通过稳定引用按需读取。

### 错误修复

- 修复 PDF/DOCX 附件引用；长会话标题不再遮住时间，列表不再显示内部路径，返回账号子页时减少闪烁。

[版本说明](docs/product/releases/v0.0.12.md) · [v0.0.11 → v0.0.12](https://github.com/dollarser/helix-agent/compare/v0.0.11...v0.0.12)

## [0.0.11](https://github.com/dollarser/helix-agent/releases/tag/v0.0.11) - 2026-11-14（GitHub 开发预览）

[相对 v0.0.10 的变化](https://github.com/dollarser/helix-agent/compare/v0.0.10...v0.0.11) · [版本说明](docs/product/releases/v0.0.11.md) · [English notes](docs/product/releases/v0.0.11.en.md)

### 新功能

- 设置 → 关于 Helix 中的手动检查更新：读取 ModelScope 元数据，按当前包名和设备 ABI 选择最高语义版本；另一次点击才交给浏览器下载，不后台检查、不自动安装、不清理数据。
- 跨会话历史读取、管理、创建与任务投递的独立权限，支持任务排队及调整活动 Turn。
- 有界公开网页读取、浏览器搜索与表单操作，以及需要显式启用的搜索服务。
- 二进制 MCP Resources 以受管理的文件产物交付；技能按插件归属管理，输入框支持技能标记及斜杠发现。
- Advanced 通过已有 PRoot/Job Runtime 提供 FFmpeg 媒体工作流。
- 电脑 ADB helper 支持 Android 12+ 的非 debuggable Advanced 构建，使用应用签发的一次性、进程绑定交接票据。Standard 不包含该入口；未新增无线配对或跨进程任务恢复。

### 改进

- API 设置集中在一页，统一保存/取消，连接和模型检查分开；模型选择按服务分组。
- 工具调用使用简洁摘要，详情分组且可复制；业务内容与内部诊断分开展示，不覆盖底层工具、模型或审计原值。
- 上下文压缩、有界工具发现、缓存计量和 Goal 协调保留持久化执行与恢复边界。
- 本地发版验收必须实跑会话、成功工具结果回填、进程重启后的历史、取消、不重放和继续；非核心体验优化另行按变更检查。

### 错误修复

- 生产 Room 拒绝有界 `tools.cost` 诊断，导致普通会话在模型请求前失败的问题。未知诊断类型和载荷长度限制仍保留。
- 真实 SAF 搜索、授权撤销、目录交接，以及刷新和布局处理。
- MediaCodec 编码初始化调用 flush 的问题，该操作的行为仅对解码器有定义。实际支持仍取决于设备编解码器、尺寸及像素格式。

### 文档

- FFmpeg 随包说明反映当前 Runtime 接入及有界 Android 验证。原生文件字节和原始许可证保留，精确对应源码材料见版本说明。
- 中英文 README 聚焦核心功能、真实界面预览和 GitHub/ModelScope 下载入口；版本变化集中到双语更新日志，保留已核实的历史发布日期及明确的预览版升级风险。

### 升级与验证说明

versionName 为 0.0.11，versionCode 和 Helix 自有内部版本保持 1。数据库结构与 v0.0.10 不同，不保证可覆盖安装或保留历史数据；不兼容主库重建须独立确认。Android 可能拒绝覆盖历史 versionCode 更高的预览包；不要仅为绕过限制而卸载，卸载会删除应用私有数据。已发布的 v0.0.10 标签和附件不变。

整合候选的双渠道已通过真实 Room Debug 核心批次、更新/关于页专项、隔离非 debuggable R8 会话检查及完整主机门禁。具体方法、设备和边界见[版本说明](docs/product/releases/v0.0.11.md#最终核心验收与历史证据)，较早的真机入口/媒体检查另行标注。GitHub 与 ModelScope 提供相同的双渠道开发签名 ARM64 APK，ModelScope 更新清单已上线。v0.0.10 没有应用内更新入口，首次升级须手动下载；隔离 API36 模拟器已验证两渠道系统安装器覆盖升级及 0.0.11 线上检查结果，但不构成一般历史数据兼容承诺。源码标签固定在 `a957defd`，后续发布文档提交不作为 APK 构建源码；精确身份与 CI 见[发布正文](https://github.com/dollarser/helix-agent/releases/tag/v0.0.11)。

## [0.0.10](https://github.com/dollarser/helix-agent/releases/tag/v0.0.10) - 2026-11-06（开发预览）

### 新功能

- 会话草稿关联项目，工作目录范围、来源检索及文件/结果预览更完整。
- Root 任务屏、可调预览、本地应用备份和可选的首次权限设置。
- 行内公式、离线 Mermaid/SVG 预览，以及连续听写和回复朗读改进。

### 改进

- 插件、技能和专家管理统一；会话菜单精简，需要配置时在选择能力后明确引导。
- Mobile Use 的 token/帧恢复、后台任务保留及有界诊断历史更可操作。
- 快速暂存检查和精确推送快照 hooks 与既有 CI 门禁配合。

### 错误修复

- 浏览器输入与归属恢复、账号变化后的模型选择、SAF 授权保留及有界完整文本读取。
- 备份中断清理和启动时数据库复检失败。

### 升级说明

versionCode 保持 1，开发签名证书不变。Room schema 兼容不覆盖旧专家载荷：升级前另存专家指令和重要内容。现有纯文本条目需要对离线数据库副本做外部一次性转换；v0.0.9 没有对应删除入口。也可暂缓升级，或明确接受私有数据丢失后全新安装。没有自动迁移或自动清理。电脑 ADB helper 在此已发布版本中仅支持 Developer Debug，不属于公开 Release APK 功能。

[中文版本说明](docs/product/releases/v0.0.10.md) · [English release notes](docs/product/releases/v0.0.10.en.md) · [完整源码比较](https://github.com/dollarser/helix-agent/compare/v0.0.9...v0.0.10)

## 0.0.9 - 2026-10-29

### 新功能

- 可在设置中创建、编辑和导入专家。选择专家时，会话保留当时的指令快照。

### 改进

- 会话加号聚焦材料、引用和已有能力。引用选择支持搜索和重试，插件选择在点击应用后生效。

### 错误修复

- 取消听写会保留原草稿；识别失败或结果为空时可在原面板重试。

[版本说明](docs/product/releases/v0.0.9.md) · [v0.0.8 → v0.0.9](https://github.com/dollarser/helix-agent/compare/v0.0.8...v0.0.9)

[发布页](https://github.com/dollarser/helix-agent/releases/tag/v0.0.9)

## 0.0.8

### 新功能

- 知识、笔记、导入资料和附件保存为共享目录中的开放文件，可经系统授权恢复旧资料库。会话可以引用选定内容。

### 改进

- 离线语音识别模型改为按需下载，简化下载、取消和失败反馈。

### 错误修复

- Advanced 新建终端不再受旧任务的停止或未知状态阻挡；读到实际 shell 提示符后才显示就绪。

[版本说明](docs/product/releases/v0.0.8.md) · [v0.0.7 → v0.0.8](https://github.com/dollarser/helix-agent/compare/v0.0.7...v0.0.8)

## 0.0.7 - 2026-10-24

### 新功能

- 通过账号登录访问内置模型。知识库分开管理原始资料、Markdown 笔记和资料问答。

### 改进

- 编辑已发消息时可先改稿再发送。Advanced Linux 作业默认直接使用已授权工作区，生成的文件留在原处。
- 云端语音支持分段请求和连续流，停止朗读和停止 Agent 可以分别操作。

[版本说明](docs/product/releases/v0.0.7.md) · [v0.0.6 → v0.0.7](https://github.com/dollarser/helix-agent/compare/v0.0.6...v0.0.7)

[历史发布记录](docs/evidence/development/v0.0.7-publication-2026-10-24.md)

## 0.0.6

### 新功能

- 可从动态目录选择内置模型，无需自行填写 API 密钥。

### 改进

- 模型和思考强度可一并保存或取消。Advanced 在首次获准的 Linux 作业或手动终端启动时准备运行环境。

### 错误修复

- 修复 Linux 作业标准输出未回填、清理目录时沿符号链接误删外部文件，以及自动标题覆盖手动命名。

[版本说明](docs/product/releases/v0.0.6.md) · [v0.0.5 → v0.0.6](https://github.com/dollarser/helix-agent/compare/v0.0.5...v0.0.6)

10 月 18 日同版本重发；10 月 20 日记录的本地候选没有替换该发布包。
