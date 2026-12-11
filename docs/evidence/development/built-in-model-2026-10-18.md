# 内置模型接入验收记录

任务：[HXA-307](../../development/tasks/HXA-307.md)。基线为 `main` / `00e529b9`；接续本任务已有未完成的 Provider/默认选择代码，保留全部既有工作。验证后仅本地提交，不推送、发布或更改已发布资产。

## 本地实现

固定内置 Qwen 来源、公开 Client ID 传输和不可编辑配置；新安装预选、已有明确选择与会话保持；复用图片与工具 SSE；连接事实与声明能力分开。401/429/502/504 提示按原调用身份展示，禁止自动重试和付费回退。设置与新空白会话披露云端数据范围，共享额度不显示成个人额度。

## 缺陷与修正

测试覆盖 provisioning 枚举和 504 超时映射。固定端点允许规范化地址显式带 `:443`，拒绝其他端口、路径、查询及来源。

内置请求体增加 one-shot 语义，阻止 503 + Retry-After 的 HTTP follow-up 重发，保留原状态和响应头。普通自配 API 默认传输行为不变。错误展示只给内置调用快照增加来源字段。

其他门禁曾发现固定内置模型与“所有来源都须手选”的旧测试断言冲突、简体中文资源漏项及描述中模型名触发 Android TypographyDashes。现已按新契约替换断言、补齐三套语言资源，并从描述移除重复模型名；单独的模型标识仍保留准确拼写，没有关闭 lint 或放宽检查。

Room 夹具只创建/删除独立临时库；界面夹具没有真实服务请求。每次 APK 替换前后逐表摘要一致；首次实际启动只增加内置 Provider，原生插件按既有注册流程递增 revision。原 Provider 全字段、会话/消息/调用及其他表保留；插件除 revision 外的内容、启用和默认选择一致。既有自配模型仍绑定原会话，冷启动和再启动截图/XML 中的模型名一致，没有被内置来源替换。测试运行器的语言设置已恢复，两个测试包已卸载，日常模拟器保留本轮 R8 包并停在 Advanced 供手测。此处使用主机默认多 ABI 构建在 ARM64 上运行，没有制作新的单 ABI 发布资产。

新增实现集中于 `BuiltInModel` / `BuiltInModelRegistration` / `BuiltInModelProvider` / `BuiltInModelRow` 及 `PublicClientWireClient`，现有 Factory、ProviderService、选模存储、错误投影和资源接入；没有新增依赖、Room schema 或第二套 Agent 执行循环。Provider ADR、当前状态、HXA 和双语 README 同步，README 明确已发布 v0.0.6 不含此接入。

## 2026-10-18 追加：动态目录、布局与插件版本身份

模型来源和插件同层入口改为 Material 可滚动 tabs，聊天配置入口等宽单列；选模弹窗使用统一滚动区域，保留原 Composer 同排及完全访问仅文字提醒。4 个内置插件和当前工具声明版本统一为 1；界面将安装 CAS 计数明确标为内部修订。原生内容/启用相同的启动不写库或递增，健康 repair 不换绑定；实际内容、启停或投影修复才递增。禁用下内容变化仍更新修订且不启用。

原生持久工具来源以 pluginId/runtimeId 识别。当前已安装数据的旧版本键由一个启动事务规范化，保留各范围明确禁用并移除旧键，不建立长期双轨。Mobile Use 授权仍由用户配置与持久会话选择派生；包版本、安装 revision 和运行 incarnation 不互作用户许可。单次证明与执行 ref 的替换保护保留；一次批准不会变成未来批准，ALLOW 不因单纯版本升级新增卡片。

Mobile Use 夹具限定在 Developer，目录和未许可 GET 按当前行为断言。4 GiB Gradle daemon 堆空间不足，完整 JVM/Release 门禁使用独立 6 GiB daemon、2 workers 并关闭项目并行。两渠道 UnitTest lint classpath 补齐 MockWebServer 锁定项。

合法成功空目录另有回归：`data: []` 清空缓存候选，失败仍保留原目录；当前用户目标不被替换。普通 API/订阅连接检查和通用配置验证遇到空目录仍失败且不新增生成请求。目录成功不被转写成推理或能力成功。

## 最新追加：显式保存、思考档位与普通版本呈现

本节对应 `608d4345` 之后的 Owner 反馈；不继承前轮通过结果。原生 revision 逻辑无需清零或再修改，普通就绪详情漏出的内部计数字段已移除；包详情继续显示声明版本 1，两渠道安装历史保留。

根因：内置能力将 reasoning 标为不支持，而精确内置来源禁止通用付费能力探测；原会话模型行点击直接调用切换，推理下拉也即时调用运行设置 setter。这两处改为同一弹窗编辑状态，保存经原有有序队列、空闲检查、原会话/原设置比较和当前模型校验，Room 中一次提交模型与强度。草稿保持内存编辑和既有物化流程，保存保留其他当前运行设置。取消/返回、刷新、身份变化和重建分别处理；失败保持编辑，保存中阻止重复提交。草稿将模型和强度在物化使用的同一锁内比较并替换，物化先取得锁则保存返回忙碌，不能静默报告成功；新会话/新弹窗使用请求代次隔离，旧成功或失败回执不能关闭或污染新弹窗。

### 开源与竞品核实

Owner 允许按最新开源 SGLang 检查，部署不支持时由 Owner 升级。官方 Qwen 仓库和模板由本次研究选作客户端已知适配参考，Owner 未确认该仓库/模板就是当前部署，不能将其写成用户确认的部署契约。[v0.5.21 发布](https://github.com/sgl-project/sglang/releases/tag/v0.5.21)是本次查询的最新稳定版。其 [OpenAI ModelCard](https://github.com/sgl-project/sglang/blob/v0.5.21/python/sglang/srt/entrypoints/openai/protocol.py) 没有模型思考档位枚举；[Chat 入口](https://github.com/sgl-project/sglang/blob/v0.5.21/python/sglang/srt/entrypoints/openai/serving_chat.py) 把请求 `reasoning_effort` 传给模板。通用 schema 接受某字符串不证明具体模型模板生效。

[官方 Qwen3.8-27B 模板](https://huggingface.co/Qwen/Qwen3.8-27B/blob/1d4bf0f2ff6012fd82039f2fa52739d0dd7c60c0/chat_template.jinja)的固定版本接受 `low/medium/xhigh`；默认 `xhigh`，直接 `high` 拒绝。精确内置 ID 因此提供默认/低/中/高，高沿用现有编码映射 `xhigh`，默认省略参数；未知动态 ID 不继承这些档位。界面说明默认不是关闭思考，实际部署效果尚待验证，不把模板提示等同于严格 token 预算。

可在隔离 Jinja2 3.1.6 环境中渲染固定版本的官方模板，对比低、中、xhigh、默认档位，以及 raw high 和显式关闭的处理。此方法无需运行模型或访问网关。

[Codex model/list](https://learn.chatgpt.com/docs/app-server#models)有专有 supportedReasoningEfforts/defaultReasoningEffort；[OpenRouter Models](https://openrouter.ai/docs/guides/best-practices/reasoning-tokens#discovering-per-model-reasoning-options)也有实际 per-model reasoning.supported_efforts/default_effort 等扩展；[OpenCode variants](https://opencode.ai/docs/models/#variants)体现 Provider 适配。这些不能当作 SGLang `/v1/models` 的通用标准。采用已有可信模型元数据优先，加精确官方模板契约，不引入启动/打开弹窗推理探测或新网关 API。

思考下拉打开后 Espresso 无法取得焦点，夹具通过 Instrumentation/UiAutomation 注入真实返回事件，继续核对取消及已保存状态。

夹具复核另将重开会话的等待条件改为组合 screen/runControl，确认已恢复持久模型和完整运行设置后再断言，避免读取旧 screen 或关闭后的临时默认值；同时补充真实外侧点击关闭与重开保持保存值的检查。此处只修正验收同步和补充覆盖，不改变生产保存逻辑。

Room 夹具显式使用 `runBlocking<Unit>`，确保 JUnit 能运行协程测试方法。

隔离 ProviderService 按生产启动路径 refresh，并等待目标行就绪，避免以初始空列表判断可用性。

重开会话时先把 SessionRunControlRecord 转为 RunControlConfig 再比较，核验实际 APPLIED 回执、后续请求及模拟响应 COMPLETED。

R8 冷启动会把 android_metadata 的 locale 从 zh_CN 规范化为系统的 zh_CN_#Hans，用户表、偏好、权限和显式禁用保持。运行器现在先自然启动原应用并等待实际页面，允许且单独记录仅该内部语言元数据的基线规范化；测试后恢复原语言时同样等待页面与原 locale 摘要，再做全表比较。保留原语言选择和系统配置，不用手写 SQLite locale 或清库掩盖差异。

### 提醒移除的候选与验收

实现仅删除 `ChatScreen` 空白内置会话的传输说明，以及 base/en/zh-rCN 对应字符串。增加独立公开 UI 回归 `OwnerBuiltinLiveUiTest`，要求明确的 owner opt-in、日常包白名单与真正空白新草稿；输入仅允许合成标记，不自动发送，不改 IME、不访问 App 私有状态。

文件、Browser、QuickJS 与 Plan 的工具声明统一为 1，保留执行协议、归属记录及持久版本计数。
