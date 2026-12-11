# ADR-PROVIDER-001: Provider 分类、模型选择、元数据与连接验证

Status: accepted
Date: 2026-09-16
HXA: HXA-166, HXA-190, HXA-191, HXA-222
Deciders: Project owner（当前有效决定；授权按需求合并重编，不新增功能接受范围）

## Context

用户需要按会话选择模型，并能区分账号可用、服务端声明与真实能力。模型目录和推理参数不能写死。Provider 可以来自用户配置的 API/自建服务、订阅/managed account，或设备内模型资产；这些是产品 provisioning 方式，不等于 transport 或数据 residence。执行位置、认证方式和产品来源都不应隐式决定它能否驱动完整 Agent loop。
## Decision

### 官方服务与来源边界

官方部署的账号、推理和语音基址集中于 App `OfficialServices`：`https://accounts.hilex.me`、`https://api.hilex.me/v1` 和 `wss://api.hilex.me`。Owner 确认新旧部署令牌通用；持久账号会话只保存令牌、有效期及会话身份，不保存或判断签发域，不因换域强制重新登录。账号 `/auth/*` 保持 accounts 主机；内置目录与对话从包含 `/v1` 的统一推理基址追加一次方法路径；语音 WS 从无 `/v1` 的统一 WS 基址派生。当前账号令牌目标只允许 accounts/api 两个 HTTPS 主机和精确官方 WS 路径，禁用旧语音域、重定向及旧域回退；用户自配 provider 不受本次部署变更影响。

- 合法成功空目录表示当前没有候选，须清除旧目录候选并保留已选目标；查询失败与成功空目录分别保存。自配 API 的合法空目录可证明目录连接成功，但不证明生成可用；订阅认证连接仍按适配器契约处理，空目录不能触发额外生成。

- HXA-307 增加 `BUNDLED_SERVICE` provisioning：项目提供的固定 HTTPS 云端服务，连接元数据仍为 Network + None（无用户自配 Key alias），请求鉴权改由应用账号会话注入 Bearer。地址固定，登录入口位于抽屉固定顶部、设置及对话选模；不把账号令牌写进 Provider 配置。模型链路仅允许固定 `GET /v1/models?output_modalities=all`（及编码后的 `after_id`）、`POST /v1/chat/completions` 与 `POST /v1/responses`；显式语义检索另走固定 `/v1/embeddings`，拒绝重定向、路径/端口/来源变化、调用方覆盖认证头；同时发送固定公开 ClientID 作为客户端标识（不能单独鉴权），不直连推理端口、不回退其他 Provider。
- 内置服务不暴露地址、凭据或协议编辑；内置聊天模型直接在会话选择器按网关目录和明确用途启用，无需 API 管理勾选。目录的刷新、缓存与模型下架判定见[内置目录生命周期](#内置目录的当前生命周期与部署边界)。目录不能证明推理授权、连通性或模型能力，不发送推理健康探测、不伪造连接通过。已知 Qwen3.8-27B 与 gpt-6-luna 分别采用各自已核实的部署能力，后续新 ID 不继承视觉/工具/思考强度支持；窗口从同一账号目录中精确模型的合法元数据发现，缺失保持未知，不能把模型名或目录成员身份当作窗口证据。已知 Qwen3.8-27B 的思考档位按下述固定官方模板契约提供，不从目录成员关系推断。新草稿不自动选静态模型，已有明确选择、Session/Turn 目标不改写，错误仍由真实调用处理。
- 内置服务的数据处理范围在项目文档说明；会话窗口不显示传输消息、上下文、工具结果或图片至服务器的提醒。未知留存/训练政策不作承诺。账号权限与额度由服务端管理，额度页面使用独立账号接口的真实快照；目录、客户端用量估算和本地扣减都不冒充可用余额。401 显示登录/重新登录或账号权限错误，并与用户 API Key 错误区分，429 不猜测具体配额原因/重置时间，502/504 分别呈现服务故障/超时。错误显示读取原调用快照身份，恢复沿用该模型。

- Endpoint 分类只描述首跳连接地址，不能证明下游数据驻留或此前已按 host:port 授权。回环可能是转发器；UI 使用本机/局域网/公网/自定义地址等连接标签，不宣称数据不会离开设备。`ON_DEVICE_LOCAL` 仍表示直接设备内推理，连接标签不改变网络、工具或会话授权。

- 2026-10-14 Owner明确将服务端日志关联限定为Debug且自定义API后端：App HTTP层只在宿主FLAG_DEBUGGABLE与自定义表单的显式来源标记同时满足时，读取已有LocalModelCallContext原Turn/model-call身份并发送`x-helix-turn-id`、`x-helix-model-call-id`，覆盖三个网络协议。仅HTTP头、不进入模型JSON/提示词、不是认证或执行授权；Release、官方表单、订阅、设备内模型及无Turn身份的目录/连接探测不发送。既有LineStore保存开发诊断资格与实际transport绑定，旧记录无标记不回填，不依据域名猜测。用户headers不能伪造宿主保留头，没有用户设置入口、Room schema、核心循环或协议适配器修改。

- 2026-10-09 HXA-249：Chat Completions 在 wire 编码时聚合连续前导 SYSTEM 文本为一条同角色消息，以兼容已复现拒绝多 system 的模型服务。保留文本顺序、原历史/来源与观察数据标记，不移动后置 system、不改权限或工具绑定，不做失败后的协议回退/自动重试。仅编码投影，其他协议沿用其原契约。

### 模型配置与会话选择

- 会话输入区只保留一个模型入口；弹窗内暂存模型与该待选模型的推理强度，点击行不提交或关闭。切换待选模型先将待选强度重置为默认，再显示该模型选项；只有“保存”把二者一次提交后关闭。“取消”、返回、外部关闭均丢弃；重开读取已保存值。目录刷新不替换待选目标，新候选已失效时禁止保存；真实会话/已保存模型或强度变化废弃旧编辑，重建只恢复同身份编辑。

- Provider 管理首页按构建渠道提供入口：Hilex（Standard，`consumer`）和 Hilex Pro（`developer`）均提供本地模型与 API / 自建服务，Pro 另提供订阅账号。内置服务的模型在会话选择器中选择。订阅受构建依赖、来源解析和适配器准入共同限制，不仅隐藏按钮；旧受管记录不删除但不能在 consumer 调用。配置页统一命名为“模型”，常驻分类直接切换相应来源，不再增加来源首页及重复标题。开发者包中的交互/权限模式不改变安装包渠道。
- **按接入方式分类，不按付费方式分类。** Kimi Code、MiniMax Token Plan 等若使用 endpoint + API Key，属于 `USER_CONFIGURED`，两渠道均可接入；不登记为 managed subscription，不要求专用登录 Runtime。套餐 Key 与按量 Key 的适用范围由厂商决定，Helix 不自动切换计费来源。
- 网络首次接入表单顺序为名称、接口协议、API 地址、API Key、高级选项（自定义 header 名称和值）、模型列表与添加模型。API Key 始终显示且可留空，服务端认证失败由连接测试报告；编辑时留空保留已有密钥，不因模板非必填而删除。新建与编辑自配 API 使用同一单页编辑器，连接与模型多选共同暂存。高级 header 仍受原有白名单约束，不能代替凭据存储。
- 模型显示名称可选，留空使用服务端模型名称；显示名称按 Provider/model 保存，仅用于展示，不改变请求标识和能力证据。
- 点击“添加模型”后可显式在线获取目录，在可编辑下拉框中选择或手输服务端模型名称。新建与编辑复用相同的模型添加组件，可连续加入多项模型与可选显示名，再通过页尾唯一“保存”提交连接与完整模型选择；成功后关闭，失败保留草稿。“取消”、返回和外部关闭丢弃全部未保存修改。发现使用当前表单和临时凭据，不能保存临时 Provider 或连接成功状态；用户配置的 HTTP endpoint 只显示非阻塞风险提示，不再单独确认；过期响应不得覆盖修改后的表单。用户选择持久保存，但不充当能力检测证据。
- 自配 API、订阅与本地来源共用模型管理：完整目录、显式有序候选与精确模型证据分开；内置目录由网关维护且不暴露配置。新建会话优先继承当前会话的精确 Provider/model（包括明确未绑定）；没有当前会话时使用已保存的草稿选择，不从目录或其他来源隐式回退。该 UI 偏好不改变候选目录、现有 Session 或 Turn。空选择不回退全量，目录刷新不改变偏好。API/订阅可手动添加模型 ID；设备内只允许已安装资产。候选隐藏不删除文件、不退出账号、不改变现有 Session/Turn 的目标。
- API 与订阅来源首页展示已保存勾选的模型列表，按精确模型提供基础生成测试、能力检测和上下文设置，不保留绑定来源基础模型的全局高级选项。API 连接测试只读取目录；订阅账号连接检查放在管理订阅登录子页面，保留原账号验证语义。API 服务编辑器与订阅模型管理复用同一模型列表、手填添加、显示名、选择草稿和逐模型验证组件；保存才提交候选，关闭丢弃草稿，测试与上下文独立操作不隐式保存候选。模型名称与整行可勾选，只保留一个候选选择框。未接入完整目录的适配器明确范围，不能用单一模型回退伪装完整服务端目录；未返回上下文窗口时明确未知，估算值不能冒充官方上限。
- 请求预算取手动窗口与服务端窗口中已知的较小值；两者均未知时使用 200,000 tokens 的回退窗口。自动压缩默认开启，输入触发线为有效窗口的 80%；每次发送前还检查本轮输出预留。点击输入区的上下文占比可查看窗口来源、实测或估算的输入用量，以及已有的历史、指令、工具和图片分类估算。
- 模型偏好和显示名称更新不废止已有连接/能力证据；真实接入配置和相关本地运行参数变化仍失效。能力检测绑定精确 provider/model 与配置生命周期，不先修改来源基础模型；检测 B 不外推 A 或其他模型的工具能力。

- 用户在没有活动轮次或待确认发送时选择会话 Provider/model；尚未物化的草稿只在内存中更新模型；发送、添加附件等操作需要持久会话时，一并保存草稿的模型选择。不修改其他会话或 Provider 默认值，不自动发送。历史消息保留，每轮保存实际目标快照。普通程序化切换继续重置到默认；选模弹窗保存显式选择的合法强度。
### Provider 身份、元数据与能力验证

- **Provider 分类采用正交维度，不使用一个 `API | SUBSCRIPTION | LOCAL` 枚举同时表达所有事实。** 产品 UI 可以提供 `API / Self-hosted`、`Subscription / Managed account`、`On-device` 三组，但底层至少分别记录 provisioning/ownership、transport、residence 与 auth source。
- provisioning 表示“配置与凭据由谁管理”：当前目标值为 `USER_CONFIGURED`、`BUNDLED_SERVICE`、`MANAGED_ACCOUNT`、`ON_DEVICE_ASSET`；它决定编辑权和账号/资产管理入口，不直接决定网络位置。内置来源只提供对话选模，不提供用户配置卡片；数据处理范围保留在项目文档。
- transport 表示“模型请求怎么送达”：`Network(protocol, endpoint)` 或 `OnDeviceLocal`。`MANAGED_ACCOUNT` 通常仍走 `Network`；`USER_CONFIGURED` 也可以指向 loopback、LAN 或公网。
- auth source 与 transport/residence 正交：network Provider 可以无认证、使用 SecretStore alias，或由 managed account/token 提供认证。API key 是否存在不能用来判断 Provider 是否“线上/本地”。
- **设备内本地模型是一等 Provider。** `ON_DEVICE_ASSET + OnDeviceLocal` 可以作为当前 Session/Turn 的主 `ModelProvider`，并在 capability 满足时直接驱动完整 Agent loop、工具调用与 Goal/Task 流程；摘要、标题、分类和纯聊天只是低风险验证/降级场景，不是架构上限。
- Provider 的运行位置与 Agent 能力正交。network API、自建服务、managed subscription、on-device 都通过同一 `ModelRequest`/`ModelEvent` 和 capability 语义进入 AgentLoop；工具调用最终仍走统一 Dispatcher/Policy/Approval/Audit，设备内模型不因运行在本机而获得更高权限。
- `OnDeviceLocal` 使用显式 `ON_DEVICE_LOCAL` residence，不伪造 loopback HTTP endpoint；它与现有 `ON_DEVICE_LOOPBACK` 严格区分。前者是不经过网络 endpoint 的直接本地 runtime，后者仍是 HTTP/其他 network transport 指向 127.0.0.1/::1。
- **Ollama、SGLang、vLLM 属于自建 network Provider，而不是 `OnDeviceLocal`。** 只要 Helix 通过 endpoint 请求它们，就按规范 endpoint 计算 residence：loopback→`ON_DEVICE_LOOPBACK`，私网→`USER_AUTHORIZED_LAN`，公网/未知远端→相应 remote residence；不能按模板名、是否同一台设备部署或是否需要 key 猜测。
- 完整 Agent loop 的可用性由真实 capability probe、模型元数据、上下文容量、结构化/工具调用能力和任务 eval 决定。能力不足时必须 fail closed 或做用户可见降级；不能仅因为模型是“本地模型/小模型”就禁止 `toolCalls=true`，也不能仅因为支持 grammar/JSON 就假定其规划能力足够。
- 模型目录按 Provider transport identity 与精确模型 ID 保存版本化公开元数据：network identity 使用规范 endpoint；on-device 使用稳定非 URL 的本地 transport/asset identity。推理选项、视觉、上下文窗口允许未知。未知不等于不支持，空推理列表表示不可选。不由模型名字猜能力、价格或固定维护服务端模型白名单。
- 推理选项使用有界 token 值；本地 OFF 表示不发送 effort，服务端 none 是独立选项。UI 与请求组装读取同一目录，发送前校验；无逐模型目录时，只能使用已有精确探测或用户可见配置，不外推到其他模型。
- `MANAGED_ACCOUNT` 是 provisioning/auth 语义，不是第三种 transport。具有真实认证目录的订阅适配器以认证目录请求成功且有效为账号连接成功；不选模型、不发生成、不用缓存冒充认证成功。401 最多一次刷新。其实际模型请求仍由对应 network adapter/endpoint 执行，并遵守 network residence/egress 规则。无认证目录能力的适配器在账号页提示手动添加模型，用户可在模型页对指定 ID 发起真实生成验证。见[订阅注册与选模决定](002-subscription-adapters.md#decision-history--2026-12-02-订阅注册与选模分开)。
- 自配 API 的连接测试只调用适配器模型目录接口，不携带测试模型、不调用生成、能力或上下文探测。合法空目录也证明目录请求成功；不因来源基础模型缺失或不是对话模型而把服务连接标失败。目录接口不支持时明确提示，绝不偷偷回退生成，也不撤销此前独立验证的模型请求。来源目录状态与逐模型生成／能力证据分开，目录成功不证明生成、工具、视觉、推理或配额。能力检测是用户针对具体模型的显式动作，使用合成工具/图片且不执行设备副作用；未测标未知，不因某档推理未测而否定全部连接。
- 生成协议检查识别合法的推理/内容流事件，不能仅把可见 TextDelta 当唯一活性证据；仅成功建立网络连接也不能证明协议成功。
- 基础生成测试保持一次无工具短请求，输出预算为 2048 tokens，为服务端默认推理留出空间。合法 `length` 结束但无内容记为 `OUTPUT_TOKEN_LIMIT`，不误报协议损坏，也不冒充生成通过；不隐式追加付费重试。
- 工具在注册边界使用 `[A-Za-z0-9_-]{1,64}` 可移植身份，Provider 按相同名称发送声明和历史调用，不再生成协议私有别名。远端 MCP/A2A 原名由注册映射保留，实际远端调用仍用原名；来源与权限读取结构化 origin。返回名称只接受本次实际声明集合，历史-only 工具不获得新调用资格。Chat 名称分块在首个非空参数或工具调用结束前拼接完成，参数开始后的名称变更失败；未知名称不能进入 Dispatcher。

### 模型推理重试

模型适配器报告重发资格和失败阶段，Agent Loop 对同一推理步骤统一计数，最多额外尝试五次。可重试的空响应与部分文本替换共用该预算。已显示文本的请求只有在允许重发、仅产生可见文本，且流诊断明确为缺终态 EOF 或读取超时时才可替换。推理内容、工具片段、原生搜索和已提交的托管执行均阻止这种替换。实现与判定用例见 [ModelRecoveryPolicy](../../../core/agent/src/main/kotlin/com/hilex/core/agent/ModelRecoveryPolicy.kt) 和[策略测试](../../../core/agent/src/test/kotlin/com/hilex/core/agent/ModelRecoveryPolicyTest.kt)。

### 内置目录的当前生命周期与部署边界

登录/账号变化、进入绑定内置服务的会话、该会话回前台和打开选择器按有效期刷新。成功目录缓存 5 分钟，失败/部分结果 1 分钟；手动刷新防连点 3 秒，单飞查询与 10 秒超时保持。列表与窗口共享带输出模态过滤的有界分页目录，失败保留同账号最近成功数据，取消或分页失败不发布半份目录。完整目录确认模型缺席后，该不可用事实不因 TTL 到期或刷新失败消失；部分目录只提供正向成员证据，后续正向条目恢复可用性。自配 Provider 的手填模型不由目录缺席撤销，发现仍由用户显式触发。

历史会话保留所选 Provider/model 及消息、工具结果，用户可在原会话空闲时显式换模，对后续请求生效。目录变化和模型错误不自动换模、重放请求或修改在途 Turn/队列冻结目标。明确的 model_not_found 或指向 model 参数的权限拒绝只触发受单飞/防连点约束的一次刷新；普通 404、超时、认证失败或 5xx 不构成下架证据。

内置 Luna 的 OFF 显式映射为 `none`，其他思考强度按已验证的部署契约选择 Responses。两条路径在发送前确定。图片仍须来自授权绑定的制品，Luna 接受已验证的 PNG/JPEG/WebP 内联图片。Provider 按本轮上下文原样发送文本、工具结果和图片，输出上限仅在调用方提供时编码。网关按服务端现行限制接收或拒绝请求；App 将错误归属到本次请求。

官方嵌入调用保留独立资料外发同意与索引生命周期；精确 text-embedding-3-small 每批 1–32 项、各项非空白且不超过 8192 UTF-8 字节、整批不超过 32768 字节。这是当前网关预留限制，不外推到普通 OpenAI 服务或其他模型。目录存在不自动启动索引或证明嵌入请求成功。

账号登录使用邮箱与密码；服务器 `display_name` 可重复且可修改，稳定 `id` 才是认证和通知归属。注册展示名选填，省略由服务器默认“用户”。个人资料用户名同步服务器，不再持久化安装级用户名；本地仅保存头像。改名使用登录态与只含 `display_name` 的 `PATCH /account/profile`，保留登录代际及按账号 ID 隔离的数据；具体校验、限频与失败边界见账号接入说明。

账号通知、密码与用量属于账号管理，当前客户端范围见[账号接入](../../development/account-login-integration.md)。通知当前首页缓存为五小时、账号与登录 identity 隔离的私有持久缓存；历史章节中的“正文仅内存”由 2026-11-17 决策替代，不作为现行规则。

### 选择回执、模型健康与账号生命周期

- 模型候选保存不等于会话切换。用户点击保存才进入发送同序队列；对话框等待实际提交回执。保存比较原会话、原 Provider/model 和原强度，重校验忙碌及当前可选性。忙碌、会话/设置已变化、不可用或失败保持弹窗，不改活动 Turn；持久模型与显式推理强度在同一 Room 事务提交，其他运行设置取当前值保留。草稿仍只更新内存，在物化共用锁内一次比较并替换模型与强度，物化先获锁则拒绝保存，不返回虚假成功。保存中禁用重复提交，异步回执绑定原会话/编辑请求代次，不能关闭或污染新弹窗；取消不冒充已提交撤回。
- 来源连接、精确模型基础生成、可选能力分开记账。基础模型 A 的普通生成错误不能使同来源 B 失效；认证/来源错误影响来源。订阅认证目录成功不产生基础生成成功证据；显式生成检测单独披露资源/额度使用。
- Runtime 公开本地账号状态与随机登录 revision，不公开凭据或账号身份。新登录、退出和损坏使旧账号证据与在途探测失效；刷新保留登录 revision。旧凭据刷新不得复活退出、覆盖新登录或删除较新的成功轮换。暂时不可查询不等于已退出。
- AgentLoop 以准入冻结的精确模型创建适配器，后续回填/压缩/继续使用同一目标。账号/接入状态变化不能静默换目标；本地校验不承诺撤回远端已经接受的请求。

### On-device runtime baseline

- `LocalModelProvider` 只依赖 framework-free `LocalInferenceRuntimePort`，复用现有 `ModelEvent`；主进程通过非导出的 `:model_runtime` 服务和 typed Binder 调用 JNI，llama.cpp 是 backend，不运行 HTTP server。
- 首版 CPU、一个 loaded model、一个 active generation；主进程按内容 ID、普通文件类型和大小定位资产，以只读 PFD 交接。私有服务核对收到的 FD 类型、大小、GGUF 头和完整 SHA-256，再将偏移归零交给 JNI。模型及 generation handle 是进程本地 ownership，不是 durable Turn identity。
- 大请求/结果通过文件描述符传输，各限 1 MiB；首版 native 完整生成后解析为 text/reasoning/tool/usage/terminal，再发出既有事件。此版本为有界缓冲输出，不承诺首 token 流式延迟。使用资产内置 chat template，不按模型名字猜格式；工具最终仍由 Harness 校验。
- 取消必须得到 executor exit 或 Binder death 证明；仅收到请求/ACK 不释放 owner。强制终止后的请求返回 `LOCAL_CANCEL_TIMEOUT`，不能返回成功；进程死亡不重放旧 generation。
- 默认 context 4096、2 threads、greedy decoding；现有上下文设置允许显式选择 1024–32768，实际不超过模型 metadata 上限。metadata/probe/generation 使用同一配置，不因查询 metadata 重置 context。首版不接受图片、非零 temperature 或自定义 stop sequences。模板自身 stop markers 和工具 grammar 由 backend 处理，grammar 不替代工具校验或保证答案正确。
- 加载前使用当前可用内存、权重大小与 F16 KV 估算及保留空间检查资源预算，失败返回 `LOCAL_RUNTIME_OOM`，允许用户降低 context 重试，不静默缩小请求配置。估算不是跨架构/OEM 的容量保证，Binder death 仍须处理。输出预算耗尽返回 usage + `LOCAL_OUTPUT_LIMIT`，不执行截断的调用；能力探测对明确不支持图片的设备内 runtime 执行文本/工具阶段并保持 vision=false，不影响网络 Provider 的五阶段探测。
- 模型不打包入 APK。显式 direct HTTPS URL + SHA-256 + 大小下载，Range 重试、临时文件校验及原子发布；每资产最多 8 GiB、总资产 12 GiB、最多 16 个，仅保留一个待续传文件。切换模型不自动删除此前下载；用户可先明确确认清理后再下载其他模型。清理只处理私有下载目录内已识别的普通残片文件及模型资产目录中的中断发布副本，与下载共用互斥锁并校验确认快照；忙碌或快照变化时保留文件并允许刷新重试。占用展示是已识别模型与下载残片的逻辑文件大小，不代表应用总占用。模型文件在开发期 Room baseline 重建后重新登记为未测试。
- native source 固定 commit 与 archive SHA-256，许可证随 APK 携带；版本事实和设备验收边界写入 HXA-222 证据。共享 UID 的 private process 提供 crash/lifecycle 隔离，不构成凭据安全沙箱。

自配置 Provider 的协议可由用户显式选择 OpenAI Chat Completions、OpenAI Responses 或 Anthropic Messages，不由品牌模板锁定。协议变更使在线目录结果失效；保存与目录探测使用所选协议，保存后的能力与连接需按现有流程重新验证。订阅及本地模型不暴露无意义的 HTTP 协议切换。
## Alternatives considered

不以目录第一项或名称猜廉价模型；不把认证成功显示成全部能力通过；不以修改全局 Provider 设置实现会话切换。不把本地模型限制为摘要/辅助调用，也不把 `127.0.0.1` 假 endpoint 当作正式 `OnDeviceLocal` 抽象。不采用 `ProviderKind = API | SUBSCRIPTION | LOCAL` 单枚举，因为它会把 provisioning、transport、residence 与 auth 四个不同问题压成一个维度，并错误地把 Ollama/SGLang/vLLM 或 managed subscription 分类成特殊 Agent 路径。
## Consequences

同一主题使用一份有效契约。`ProviderConfig`/`ProviderDescriptor` 使用类型化 connection；Room v1 baseline 持久化 provisioning/transport/auth，非法组合 fail closed。设备内推理免于 network egress 提示，但随后工具效果不因此免于授权。实现和 host 编译不等于真实模型完整 Agent loop、性能、热或内存验收；accepted 始终只表示设计决定。
## Verification

验证目录/认证失败、模型切换的并发拒绝、推理重置、目录变更、reasoning-only 流及请求名称映射；增加分类矩阵：同一 Ollama/SGLang/vLLM 模板的 loopback/LAN/public endpoint 必须得到不同 residence，但 transport 均为 Network；managed subscription 必须是 Network + ManagedAccount 而不是独立 transport；on-device 配置不得含 endpoint/protocol/secret。设备内 Provider 还需覆盖完整 Agent loop 的工具调用、长上下文、错误恢复、资源/热/内存、模型资产完整性和与 network Provider 的同任务 eval。真实账号、模拟器与真机验证分别按根目录 [AGENTS.md](../../../AGENTS.md#verification-and-device-authorization) 的当前授权范围执行，不能把授权视为验收证据。
## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。
## References

- [Provider 设置实现与验证](../../evidence/development/provider-settings-2026-09-29.md)

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## 历史决定与原候选证据

以下按原记录保留决定理由、后续取代关系和当时验收；现行规则以上方 Decision 及当前契约段落为准。历史中的“当前”“首版”“未实现”均属于该日期，不授予新任务或证明当前候选通过。原章节标题和锚点保持，便于既有引用追溯。

## Decision history — 2026-11-15：Luna 思考与工具协议

内置 Luna 按 Owner 提供的网关契约与[官方模型说明](https://developers.openai.com/api/docs/models/gpt-6-luna.md)支持工具和思考。默认 OFF 显式映射 `none`，避免省略参数后触发上游默认 medium；none 使用 Chat Completions，其余思考强度在请求发出前选择 Responses，包括后续工具结果回填，不在失败后切换协议或静默降低思考强度。账号传输为 Responses 增加固定目标，保留同一次调用的账号身份、刷新与取消边界。Qwen 仍为 Chat + 显式 local 路由，自配 API 的用户协议配置不改写。项目内置默认模型刷新使用仓库的显式原位更新，不向已有主键重复插入，也不以删除重建方式打断旧会话的 provider 关联。

以上为客户端部署契约，目录返回不证明生成可用；本地模拟覆盖参数、流式工具、回填和失败不降级，生产网关的 Responses/工具闭环需独立真实验证，不能以 mock 或官方 OpenAI 支持替代网关实测。

## Decision history — 2026-11-03：历史请求诊断与内置窗口发现

Owner 要求定位旧会话持续失败，并保留服务器 400 的具体说明。HTTP 错误仍只读有界前缀，新增选取 `message/detail` 的脱敏 UTF-8 摘要（最多 768 字节）、错误类型/码和参数名，不保存完整响应或请求。摘要只进入可过期诊断详情；长期 Room 审计保留状态、结构化类型、参数与原调用身份，剔除自由文本摘要。服务端文字是不可信诊断数据，不是权限、工具指令或新的重试依据；默认会话界面不堆砌错误正文。旧请求当时丢失的文字不伪造补全。

内置适配器不再固定返回“窗口未知”，通过原账号传输读取已允许的带输出模态过滤目录，只采用准确模型条目的合法数值元数据；不读未经允许的未过滤目录或猜测全局 `/get_server_info`。缺少窗口证据时，首次已登录请求尝试读取，窗口字段复用账号作用域的有界分页模型目录；失败/缺失按该目录刷新尝试缓存一分钟，避免每个 token 或回填请求反复探测；取消保持有效。仅服务端实际窗口可收紧已有手动/默认窗口，不硬编码一个未经部署证实的 Qwen 上限；目录成员身份不赋予生成权限。

## Decision history — 2026-11-08：缓存计量与协议边界

保留服务端可选缓存读取/写入输入数到既有 ModelCall usage JSON，缺失或非法为未知而非 0。Anthropic 完整输入继续为普通输入、缓存读、缓存写之和，累计 usage 增量替换同名字段而非再次相加；OpenAI 输入总数已包含缓存部分，不能再加。缓存细分不扣减上下文或 Turn/Goal 的完整 token 计量，也不据此推测费用、后台实现或真实命中。

缓存配置属于精确服务/协议/模型能力，不能由兼容 API 名称推断。Anthropic 的顶层/块级 `cache_control`、OpenAI 新旧模型的隐式缓存及 Responses 专用断点参数、自托管引擎自动前缀缓存分开处理。本轮不向任意兼容端点增加参数、不调用管理接口改服务端缓存配置、不升级留存期限；后续启用专用策略需核实模型支持、费用与数据留存影响。官方来源和实际验证见[长任务缓存验证](../../evidence/development/long-task-cache-2026-11-08.md)。

## Decision history — 2026-11-12：Responses 可选工具参数

Responses function 工具显式发送 `strict: false`，保持 canonical input schema 的 required/optional 与嵌套约束原样，不把可省略字段改成必填或 nullable。省略 strict 会触发服务端 strict 规范化，导致首次分页等调用被迫伪造 cursor；参见 [OpenAI function calling strict mode](https://developers.openai.com/api/docs/guides/function-calling#strict-mode)。该设置仅属于 Responses function wire envelope，原生 web_search、其他协议与本地 schema → policy → authorization 校验链保持不变；服务端 best-effort 输出不授予执行权限。

## Decision history

- 2026-11-29：OpenAI Chat、Responses 与 Anthropic 的 HTTP 流共用 `provider/api` 中的增量 UTF-8 和 SSE 分帧。各适配器分别解释事件、判断完成并映射错误；分块方式不改变模型事件语义。此前一次分块修复需要同步改三份读取器（`31c622c49`）。两家官方 SDK 同样由 SSE decoder 生成事件，再交给上层 stream 解释。[OpenAI Python v1.109.1](https://github.com/openai/openai-python/blob/v1.109.1/src/openai/_streaming.py) · [Anthropic Python v0.49.0](https://github.com/anthropics/anthropic-sdk-python/blob/v0.49.0/src/anthropic/_streaming.py)
  - Antigravity 订阅复用同一分帧器。按 WHATWG SSE，增量解码只剥离流首一个 UTF-8 BOM，CR、LF 和 CRLF 都可结束一行，多个 `data:` 值用 LF 连接。两个官方 SDK 可作为分帧与协议解释分层的依据；BOM 规则来自标准。Helix 延续严格 UTF-8 校验以及各入口的 EOF 契约。三个 HTTP provider 保留已换行的待发数据，丢弃未换行的末行；Antigravity 还处理未换行的末行，按响应中的完成原因、拒绝或错误结算，缺终态报协议错误。[WHATWG SSE](https://html.spec.whatwg.org/multipage/server-sent-events.html#interpreting-an-event-stream)
  - Google 的 Gemini JS SDK 以 `TextDecoderStream("utf8", { fatal: true })` 严格解码，再对 `data:` 的 JSON 做独立解析。Antigravity 的 2 MiB 限额、EOF 收尾和工具回放沿用本地订阅契约。[Google Generative AI JS v0.24.1](https://github.com/google-gemini/generative-ai-js/blob/v0.24.1/src/requests/stream-reader.ts)
  - HTTP provider 延续每行 1,048,576、事件 data 缓冲区 8,388,608 个 UTF-16 单元的上限，分帧失败时丢弃本次 feed 的事件。Antigravity 延续每行 2 MiB 原始字节上限；每次追加 data 时，既有缓冲区长度加当前原始字段行长度最多 2,097,152 个 UTF-16 单元。它按线序交付已解出的事件，遇到协议终态即停止读取本块。

- **2026-11-12（API Key 显示）**：所有者要求可主动查看自行配置服务的已保存 Key。默认隐藏，只有点击眼睛才经服务层按需读取；显示值与替换输入分离，查看不写配置。隐藏、关闭、切换服务或进入后台时丢弃展示引用并取消读取，过期响应不得恢复显示；窗口禁用截图/最近任务预览，不记录明文日志，不把展示值放入保存状态。内置服务与订阅凭据不开放此入口。

- **2026-10-28**：Owner 授权统一推理域名直接切换，采用三基址与派生端点；移除独立官方 ASR/TTS 地址配置和旧语音令牌白名单。保留 2026-10-21 等历史阶段事实，当前契约以本 Decision 与[统一网关说明](../../development/cloud-speech-integration.md#当前统一网关owner-契约2026-10-28)为准。通过本地 mock 验证，不因此授权真实账号/音频/付费模型调用。

- **2026-10-18（HXA-307）**：Owner 明确授权内置 Qwen3.8-27B 和 `X-Client-Id` 项目网关，采用免配置初始入口与普通 Provider 执行链路；保留用户自配来源、已有数据/选择与渠道能力。采用 [OpenCode 官方 FAQ](https://dev.opencode.ai/) 的内置/自配并存方式，不继承其免费模型数据政策。白名单是实时联调条件，不是本地实现条件；禁止借既有私有 API Key 绕过。实现与验证见 [HXA-307](../../development/tasks/HXA-307.md)。

- 2026-10-14：Owner服务端代理支持request/SSE response ID关联，要求纯Debug且自定义API、不猜域名、允许三个协议。来源入口目前只在草稿保存templateId，执行配置没有历史入口；在已有开发状态存储记录明确创建/保存自定义表单的资格，绑定精确transport，缺失/变更即不发送；编辑先清资格、提交成功再记录，删除清理。沿[OpenAI请求ID调试实践](https://developers.openai.com/api/reference/overview/#debugging-requests)使用独立传输元数据，不改权限或借模板授权，不替换服务端request ID。核心/ModelRequest/协议岛保持；旧请求不能追补，真实代理关联需当轮模型验收，主机回归不计外部服务通过。

- **2026-10-04**：按所有者要求，选模弹窗独立于已有 Provider 提供 API、本地模型及渠道允许的订阅配置入口，直接进入对应分类；空列表与搜索无结果仍能配置。模型页默认 API，保留当前分类并使用常驻分类切换，移除重复 Provider 标题及“返回模型来源”。来源切换不触发登录、下载或探测，返回沿用应用导航栈。

- **2026-09-30（订阅渠道与 Key 分类）**：所有者指定 consumer 只保留 API/本地模型；developer 的账号订阅顺序为 Codex、Claude、Google Antigravity、GitHub Copilot、Grok (X Premium)。Key 型套餐仍使用普通 API 表单和模型管理，详见[新增接入证据](../../evidence/development/subscription-antigravity-2026-09-30.md)。

- **2026-09-30 Provider 使用链路收口**：所有者要求完成使用链路、验证与候选提交，明确应用回执、三级健康、登录 revision 和实际适配器目标；不扩展为 Project Memory 或其他候选。实现及验证见[收口记录](../../evidence/development/provider-chain-closeout-2026-09-30.md)。

- **2026-09-30 模型管理统一**：所有者要求参考主流竞品优化三类 Provider。采用目录/选择器可见性分离、共同模型管理、精确模型参数与检测、友好本地名称及隐藏不打断会话。候选偏好不是权限来源；来源认证和各 Runtime 生命周期保持独立。实现、官方参考与验证见[模型管理记录](../../evidence/development/provider-model-management-2026-09-30.md)。

- 2026-09-30 Runtime 矩阵修复：设备内模型的 IO、取消控制和强退使用独立有界无队列通道；调用方超时不证明远端退出。尚未收到 generate 提交返回时，取消必须退役原进程，不能以过早的无 active 回执放行。原绑定死亡使旧 handle 失效，旧清理不得清除新绑定；拒绝请求也关闭 PFD。主机/设备证据分开记录于[故障矩阵](../../evidence/development/runtime-fault-matrix-2026-09-30.md)。

- **2026-09-30 审查修复**：用户模型选择和发送共用有序准入。已授权的 `helix.settings.apply` 可以通过绑定当前工具调用的专用入口修改会话未来默认值；不能改当前 Turn 冻结参数，所有 backfill/视觉目标继续读取 runtime snapshot。普通 UI 模型选择仍要求空闲，不放开任意活动会话 SQL 更新。Provider 连接、能力与精确模型上下文探测使用独立 ticket；配置变更统一撤销旧 ticket，连接结果不能覆盖独立的新能力证据。

- 2026-09-29：所有者要求自配置 Provider 支持协议选择，协议与厂商品牌解耦。

- **2026-09-29**：所有者明确上述三级来源入口、可选 Key、配置字段顺序、模型发现多选及订阅操作一致性要求。

- **2026-09-16**：接受会话级 Provider/model 选择、真实能力探测、认证与连接验证边界。
- **2026-09-25**：明确设备内本地模型是一等 `ModelProvider`，允许直接驱动完整 Agent loop；模型运行位置不再被用作工具调用/Agent 能力限制，能力由 probe/eval/设备资源决定。
- **2026-09-26**：将 Provider 分类收敛为 provisioning × transport × residence × auth 四个正交维度；产品 UI 仍可呈现 API/Self-hosted、Subscription、On-device 三组。明确 Ollama/SGLang/vLLM 始终属于 endpoint-based Network transport，loopback 不等于 `OnDeviceLocal`；managed subscription 也仍是 Network transport。

- **2026-09-28**：落实已授权 HXA-222 private-process/JNI 部署，记录单模型 CPU、有界 PFD 缓冲输出、资产恢复与 cancel/exit 合同；真实模型设备验收独立保留。
- **2026-09-28（资源收口）**：根据 API36 32K 被 LMK 终止、metadata 重置配置及输出截断的实测，采用可调有界 context、加载前内存检查、模板工具 grammar 与保留 usage 的输出上限错误；将运行时正确性与模型任务正确性分别验收。

- **2026-09-28（空间管理）**：补充下载残片显式确认清理、互斥与过期确认保护，保留单个待续传文件边界，不删除共享目录或已安装模型。

- **2026-09-28（发布残留）**：显式清理覆盖中断发布副本；确认绑定实例、发布 revision 与 metadata，发布中拒绝重入清理，已安装资产不纳入残留。

## Decision history — 2026-10-02：HTTP 只提示与渠道一致性（HXA-242）

所有者明确要求：自行配置的 API / 自建服务可使用 HTTP，风险告知不应成为额外授权或发送门槛。两渠道共用允许 HTTP 的 Android 网络配置；动态用户地址不能靠静态域名表枚举。移除 Provider 保存、发现、探测、聊天、Plan 与队列投递中的明文授权检查，以及旧确认框、绑定存储与查询 API；旧存储键不再读取，不因残留值阻塞请求。

配置表单与来源信息提示连接未加密，可能披露消息、附件及 API Key，建议 HTTPS；不增加确认弹窗，也不在会话输入区常驻重复提示。HTTP 风险与工具授权、真实发送目标、模型选择、资源容量和结果真实性正交，其他检查不因该变更自动取消。保留默认系统 CA 与主机名校验，模型传输不自动跨 HTTP/HTTPS 协议重定向，不将 HTTPS 失败改为 HTTP 重试。订阅来源、模型下载与工具网络权限未因此获得新授权。

HXA-242 当时的验收范围为主机测试、编译与实际 APK 静态配置核验；这条决定不冒充设备执行已通过。

## Decision history — 2026-10-15：移除会话常驻 HTTP 提醒

Owner 明确要求删除会话中重复出现的 HTTP 提醒。移除 Composer 的提示块及三套对应翻译，连接信息保留在 Provider 配置和来源页；HTTP 继续可直接使用，不新增确认、发送门槛或自动降级。本轮主机和最终 R8 两渠道 UI 的实际范围见[预览验收](../../evidence/development/v0.0.6-preview-acceptance-2026-10-15.md)。

## Decision history — 2026-09-30：探测归属与实际模型

历史审查修复保持现有配置契约：异步探测只能向开始时同一配置生命周期发布目录、窗口、能力与连接状态；修改/删除或更新探测会使旧结果失效。网络工作随调用方取消，已获准的短本地发布完成收尾。压缩与普通请求均按实际会话模型解析支持的推理强度，不能从默认模型能力推断另一模型支持 LOW。实现与验证边界见[审查收口](../../bug-fixes/2026-09-30-historical-correctness-audit.md)。

- 2026-09-30：所有者要求合并会话模型与推理入口；保持模型切换落库后再配置对应推理强度，不改变 Provider 权限和默认模型。
- 2026-09-30：真实 Antigravity 测试确认 16-token 探测返回空 `MAX_TOKENS`。基础生成测试预算调整为 2048，空额度结束独立分类，不扩大能力通过范围或自动追加请求。
- 2026-09-30：所有者要求所有订阅统一收敛账号与模型入口，移除默认模型概念，新会话继承当前精确模型、无绑定则为空。替代此前可空默认模型的设计；上下文上限仅呈现服务实际元数据，不把固定估算当成官方值。
- 2026-10-01：所有者要求移除模型管理及本地安装中的“用于当前会话”入口；模型管理只保存候选，实际选择统一在会话中完成。“模型与连接”提升为侧栏一级入口，排在 Work 上方；侧栏去掉 Recent 列表，保留当前会话与完整历史入口。

- 2026-10-01：Antigravity 私有回放先验证原始协议记录的完整性及账号、模型、调用身份绑定，再保留签名并使用 Harness 持久化的 canonical business args 回填。Workspace 相对路径绑定与展示字段剥离由 Harness 负责；适配器不得用原始模型参数相等检查拒绝合法规范化，也不通过回填授予执行权限。

- 2026-10-01（回放保留）：Antigravity 签名记录是 durable 会话依赖，不作为按条数淘汰的缓存。取消跨会话的 128 条清理；在未掌握所有会话、fork 和历史引用之前不得自动删除记录。单记录大小限制和原子发布保留；已被旧版本删除的签名无法凭空恢复。引用感知清理另行实现，不以自动删除有效历史换取空间。

### 2026-10-05 模型配置表单与显示名称

所有者要求统一基础字段样式与 API 地址命名，模型通过显式添加入口配置，支持可清空的展示别名，保持服务端标识与调用身份不变。

### 2026-10-05 自定义服务入口

所有者要求将 SGLang、vLLM、Ollama 与通用兼容入口合为“自定义服务”，优先展示，默认 Chat Completions、地址由用户填写、API Key 可选；接口协议仍可显式选择。不改变已保存来源的协议或地址，不包含 Ollama 原生协议适配。厂商模板保留预填便利。

### 2026-10-05 可编辑模型下拉框

所有者要求服务目录在模型输入框中下拉选择，不再作为表单下方的复选列表。手输与选择共用同一字段，输入筛选已有目录不发网络请求，网络获取保持显式触发。模型管理继续支持多项已添加模型，新建来源不再保留另一套隐式多选状态。

## Decision history — 2026-10-06：会话内按需检测思考强度

所有者要求思考强度与当前选中模型放在同一行，未检测时允许点击检测，不以灰色按钮混淆未知和不支持。选模提交前继续隐藏旧模型选项；模型身份变化销毁旧检测 UI，不把旧结果应用到新模型。检测只由用户点击触发，先刷新模型目录，优先采用该模型明确声明的 reasoningEfforts（空列表也属于明确声明）；缺少声明时复用现有精确模型能力检测及配置身份发布检查。检测中防止重复触发，失败或未确认时不提供新的强度选项，允许重试；不影响已有连接成功状态。

该入口可能调用真实模型并消耗额度；仅打开选模页不探测。它不是新的逐档语义效力验证器：通用能力探测观察到 ReasoningDelta，只证明推理输出；无服务端档位声明时仍使用现有 Provider 推理选项合同，不能将其宣称为所有档位逐一验证通过。正常会话请求仍通过 ProviderService.resolveReasoning 校验当前所选模型。

## Decision history — 2026-10-09：前导 system 编码兼容

所有者授权按实际模型瓶颈继续优化并参考竞品。同一 Qwen 配置最小对照确认单 system 完成、双 system PROTOCOL；采用上述 Chat 编码聚合，固定 OpenCode 来源与边界见 HXA-249。接受实现方向不等于完整模型旅程通过，不从一次请求成功推导成本/质量收益。

## Decision history — 2026-10-17：连接地址与数据驻留分开

Owner 要求不再强调数据不出设备。移除回环和 LAN 标签中的驻留/已授权断言，只说明首跳地址类型；转发器的下游目的地不能由本机地址推断。UI 不追加常驻警告，认证、网络与工具策略维持明确边界。实现与验证见[路径与连接说明](../../evidence/development/path-presentation-2026-10-17.md)。

## Decision history — 2026-10-18：内置动态目录与来源布局

合法成功的空目录与查询失败分开：空目录移除缓存候选但保留用户已选目标，临时失败保留上次目录。普通 API/订阅的空目录仍不能通过连接检查或触发额外生成；该区分不扩大推理探测范围。

Owner 将静态内置卡片/生成探测收敛为上述纯目录路径；目录结果、推理成败和精确能力分别表达。采用 [OpenCode 模型选择](https://opencode.ai/docs/models/)的统一选模入口思路与 [Material Compose Tabs](https://developer.android.com/develop/ui/compose/components/tabs)的同层导航，来源页面可横向滚动，聊天配置动作等宽单列，避免窄屏 2+1；不引入新的 UI 框架或模型回退。HXA-307 承接实现与验证。

## Decision history — 2026-10-18：显式保存与 SGLang 思考契约

Owner 要求选模后保留弹窗，模型与思考强度仅由“保存”共同生效；取消/返回不生效，并移除普通插件页的内部 revision。采用 [Material Dialog](https://developer.android.com/develop/ui/compose/components/dialog) 的确认/取消语义，复用现有发送有序准入、事务及草稿 owner，不新增并行设置事实。

Owner 允许按最新开源 SGLang 检查，部署不支持时由 Owner 升级。官方 Qwen 仓库/模板是客户端根据模型名选择的已知适配参考，Owner 未确认实际部署的模型仓库或模板。本次核实 [SGLang v0.5.21](https://github.com/sgl-project/sglang/releases/tag/v0.5.21)；其 [ModelCard](https://github.com/sgl-project/sglang/blob/v0.5.21/python/sglang/srt/entrypoints/openai/protocol.py) 无思考档位枚举，[Chat 实现](https://github.com/sgl-project/sglang/blob/v0.5.21/python/sglang/srt/entrypoints/openai/serving_chat.py) 将 `reasoning_effort` 传入模板。请求 schema 接受参数不能证明某模型模板生效。

[官方 Qwen3.8-27B 模板固定版本](https://huggingface.co/Qwen/Qwen3.8-27B/blob/1d4bf0f2ff6012fd82039f2fa52739d0dd7c60c0/chat_template.jinja) 接受 `low/medium/xhigh`，默认 `xhigh`，直接 `high` 无效。Helix 为精确内置 ID 提供默认/低/中/高，高映射 `xhigh`；默认省略参数，不能称为关闭思考。模板提示不等于严格 token 预算或效果保证；未知新模型不继承。模板 CPU 渲染、请求编码与真实网关推理分别验收，白名单未确认时不宣称部署成功。

竞品接口并不统一：[Codex App Server model/list](https://learn.chatgpt.com/docs/app-server#models) 返回受支持档位；[OpenRouter Models](https://openrouter.ai/docs/guides/best-practices/reasoning-tokens#discovering-per-model-reasoning-options) 可返回 `reasoning.supported_efforts/default_effort` 等元数据，[OpenCode variants](https://opencode.ai/docs/models/#variants) 采用 Provider/模型适配。Helix 采用精确可信声明优先、已核实固定契约补充的方式，不将 SGLang 通用 schema 或目录成功冒充能力检测，不在每次打开弹窗时推理探测。未来网关若提供模型档位声明，可接既有元数据机制；本次未扩展部署 API。

## Decision history — 2026-10-18：会话移除内置传输提醒

Owner 明确要求会话窗口不提示内置模型将消息、上下文等发送至服务器。移除空白会话 Composer 的专用说明及三份语言资源，数据处理范围继续在 README 中如实说明；不添加替代弹窗，不声明未知留存/训练政策。选模、实际发送目标、工具/敏感附件授权和失败处理契约保持。

## Decision history — 2026-10-21：内置模型账号登录

Owner 提供 AccountAuth.java 接口与测试账号，要求改为账号登录访问模型，并参考国内主流平台交互。采用 accounts.sunlingzhang.com 的 JSON 邮箱/密码登录、注册、旋转 refresh 与 logout，不创建 API Key；访问/刷新令牌使用现有 AndroidKeystoreSecretStore 原子加密记录，不保存密码或把令牌放进 Room、日志、UI saved state。账号服务超时30秒，刷新单飞；到期前30秒刷新，模型响应401仅在读取任何正文前允许一次刷新后重发，已开始的SSE/工具执行不重放。刷新结果不确定即清除本地会话，不自动重试消费过的刷新令牌。退出先阻断本机授权，再尝试远端撤销，迟到正文按原账号会话身份拒绝；目录按登录会话身份缓存，切换/退出不复用旧账号目录，既有 Session/Turn 模型目标不改写。

令牌只通过显式端点和TLS验证发送到 accounts/api/asr/tts.sunlingzhang.com，禁止重定向、未知域、明文、额外端口及认证头覆盖。用户自配 API/订阅凭据和工具授权体系保持独立。官方语音可显式使用同一账号会话，旧公开ID设置不升级为账号令牌发送许可；新设置有版本标记。未知 WebSocket 消息协议仍不实现。

参考实际查看的[阿里云账密入口](https://account.aliyun.com/login/login.htm)与[腾讯云邮箱登录](https://cloud.tencent.com/login)，采用清晰标题、突出主按钮、密码显隐和独立注册切换；保留 Helix 自有主题和图标，不复制第三方素材。手机表单支持邮箱键盘、下一步/完成、注册重复密码确认、提交期间禁用、退出确认及安全错误文案。服务未提供短信/第三方/找回密码契约或正式协议链接，不做无法使用的入口或虚构同意协议。具体实施与验证见[账号接入记录](../../development/account-login-integration.md)。

- **2026-10-21（HXA-307账号标识补充）**：Owner要求登录后的模型请求仍携带原ClientID，并废弃单独ClientID及内置Key直接调用。内置目录与生成统一发送账号Bearer和固定客户端标识；无登录不联网，失败不降级为公开标识或嵌入Key，不影响用户显式配置的其他Provider。

- **2026-10-21（移除旧入口）**：Owner进一步要求不兼容单独ClientID/内置Key直调。未登录不获取或复用内置目录、不允许内置模型选择与执行；已登录仍经账号Bearer加固定ClientID访问。未登录仅使用自行配置API、订阅或下载的本地模型。既有会话绑定保留，不成为免登录授权。

- **2026-10-21（双头官方账号服务）**：已认证语音OpenAPI确认ClientID与账号Bearer；固定公开标识统一由AccountSession注入到账号登录/刷新/退出和已授权官方目标，模型与语音数据请求额外携带Bearer。语音复用仍由显式设置启用，令牌不发到自配HTTP；不提供管理员Key、仅ClientID或自动降级入口。

## Decision history — 2026-10-21：账号入口与原生 UI 设计流程

Owner 认可先用 HTML 交互原型确定界面，再以现有 Compose 实现。第一组范围为抽屉、账号、模型选择和返回会话；HTML 是设计参考，不作为应用运行页面，不引入 H5 框架或 JavaScript 权限桥。后续页面逐组设计与验收，不以此授权重写全部 UI。

账号固定于抽屉顶部，设置固定于底部并通过现有有界底部面板呈现原有六类设置，权限模式独立保留。抽屉宽度为窗口的 88%、上限 360dp，改善账号与中文条目的空间。会话仍为主体；不增加底部导航或强制登录。未登录、已登录、需要重新登录、存储不可用分别呈现；无服务端已确认的展示资料时只显示“Helix 账号·已登录”，不使用内部身份或虚构头像、等级、额度。过期的 refresh 在恢复时失效；可刷新的 access 不显示已过期。模型连接故障不改变有效账号状态；需要重新登录的原因仅为当前进程提示，不作为持久授权事实。

就地登录成功关闭账号面板，返回原模型选择器；失败保留表单与错误，取消只关闭账号面板。搜索词、未提交选择和会话草稿由原 owner 保留；账号变化不自动保存模型或发送消息。无账号仍可用自配 API、当前渠道支持的订阅及已安装本地模型。实现与验证范围见[账号接入记录](../../development/account-login-integration.md)，[HTML 原型](../../design/helix-account-navigation.html)仅用合成状态，不连接服务或存储凭据。

- **2026-10-21（原型视觉还原）**：Owner指出实际安装界面与HTML参考差异。采用导航局部的14sp/12sp字体层次、16dp/24dp圆角、40dp头像、20dp线性图标和原型灰绿色表面，保留48dp最小触控与系统字体缩放；不改全应用主题、引入字体包或更换框架。M3 Expressive导航容器升级作为另行评估项，本次没有实施。验证和安装边界见同一账号接入记录。

- 2026-10-21：Owner 报告历史会话引用已删除来源却被提示未测试。发送、计划执行、重试与出站确认重新校验持久 Provider 是否存在；FK 清空来源但保留 model 的历史绑定显示“来源已删除”，不解释为普通未选模型。来源修改导致证据失效时持久标记“配置已更新”，与从未测试、认证错误、网络错误和其他测试失败分开；重新测试不要求更换原模型。显示名/选择偏好变化保持既有有效绑定，新选择菜单是否隐藏某模型不构成其不可用证据。当时内置模型仅凭新鲜成功的账号目录判定退目录，失败或过期目录不撤销历史绑定；2026-11-18 后改为保留完整目录缺席证据至后续正向条目恢复，具体变更见文末同日 Decision history。普通 API 目录仍为展示证据，不能把任意 HTTP 错误假定为模型不存在。会话页显示就地模型选择和来源设置入口，保留草稿，不自动切换 Provider/model。

## Decision history — 2026-10-30：模型目录按用途分类

Owner 要求不同厂商目录不得将嵌入模型混入对话候选。目录保留完整 ID 和服务声明用途（chat、embedding、rerank、image、audio、video、other）；用途与生成健康、视觉/工具/推理能力分开。标准 OpenAI 目录没有任务字段时保持 unknown，不按模型名、别名、端口或所属厂商猜测。明确非 chat 声明优先于既有选择与项目精确模型默认值；混合用途包含 chat 才可用于对话。

- 未声明用途的条目仍在模型管理可见；勾选即用户明确确认用于对话，不伪造服务能力。已有手动模型选择保留该含义；仅刷新目录不会替用户勾选未知模型。内置已核实模型可按项目精确契约作为初始候选，其余未知模型通过同一管理入口确认。确认、排序、显示名、隐藏不产生生成成功证据，也不改写在途/历史目标。
- 成功目录按精确 Provider/endpoint（内置另绑定账号身份）保存用途。字段缺失不能把先前明确的非 chat 降为可聊天；新的明确声明可替换旧任务，成功空目录清除目录条目。目录失败不发布半份分类，也不把全量 ID 当作 chat；保留的旧目录仍携带原分类。选择保存、发送准入和已绑定 Provider 每次推理入口重新读取用途，目录迟到刷新使明确非 chat 阻断后续调用。
- 复用现有 OpenAI Chat/Responses 和本地适配器，不新增 Gemini/Cohere/Embedding 业务。可识别明确 capabilities/tasks/type/sub_type、Gemini supportedGenerationMethods、Cohere endpoints 的任务声明；这不等于支持其原生生成协议。只有 SiliconFlow 官方精确 HTTPS 模型地址使用文档化 sub_type 分类查询（chat/embedding/reranker），其他兼容服务不接收该扩展参数；不完整/失败的分类查询整体失败，不回退全量可聊天。目录支持 has_more/last_id → after_id 的有界游标分页，其他分页协议明确报错，不能静默把第一页冒充完整目录。
- 目录查询不自动发送计费推理探测。用户显式连接/能力检测在已明确非 chat 时先停止；只对用户明确选择的未知用途模型执行原有检测。

依据：[OpenAI 模型列表](https://developers.openai.com/api/reference/resources/models/methods/list)、[Gemini 模型方法](https://ai.google.dev/api/models)、[SiliconFlow 目录过滤](https://api-docs.siliconflow.cn/docs/api/models-get)、[Cohere 模型 endpoints](https://docs.cohere.com/reference/list-models)。原生厂商分页/线上账号与设备验证不由主机单测替代。

## Decision history — 2026-10-30：内置目录直接启用

Owner 要求内置账号模型登录后直接选择，减少额外 API 管理操作。内置来源不受候选勾选缓存影响，也不提供 API 候选管理入口；当前完整目录使用 `/v1/models?output_modalities=all`，仅 `architecture.output_modalities` 含 `text` 的条目自动进入会话候选，含 `embeddings` 的条目保留为嵌入用途，多用途可并存。内置不依赖 capabilities 字符串数组、模型名称或精确 Qwen 默认；缺字段保持 unknown，不因旧选择/缓存自动启用。第三方仍适配其真实用途字段并保留未知模型的明确确认入口。成功刷新替换内置用途；目录失败只保留同契约、同账号的上次结果并提示重试，成功空目录不复活旧候选。不新增推理探测。

## Decision history — 2026-10-30：有界目录翻页与每模型端点

目录翻页最多 32 页、1024 个去重模型；重复游标、缺失游标、任一页失败或超限整体失败，不发布部分目录。分页只向原请求地址附加编码游标，不跟随返回 URL。每模型 endpoints 可声明相对 API 路径或完整 HTTP(S) URL，客户端仅取路径映射用途，不调用这些 URL；共用 base_url 不构成模型能力。内置服务采用下述已上线输出模态契约；其他服务的每模型路由声明可用于用途识别，无需从名称猜测。ID-only 未知模型仍保持 unknown，不通过计费探测猜测。

## Decision history — 2026-10-30：内置网关正式输出模态契约

按 Owner 已上线契约，完整发现增加 `output_modalities=all`，分页保留此查询；以内置每模型 `architecture.output_modalities` 数组成员作为唯一用途依据，覆盖旧 capabilities 或精确模型默认。`text` 映射对话，`embeddings` 映射嵌入；未知模型不能由旧选择绕过发送校验。缓存身份包含真实目录地址，不读取旧查询的缓存。认证仍绑定原账号调用身份、固定服务主机和路径，只允许完整目录查询及编码 after_id；请求体、账号刷新和 `/v1/chat/completions` 不变。本项目尚无远程嵌入生成/选择业务，仅保留目录分类，不自动调用 `/v1/embeddings`。

## Decision history — 2026-11-03：模型失败诊断与请求恢复

Owner 要求保留足够定位故障的日志，并将可恢复模型请求额外重试五次。沿已有 session → Turn → ModelCall → ToolCall 身份和审计表，在 `model.failure` 保存传输阶段、HTTP 状态、响应类型、接收计数、耗时、服务请求标识 hash、结构化协议原因、已接收文本/工具片段及实际重试决定。HTTP 错误仅读取有界前缀并提取已知错误类别，不保存原正文、URL、请求头或异常消息；不可用、截断和读取失败明确记账。会话导出纳入失败与实际重试事件，不默认上传到遥测服务。

取代此前内置服务“仅手动重试”的决定：内置与自定义网络推理复用同一空响应恢复入口，初次请求外最多重试五次，指数退避并采纳有界 Retry-After。认证、确定性请求/格式错误及已知配额耗尽不盲重试；缺失流终止可按暂时故障恢复。只有没有文本、reasoning 或工具片段的当前请求可透明重复；不重放此前工具、不回滚副作用、不切换协议/模型。运行时托管 Agent 不因日志改动获得整个执行重放能力，取消在等待期间仍有效。每个成功模型请求后恢复计数归零。会话终止提示标明模型请求阶段及实际重试次数，工具失败保持独立类型和调用身份。

TLS/证书或 HTTP 协议/连接配置错误，以及账号切换、未登录、账号状态不可用，不归为可重试的通用 IOException。账号层用类型化本地状态错误保留身份边界；DNS、连接重置和超时仍可按空请求规则恢复。既有 401 的一次认证刷新属于账号传输层，不计作五次模型层退避；因此不能声称所有底层 HTTP 交换最多六次。

上下文压缩仅保留“摘要无增益/摘要结构无效”的语义修正，不在统一网络重试耗尽后再叠加一轮暂时服务错误恢复。普通生成与摘要请求均只由同一个模型请求恢复入口计数，避免最多六次变为多层相乘。

## Decision history — 2026-11-05：恢复后模型选择使用原始绑定事实

Owner 报告覆盖安装后未登录时出现“来源已删除”，重新登录再选择模型又提示“模型或思考设置已变化”，并要求去除错误旁重复的模型入口。来源是否存在按持久配置判定，不将异步展示列表为空或来源暂不展示解释为已删除；未登录、真实删除、配置失效继续分别诊断，发送准入仍校验当前认证及来源身份。

会话投影单独提供原始 providerId/modelId/reasoning 编辑快照，包含来源已删除后保留的 modelId；保存比较该快照，不再用可显示模型反推原始配置。真实并发修改、会话切换、运行中和不支持的思考强度继续拒绝旧保存，不自动改选来源、不迁移格式或清理草稿。错误文本保留，重复的“选择模型／模型设置”按钮删除；恢复使用输入区或会话设置中的既有模型选择器。正常覆盖更新应保留 Android 私有数据和 Keystore 凭据；账号过期、撤销或存储失败仍依既有认证契约处理，不能由错误文案推断覆盖安装删除了真实登录信息。

## Decision history — 2026-11-05：未选模型的输入占位提示

Owner 要求把“请选择模型再发送”放在输入文字的位置，移除输入框底部重复提醒。空输入且未选模型时使用该占位文案；已有文本继续显示原草稿，已选模型恢复正常输入占位。模型选择仍走现有输入区模型入口，首次使用的欢迎页快捷入口保留，不增加新按钮或自动弹窗。移除重复底部入口及其回调；普通发送的选模前置校验、程序化拒绝原因、本地命令资格和具体权限／错误的持续可见性不变。

本次实现移除 Composer 的重复选模回调，调用方和原测试改走已有模型选择入口。最终源码通过完整双渠道 Debug 门禁及测试包构建；Helix_API_36／API36 保留数据更新后，18 项检查通过：占位与真实错误两项、输入交互五项、既有布局／状态十项、真实生产输入／选模取消一项。实际截图确认空输入显示占位、有文本不覆盖、底部没有重复提醒；未选模型发送拦截、草稿、附件状态、本地命令与持续错误仍保留。前一技能阶段的真实模型验证有独立收据，本轮未额外运行模型生成，未声称它是在此输入占位候选上重跑。已恢复原安全 profile、草稿模型与会话启动目标，专用合成会话清理，未清数据、改目录授权、使用真机、提交、推送或发布；本次不含 Release／R8 和全语言／OEM 视觉验收。

## Decision history — 2026-11-05：未选模型仅在发送时提醒

Owner 随后明确取消常驻选模提示。输入区始终使用普通占位，不显示“请选择模型再发送”或底部提醒。有可发送内容且其他提交条件满足时，未选模型也可点击发送；点击后仅用短暂提示提醒选择模型，不创建 Turn、不改变草稿或附件、不自动弹出模型选择或新增入口。模型选择继续走现有输入区入口，首次配置快捷入口保留。带任务的模式命令在缺少模型时保留完整输入且不先切换模式；纯本地命令仍可执行。程序化提交继续拒绝未选模型，其他实际错误、权限和恢复信息保留原有可见性。此决定替代上一次输入占位方案，既有历史验证不作为本次实现验收。

本次改动通过完整双渠道 Debug 门禁和 Developer 测试 APK 构建；Helix_API_36／API 36 保留数据覆盖安装后，19 项检查通过：输入占位／真实错误 2 项、交互 5 项、既有输入区状态 10 项、生产页面点击提醒与选模取消 1 项、真实提交服务拒绝未选模型且不消费草稿 1 项。截图确认普通占位和点击后的 Toast；缺少模型不创建 Turn 或用户消息，既有模型入口保留。原语言、草稿模型和启动目标已恢复／核对，专用页面测试会话清理；本轮未运行真实模型生成、真机、Release 或全语言视觉验收，未提交、推送或发布。

## Decision history — 2026-11-05：上下文窗口常驻会话

Owner 要求上下文窗口在会话页持续可见，未发送消息、空输入或尚无 usage 时也保留既有紧凑环形入口；移除输入选项中的重复入口，不新增说明行。没有测量数据时显示“?”并提供可访问的未知状态说明，不伪造 0% 或模型窗口；已有实际占比、压力颜色、估算标记和详情继续读取同一 usage。点击环形入口查看详情；不改变上下文计量、模型选择、请求预算或压缩逻辑。

本次实现通过完整双渠道 Debug 门禁和 Developer 测试 APK 构建；Helix_API_36／API 36 保留数据覆盖安装后，19 项检查通过：未知/实测用量与大字体 2 项、输入交互 5 项、既有输入区布局/状态 10 项、空输入及选项菜单生产页面 1 项、本地协议夹具驱动的普通会话及真实 Dispatcher 写入/产物回访 1 项。未知状态没有 0% 的进度语义；截图确认空会话“?”、实际输出后占比和选项菜单不含重复入口。仅对 Developer/API36 做本轮设备验证，没有运行真实远端模型、真机、Release 或全语言/OEM 视觉验收；未提交、推送或发布。

## Decision history — 2026-11-05：新会话零用量与紧凑菜单

Owner 指出新会话应显示 0%，不能把未发起请求与缺失遥测混为未知。无 Turn 且无历史消息的持久会话及新建草稿明确显示零用量；已有历史、失败/待定请求、目标变化或缺少统计仍沿原规则保留未知，不由空 usage 伪造零。未发送输入不加入已用窗口统计。上下文入口继续常驻，输入选项不新增重复入口。

添加菜单和会话管理复用的菜单行取消外层空隙，单行最小点击高度 48dp，使用 8dp 垂直内边距；说明内容按实际需要增高，保留大字体换行、滚动和至少 48dp 触控区域。添加菜单的“本会话能力”顺序为使用技能、选择插件、选择专家；移除该菜单重复的技能操作说明和未指定专家占位说明。分组位置不改变技能的一次调用或现有持久启用方式。插件选择按稳定宿主 ID 将 Browser、Mobile Use 置顶，其余维持原目录顺序，不改变选择、可用性、审批或权限。

本次最终整合源码通过双渠道 Debug 全门禁与测试 APK 构建。Helix_API_36／API36 Developer 保留数据覆盖安装后 27 项通过：上下文状态/大字体 2、持久统计边界 2、菜单行密度/大字体 2、添加入口 4、真实菜单与原生插件前两项排序 1、既有输入区 10、输入交互 5、普通回复及真实 Dispatcher 产物场景 1。新草稿/空持久会话为 0%，导入历史及已有请求无统计仍未知；四张生产页面截图核对零值、分组、置顶和会话管理布局。插件排序依据实际安装记录 ID，列表项 UI 状态按同一 ID 绑定。只读酷安诊断见现有 Mobile Use 研究主题。本轮没有真机、Release 或远端真实模型验收，未提交、推送或发布。

## Decision history — 2026-11-12：统一服务设置

Owner 要求继续合并服务编辑与模型管理。用户配置服务仅保留“服务设置”入口，内含“连接设置”和“模型”两个区域；切换区域保留未保存草稿，不触发网络或持久化。每区保存仅应用本区，成功反馈后保持设置打开，关闭则丢弃尚未保存的草稿。模型选择保持既有 revision 检查与逐模型测试边界，不把编辑连接或模型候选应用为当前会话切换。订阅及本地模型保留各自认证/下载入口，不展示用户 API Key 编辑。

## Decision history — 2026-11-12：思考强度独立发现

思考强度发现不再调用混合文本／工具／图片的付费能力探测。刷新目录在同一配置／账号代次内发布精确模型元数据；服务明确声明优先。仅对 HTTPS api.openai.com:443/v1 的 Responses / Chat Completions 和已逐项核实的精确模型 ID，补充官方模型文档的档位契约，不按前缀猜测、不用于兼容网关。OFF 是省略参数，NONE 是独立的 none 档位。

无声明为未知；空声明为不支持调节；目录认证／传输失败为检测失败。ReasoningDelta 只证明收到思考内容，不能推出 low/medium/high 整套档位；没有摘要也不能推出不支持。官方 [reasoning summaries](https://developers.openai.com/api/docs/guides/reasoning#reasoning-summaries) 明确摘要需 opt-in。固定契约来源为 [GPT-4.1](https://developers.openai.com/api/docs/models/gpt-4.1)、[GPT-5](https://developers.openai.com/api/docs/models/gpt-5)、[GPT-5.1](https://developers.openai.com/api/docs/models/gpt-5.1)、[GPT-5.2](https://developers.openai.com/api/docs/models/gpt-5.2)、[GPT-5.4](https://developers.openai.com/api/docs/models/gpt-5.4)、[GPT-6 Astra](https://developers.openai.com/api/docs/models/gpt-6-astra)，核实日期 2026-11-12。未覆盖的新模型保持未知。

## Decision history — 2026-11-13：API 单页编辑与统一保存

Owner 确认新建和编辑 API 均采用同一个可滚动页面，连接字段与模型列表同时存在，不再以“连接设置／模型”标签切换，也不提供分区保存。复用同一添加模型组件，支持连续加入多个模型和可选显示名；页尾仅一组“保存／取消”。保存统一提交连接和完整候选，成功关闭，失败保留所有草稿；取消、返回或外部关闭不持久化草稿。本决定替代 2026-11-12 的双区域独立保存语义。

目录发现始终读取当前连接草稿和临时凭据，不先保存来源、密钥或连接测试成功状态，不使用旧连接冒充当前目录。协议、地址、密钥或高级请求头与已保存连接不一致时，逐模型生成／能力检测及依赖旧连接的发现操作禁止执行，并给出先保存连接再测试的简短指引；模型候选、排序或显示名变化本身不阻止检测。新建来源需先保存后测试。迟到目录结果不能覆盖后来修改的连接草稿。

保留既有精确模型证据、配置生命周期与并发修订检查；统一保存不自动切换会话、发送消息或运行网络测试。订阅账号和设备内模型继续使用各自管理流程。设备测试必须经生产 ProviderManager 路径，分别证明当前草稿目录请求及旧连接测试阻断，并覆盖新建／编辑多模型保存、取消与失败保留草稿；测试使用合成夹具，不以编译或本段设计记录冒充设备通过。

逐模型上下文设置仍为高级独立弹窗，不属于连接／模型候选草稿。由 API 服务设置打开时，明确显示“此处保存立即生效，不受服务设置取消影响。”；只有该弹窗内显式保存才写入上下文窗口、压缩阈值等设置。随后取消外层服务设置会丢弃连接和候选草稿，不撤销已显式保存的上下文设置。设备测试分别核对提示、上下文阈值持久化及外层候选取消，避免把独立保存误读为全页事务。

Owner 随后明确 API 服务卡操作顺序为“服务设置 → 连接测试 → 高级选项”；展开高级选项只显示“上下文窗口 → 能力检测”，收起即隐藏这两项，展开或收起不发起检测。手动视觉声明保留能力，但从服务卡移至统一编辑器的基础模型详情，不在其他模型详情冒充逐模型声明。该动作显示独立立即生效边界，由用户显式点击后保存；取消外层服务设置不撤销声明，也不保存尚未提交的模型候选。

## Decision history — 2026-11-13：目录连接验证与逐模型配置

Owner 要求自配 API 连接测试只请求模型目录，将上下文和能力检测归到已选模型，取消来源卡片的全局高级选项；订阅连接检查移到管理登录子页面，订阅与 API 模型配置和验证共用交互与逻辑。采用服务目录、模型生成与模型能力分层证据，不把初始基础模型作为整个来源的能力代表。目录不支持时提示可对具体模型运行生成测试，保留订阅认证和设备内模型原验证行为，不自动批量测试或切换目标。参考 [Open WebUI 目录验证](https://github.com/open-webui/open-webui/blob/main/backend/open_webui/routers/openai.py)、[LobeHub 明确测试模型](https://github.com/lobehub/lobehub/blob/canary/src/features/Settings/provider/features/ProviderConfig/Checker.tsx)与 [Cherry Studio 模型健康检查](https://github.com/CherryHQ/cherry-studio/blob/main/src/renderer/pages/settings/ProviderSettings/utils/healthCheck.ts)，只采用设计边界，不复制实现。

## Decision history — 2026-11-13：会话模型按服务分组

Owner 要求会话模型选择器以来源服务作为一级标题，标题下仅列该服务已勾选的模型，移除每个模型下重复的来源副标题。每组及模型项保持精确 Provider ID 与模型 ID 身份，不按服务显示名或模型名合并；搜索继续匹配服务名、模型 ID 和显示名，只展示匹配模型所在的非空组。来源级不可用原因放在组标题下，逐模型失败、思考强度、选择／保存／取消、未就绪配置入口及权限准入沿既有契约，不因分组改变。

## Decision history — 2026-11-15：官方服务域名与不可用反馈

Owner 指定账号改为 accounts.hilex.me、API 改为 api.hilex.me，并明确 LLM、ASR、TTS 尚未启动。沿用已接受的 `/auth/*`、HTTP `/v1/*` 和独立 WS 路径，不发明新协议、不保留旧域回退、不修改第三方配置。账号会话加入签发域绑定；新部署需要重新登录，不复用旧令牌。错误按实际网络、超时、鉴权、HTTP/协议或服务拒绝分类，不将客户端测试通过视为后端可用。开发期已安装内置元数据使用外部一次性转换，历史 Turn 快照保持原身份。

### Decision history — 2026-11-15：通用令牌与当前部署

Owner 后续明确旧新账号域令牌通用，撤销同日新增的签发域字段与匹配门槛；既有有效令牌可直接访问当前官方服务，刷新和退出只走当前 accounts 地址，不写迁移链或删除账号数据。请求目标白名单、TLS、禁重定向、刷新单飞、未知刷新结果不重放以及退出/切换账号后迟到响应拒绝继续保留。WS 地址明确为 `wss://api.hilex.me/ws/asr`、`wss://api.hilex.me/ws/tts`；通用令牌不等于可发送到任意主机。

### 2026-11-15 OpenAI-compatible 工具 wire 名称

真实 Chat 请求因 dotted canonical 工具名收到服务端 HTTP 422，属于协议编码缺陷而非地区限制。Chat 与 Responses 复用小型请求内映射，覆盖工具声明、历史回填与返回调用；合法原名、生成别名、历史-only 名共同避碰，回映射只接受当前工具声明。Chat 按调用索引重组名称分块，避免将合法短名前缀过早绑定为另一工具。保留各协议解析器及订阅适配器各自的入站约束，不改变 Registry、Dispatcher、持久化身份或授权路径。

### 2026-11-16：注册时统一命名，Provider 不再生成别名

取代上一节的临时 wire 别名方案。所有注册工具采用 `[A-Za-z0-9_-]{1,64}` 的可移植身份；内置工具统一小写 snake_case。OpenAI Chat/Responses、Anthropic、Codex 与 Antigravity 按同一注册名称发送声明和历史调用，不再分别附加 hash。Provider 仍按本次实际声明集合校验返回名称：历史工具名可以回填，但不能因此授权新调用。流式名称拼接、前缀歧义和未知名称拒绝保持不变。

MCP/A2A 的远端名称不由 Helix 改写。`RemoteToolNames` 在注册边界以来源种类、本地来源 ID 和远端原名的 JSON tuple 生成唯一稳定本地身份：`mcp_<source片段>_<tool片段>_<128-bit摘要>` 或 `a2a_<source片段>_<skill片段>_<128-bit摘要>`，总长不超过 62。片段仅用于辨识，来源/权限必须读取结构化 origin，不能解析名称。MCP 接受协议允许的 1–128 字符（包含点号）；A2A 保留完整 skill ID。执行器保留远端原名，实际调用仍发送原名。摘要区分截断、字符清洗、大小写及不同来源导致的可读片段重名；Registry 继续拒绝身份碰撞而不是静默覆盖。

不保留旧点号名称或旧 Provider alias 的兼容回退，也不凭名称放宽工具准入。第三方来源隔离是必要边界，不能将多个服务器的 `search` 合并为一个内置 `search`。

### 2026-11-16：账号通知

账号通知属于账号管理，不属于模型提供方。原生客户端只向 `accounts.hilex.me/account/notices`、`/unread-count`、`/read` 发送登录 access token；这些账号请求不发送模型 API Key、Cookie 或 X-Client-ID，推理服务仍保留其 X-Client-ID 契约。允许的查询仅为明确生成的 page/state，重定向仍禁用。

账号入口展示未读角标，账号面板打开通知列表，支持全部/未读、详情、刷新和分页。列表展示不标读，用户打开详情才提交已读；不提供后台系统推送，不申请系统通知权限。未读数以服务端结果为准；自动检查采用下述当前交接的每账号/安装每日调度，不再按分钟发起网络轮询。关闭应用不启动后台任务。正文仅内存保存，退出/切换账号同步清空并拒绝迟到结果，不写数据库或常规日志。

分页前重新读取第一页，首页或计数变化时重置到第一页，合并以ID去重。时间按Unix秒解码；重要通知保留明确标识，正文按纯文本显示，不执行HTML。标读404表示通知失效，清理当前详情并刷新有效列表；401复用一次正规刷新后要求登录，403保留服务端原因并提供账号管理入口以完成改密/权限处理，422显示请求错误。未知网络结果不自动重放写操作，用户可显式重试服务器幂等的已读请求。验证区分合成状态/UI用例与真实服务读取，不创建或撤回生产通告来凑测试数据。

本次验收：`scripts/check-all.sh --debug` 完整通过；新增通知传输/状态单测22项通过，模拟器通知交互与账号入口回归8项通过。`Helix_API_36` 已覆盖安装开发包，现有登录账号对有效列表、未读数和未读列表的真实读取通过（当前无有效通知、未读0），登录保留。生产已读写入未执行，其幂等、错误与恢复路径由合成传输/状态/UI测试覆盖；尚未以真实非空通告验收内容展示。

### 2026-11-16：完整用户页与本机资料

此节保留当时决定与验收；用户名本地存储已由2026-11-19服务器展示名决定替代，头像本机边界保留。

账号入口改为完整用户页，资料编辑与通知列表/详情也使用完整页面，返回时保留原会话和模型选择草稿。用户页集中提供本机头像/用户名、云端账号、通知、真实额度与退出登录；未登录仍可编辑本机资料和进入原登录流程。原型为 `docs/design/helix-user-profile.html`，不把原型示例余额当作真实接口结果。

头像和显示名是安装实例级本机资料，与云端账号身份、授权和计费完全分离，不上传，不随登录/退出/换账号改变；页面明确告知。用户名空白恢复默认名，最多40个Unicode码点。头像由系统文件选择器选取，不申请广泛媒体权限；有界读取、解码缩放并重编码为PNG后写入私有no-backup目录，不依赖临时URI权限，也不保留源图片元数据。编辑采用草稿，取消不落盘，保存以原子manifest为提交点，失败保留旧资料，替换后清理旧头像。卸载/清数据会移除本机资料；系统备份不会迁移它们。

用户页验收：完整 `scripts/check-all.sh --debug` 通过，本机资料存储单测7项通过；`Helix_API_36` 上头像导入/重读/失败保留、资料编辑保存/取消/默认/边界、账号入口/登录返回草稿以及通知回归共19项设备测试通过。开发包覆盖安装且校验安装APK与本地SHA-256一致，原登录保留；手动检查完整用户页、真实额度加载、编辑页和系统照片选择器返回。资料测试使用独立合成目录，不改用户真实头像/用户名；未涉及云端资料写入或真机测试。

用户页层级调整：主页只保留资料头与通知、额度、账号三个统一入口；额度和账号操作进入独立子页。资料头整行可点击，返回采用标准图标。额度优先展示用途、剩余、总额及重置时间，不将原始模型 ID、统计状态码或内部周期字段展示给用户。移除云端账号外链（含通知 403 分支），保留本机登录状态、退出确认及服务端错误提示。

用户页异步加载：额度页进入即显示用途卡片结构与加载状态，不等待云端响应才绘制内容，也不以0伪装未知余额。同一账号刷新保留上次成功值，失败提示和重试可见；账号变更及401/403清除旧额度。通知首次加载显示列表占位，同筛选刷新保留已有内容，切换筛选/账号仍清空旧列表；未完成首次读取不能显示“没有通知”。这些状态仅在内存中，不增加离线账号缓存。

用户页系统栏：全屏用户页及子页采用 edge-to-edge 窗口，页面背景覆盖状态栏和导航栏，只有内容应用安全区与键盘 inset，避免显示被遮罩的底层页面。系统栏图标随页面明暗背景切换；真实窗口截图回归同时验证浅色、深色背景与标题不侵入状态栏，不只验证 Compose 内容截图。


### 2026-11-16：当前云端客户端交接

以部署方的 `ai-gateway/docs/client-handoff.md` 及其协议细则为准，区分账号管理、模型目录、推理与语音，不将上游供应商故障当作用户登录失效。账号请求不使用模型 Key，也不附带推理专用 X-Client-ID。账号刷新保持单飞和令牌对原子更新；已经提交的文本、音频和写操作不因超时、断流或认证响应而自动重放。

通知自动检查按稳定账号身份与安装实例持久化调度，成功或失败的自动尝试均至少延后24小时；登录、回前台、网络恢复仅检查是否到期。人工刷新不受自动周期限制，成功列表更新检查时间，标读直接使用返回的未读数，不立即补查。只保留隔离的时间和角标摘要，通知正文仍不持久化。

2026-11-17 列表缓存按所有者后续授权扩展为跨进程复用：必要通知字段写入应用私有 noBackupFilesDir/notice-pages，ALL/UNREAD 各保存一份不超过2 MiB的首页，临时文件原子替换；账号 ID 与持久登录 identity 的哈希共同隔离，同账号重新登录也不沿用旧缓存。成功读取后五小时内，自动重开、切换已有缓存筛选或进程重启均可复用，加载中同筛选重入去重；手动刷新始终绕过窗口。墙钟与 elapsedRealtime 双时钟校验，过期、回拨或两者偏差超过60秒时保守重查，取较大年龄而不延长 TTL。通知本身 expiresAt 到期即剔除，失败不能重显已到期正文；失败或取消不创建成功缓存。登录切换、退出、标读和401/403清缓存，旧响应须通过票据校验才可落盘。第2页及以后不持久化，分页仍复核首页；24小时持久未读角标调度保持不变。此后续决策替代前述“正文不持久化”及“重启首次必请求”的旧范围。

公告正文保持纯文本语义，明确的 HTTP(S) 链接可通过系统浏览器打开或单独复制，也可复制全文；不自动打开链接、不执行正文HTML，不让不支持的协议成为可点击链接。合成测试使用替身浏览器与剪贴板，不将其解释为真实外部网站验收。

邮箱验证码是用户主动申请的六位字符串，保留前导零；注册与历史账号绑定是不同流程。历史账号绑定提醒不阻止模型服务，绑定只改变邮箱状态，不改变原始登录名。强制改密接受服务端布尔/数字标记；提供方认证、额度和地区故障不得退出本地账号。

当前 Hilex Luna 部署不等同于模型供应商的完整能力：仅文本与客户端 function 工具，输出默认4096、最大16384；输入限制为服务端UTF-8字节及协议余量估计上界250000，而非宣称模型只有该 token 窗口。Chat 包含当前工具或历史工具调用时使用 none，需推理与工具组合使用 Responses。云端合成仅为24kHz、16-bit、单声道原始PCM，HTTP分块可以跨样本边界；不将原始PCM伪装成WAV文件，不因200响应头就宣布完整成功。自建语音协议保持明确独立。

额度继续按服务端 remaining 展示，不重复扣除预留；ASR毫秒换算分钟，重置时间使用服务端时间。使用记录是有限保留的最近记录，不表示完整历史；目录发现不算推理计费。账号/语音内容和验证码不进入常规日志，诊断仅保留有界请求ID与非敏感协议事实。

本轮客户端验收：最终 `scripts/check-all.sh --debug` 完整通过，测试 APK 构建通过；Developer 单测 2142 项、Consumer 1941 项（各5项显式跳过），Provider API 171 项、OpenAI Chat 89 项均无失败。日常 Helix_API_36 保留数据覆盖安装且 APK SHA-256 与本地一致；14项注册/绑定/通知/账号返回流程合成设备测试通过，现有账号对 `/account/me`、注册配置、通知有效列表及三类额度的真实只读验收通过，登录保留。真实发信、注册、绑定及改密未执行，其状态/参数/错误和UI由合成测试覆盖。

真实推理验收仍有环境阻塞：模拟器访问 `api.hilex.me` 的云TTS在TLS握手阶段出现 SSLHandshakeException，人工复查仍在握手阶段出现 SocketException；Luna工具请求在 CONNECT 阶段失败，无HTTP状态、响应正文或请求ID，尚未进入两协议成功比较。TTS未完成，因此其串联ASR也未启动，不能宣称云语音回路通过。两个官方域名均经当前本机网络的198.18段fake-IP解析；账号域正常，Mac对API域的只读HEAD能完成TLS。该证据仅定位到模拟器/API域连接路径差异，不能断言服务端模型失败或证书本身无效；没有改变代理、绕过TLS或重复提交已知成功推理。后续需在API域模拟器网络恢复后重跑真实Luna Chat/Responses及PCM TTS/ASR回路。本轮未提交、推送或发版。

### 2026-11-17：Luna 图片输入按当前部署实证启用

所有者纠正 Luna 当前支持视觉。使用既有测试账号、正常 TLS 对线上服务执行受控合成像素请求：两张不同色块排列均识别正确，同提示无图对照返回无图；PNG、JPEG、WebP 经 Chat Completions 与 Responses 的六种组合均成功识别。该证据更新前一日文本限定的部署认知，不将旧服务端 checkout 或模型目录存在性当作当前线上能力证明。

客户端为精确 `gpt-6-luna` 启用视觉，不改变默认模型、账号授权或其他模型能力。Chat 接受 `image_url` 对象中的 data URL，Responses 接受 `input_image` 的字符串 data URL；仅放行实测的 PNG/JPEG/WebP base64 形式，不放开外链、文件或音频。既有图片绑定、内容哈希、格式与披露检查仍由生产图片源执行；本次不放宽输入字节及协议余量上限250000或输出上限16384，图片编码字节同样计入输入预算。此保守客户端上限不宣称是当前上游最大能力。

独立网关像素测试与应用图片工具闭环分开验收；前者成功不能替代完整客户端、Dispatcher、截图披露与模型实际消费的验证。不会保存账号令牌或请求头。


### 2026-11-17：区分工具参数输出截断与未知结束原因

Chat 明确返回 `length`、Responses 明确返回 `max_output_tokens` 且工具调用仍未完成时，使用固定诊断 `INCOMPLETE_TOOL_OUTPUT_LIMIT`，说明模型输出达到上限、该未完成调用未执行。仍保持不可自动重试的失败，不产生工具完成事件，不执行或自动重放残缺参数；`stop` 矛盾、未知结束原因和缺少终止事件继续按各自协议错误处理。旧审计中聚合的 `INVALID_FINISH_REASON` 不能倒推为输出限额。两协议解码器、诊断映射及界面文案回归通过；真实主屏测试另保留协议失败和任务文件位置歧义样本，不以合成回归替代真实闭环。

### 2026-11-17：邮箱找回与发码前人机验证

依据所有者指定的 ai-gateway 最新 `docs/client-handoff.md` 与 `docs/human-verification.md`，注册、绑定、找回的发送验证码接口必须携带用途匹配的 `captcha_token`。后者的新契约覆盖旧示例仅含 email 的描述。三个 action 分别为 registration_code、email_binding_code、password_reset_code；最终提交邮件验证码不携带 proof。客户端不尝试无验证降级、不自动重放邮件发送或密码重置。

验证只在专用 WebView 加载固定 `https://accounts.hilex.me/auth/captcha?action=…`。AndroidX WebMessage listener 在加载前安装，限可信 origin、主框架、当前固定 URL、type/action 和有界非空 token；不支持该能力则关闭并提示升级 WebView，不使用宽泛 JavaScript interface。主导航不能转到任意来源，Cloudflare 必要子资源独立限制；文件访问、权限请求和 TLS 错误不放行。proof 只在内存保存，五分钟有效、原子单次消费，任何发送结果后均不可复用。UI 将验证尝试与邮箱、用途及绑定账号 revision 绑定，取消、修改或账户切换后的旧回调不能发送或污染新表单反馈。

密码找回在独立原生表单使用匿名账号接口，不携带模型鉴权、Cookie、ClientID，也不触发 refresh。邮箱按 Locale.ROOT 归一化；六位 ASCII 邮件码保留前导零；新密码不 trim，确认仅本地比对。本次界面不提供可选的 API Key 批量停用项，固定发送 JSON 布尔 `revoke_api_keys=false`，不创建 Key。成功时与 login/refresh 共用账号互斥，清理匹配目标邮箱的本机认证并推进 revision，不退出其他账号、不自动登录。密码和邮件码只在表单内存中，使用密码键盘并关闭自动纠错，成功或离页清空。冷却按单调截止时间计算，HTTP 错误保留 error_code、request_id 和 Retry-After；未知结果提示手动正常登录或重新验证，不重放旧请求。

本次主机账号与安全 UI 聚焦测试、完整 Debug 门禁及 17 项合成设备回归均通过，设备安装字节与门禁制品一致。发送冷却和迟到结果按 action/账号身份隔离；WebView renderer 退出撤销 proof 并释放视图，合成回调测试不代替真实崩溃。设备受控 proof 夹具、完整客户端 Turnstile 与真实邮箱找回分别记账。网页真实注册/登录/邮箱验证的成功不等于原生 WebView 或密码重置端到端验收。凭据、proof、邮箱明文及完整请求体不写日志或证据。

### 2026-11-17：普通改密、部分目录与云文本额度

普通账户详情提供修改密码入口，与必须修改初始密码共用旧密码、新密码和确认字段。确认只在本地比对；密码不 trim，新密码仍限6–128字符并拒绝全空白，以免设置出登录校验不接受的密码。表单冻结账号 revision，切换身份清空输入；请求只能作用于原账号。已确认 `/account/password` 成功但原登录名重新认证失败时，单独提示“密码已修改，请重新登录”，只失效匹配 revision 的旧本机认证，不清除较新账号、不重放改密。此提示由稳定父级承载，不因子表单随认证清除而丢失。真实密码修改未验收，不以合成结果代替。

服务明确声明的部分模型目录不撤销用户已保存的模型选择；同账号目录缺席模型的既有 purpose 仅供历史绑定继续识别，不冒充当前目录可选项或新的授权。完整目录仍可淘汰已缺席条目，账号隔离保持；这不将分页传输失败当成合法 partial 成功。语义检索设置不会自动选首项、替换模型或启动索引。额度 scope 为 `cloud_text_tokens` 时显示“云文本”与实际数值，不以新文案推断额外收费规则；语义服务费用提示按当前选择区分官方额度与自定义服务。

## Decision history — 2026-11-29：分页异常保留上次成功目录

模型目录使用 `has_more` 时只接受 JSON 布尔值。值为 `true` 时必须取得有效的 `last_id` 才能读取下一页。任意页的分页标志类型错误使整次刷新失败，保留上次成功的目录、模型元数据与成功时间。这样单个畸形响应不会令已有会话误报模型下架。字段类型与游标用法见 [Models API](https://platform.claude.com/docs/en/api/models/list.md) 和 [Python SDK 分页实现](https://github.com/anthropics/anthropic-sdk-python/blob/v0.49.0/src/anthropic/pagination.py)。

## Decision history — 2026-11-18：目录刷新与历史模型下架

Owner 根据主流 Agent 调研要求优化模型目录生命周期。内置目录先展示缓存，登录/账号变化、进入绑定内置服务的会话、该会话回到前台及打开模型选择器均触发按有效期刷新；成功 5 分钟、失败/部分结果 1 分钟，手动刷新防连点 3 秒，单飞与 10 秒超时保持。模型列表和上下文窗口共享同一份带输出模态过滤的分页结果，未知窗口一分钟后可重查。普通自配 Provider 仍按显式发现/保存刷新，不后台遍历用户端点；其目录不是手工模型 ID 的撤销依据。

分别保存最近尝试时间、最近成功时间和完整目录成员证据。失败保留成功数据；部分目录只增加正向成员证据，不通过缺失撤销模型。完整目录确认缺失后，会话显示模型当前不可用并提供原位选择入口，事实不随缓存过期或请求失败失效；后续正向条目恢复可用性。账号切换不复用另一账号目录，迟到结果不得发布。列表存在不保证推理成功。

明确的 `model_not_found` 或参数指向 `model` 的权限拒绝仅触发一次受单飞/防连点约束的目录刷新；普通 404、超时、认证失败及 5xx 不视为下架。原错误照常交付，不自动替换模型或重放请求。Session 保留已选 Provider/model 与历史消息/工具事实；用户可在原会话显式保存另一个模型，对后续请求生效。运行中 Turn、队列接收时目标、失败重试与 UNKNOWN 恢复继续遵循原有执行身份和恢复边界，不因目录变化改写。

参考：[Cline 选择器打开时刷新](https://github.com/cline/cline/releases/tag/desktop-v0.0.28)、[OpenCode 模型选择](https://opencode.ai/docs/models/)、[Continue 模型发现](https://docs.continue.dev/guides/ollama-guide)。这些是设计输入，5 分钟与账号目录权威性是 Helix 的产品决定，不声称所有 Agent 采用相同策略。离线单元/模拟器回归与线上服务可用性分别验收。

### 2026-11-18：人机验证与发送邮件分步

按所有者决定，注册、邮箱绑定和找回密码统一为先点击人机验证，通过后再显式点击发送验证码。验证完成不自动发送邮件；这取代先点发送、验证回调立即发码的交互。验证状态仅保存在当前表单内存，关联邮箱、用途和账号 revision；更改上下文、离页、取消、过期后丢弃，发送开始即移出可用状态，任何发送结果均不可复用。显示验证通过不替代发送时的用途、有效期和一次性消费检查，也不替代服务器验证。

专用 WebView 使用完整可用窗口，不再在网页验证卡外重复添加原生标题、边距、限高与取消按钮；系统返回可退出，加载失败保留原生错误和取消。固定来源、导航、消息和 TLS 边界不变。当前账号服务网页仍显示“开始验证”入口；本次没有修改服务端网页或通过注入脚本模拟点击，不能称为直接打开挑战卡。Cloudflare 官方支持页面加载时渲染（[嵌入文档](https://developers.cloudflare.com/turnstile/get-started/client-side-rendering/)），省去网页按钮需要在服务页面正规接入中调整，保留服务端 Siteverify 校验。

### 2026-11-18：服务端自动启动后的客户端呈现

Owner 更新服务端后，公开页面已自动启动挑战，取代上一检查点的手动开始入口。按 Owner 提供的网页交互，客户端保留原生表单背景，以透明 WebView 显示唯一挑战卡；仅调整固定账号宿主页的呈现，不干预跨来源挑战。卡片按实际可视视口限高，规避 WebView 动态视口 CSS 被计算为零的裁切。网页取消增加受同源、主框架、固定 URL、用途及原子关闭保护的消息，直接回到原生表单；不接受关闭后的 proof。依赖受限消息及文档开始脚本能力，不支持时明确要求更新 WebView。加载失败保留取消和可操作错误；服务端仍负责真实挑战和最终验证。此轮不修改或部署服务器。

第三方验证组件有固定内部尺寸，系统两倍文字缩放实测会裁切其内部文字，因此仅该 WebView 保持网页文字比例100%，保留手势页面缩放；原生表单仍遵循系统字体。该边界以真实截图验证，不能仅凭宿主容器尺寸断言通过。

### 2026-11-18：单卡网页发布后的职责收敛

Owner 发布新版嵌入页后，实际公开 HTML 与脚本已确认没有外围 main 区域，并自行处理可视视口尺寸和 `captcha-cancelled` 回调。客户端删除网页呈现注入及文档开始脚本能力要求，不保留旧页面适配；网页负责加载、挑战与失败重试，客户端负责受限消息校验、原生窗口生命周期及加载/TLS/渲染器错误兜底。成功 proof 和取消沿用既有同源、主框架、固定 URL、用途、一次关闭和迟到结果保护；不新增授权或发码行为。

## Decision history — 2026-11-19：邮箱登录与服务器展示名

Owner 要求跟随账号服务邮箱身份迁移，并明确用户名从本地编辑改为服务器同步、注册选填。采用服务端 migration 文档和当前 store 实现：删除 username 登录/解析和本地昵称存储，不保留旧协议回退；默认值由服务端决定。显示名不能替代稳定账号 ID，改名不轮换会话、不清空通知归属；密码修改后的重新认证使用邮箱。头像仍为本机资料，未新增头像上传协议。历史本地资料验收只代表当时行为，新候选验证见 HXA-307。

## Decision history — 2026-11-19：账号资料合并与免密码改名

Owner 人工确认邮箱身份登录/注册/改名闭环后，要求注册成功短提示并返回登录、用户名与云端账号管理合并，并取消改名密码。等待 Owner 确认新服务发布后，只读核对迁移文档及 `changeDisplayName(uid, value)` 接口；客户端删除改名密码字段，不保留旧字段或回退。登录态、稳定 ID、24小时改名限制与初始密码必改仍由服务器约束，普通改密仍要求当前密码。账号资料统一使用既有页面/窗口，成功反馈为一次性 Toast，真实错误与未知结果不改为短暂提示。历史需密码的改名实现/验收保留其当时范围，由本决定替代。

## Decision history — 2026-11-23：请求体过大时的有限恢复

Chat 与 Responses 在 Luna 本地字节拒绝或服务端实际 HTTP 413 后，最多发送一次严格更小的同协议请求。仅在解码开始前恢复；服务端显式禁止重试、鉴权失败及已开始的流保持原有失败处理。缩减针对本次发送，可以省略工具观察图像并注明省略，缩短历史成功工具结果，保留交付事实、错误、当前调用批次的结果文本、用户输入和调用配对。最近批次之后已有新用户消息时，该批次按历史处理。模型、工具声明、账号和鉴权路径保持原绑定，恢复不会再次执行工具。无缩减空间时交付原诊断；缩减后仍被拒绝时交付该次拒绝的证据。

## Decision history — 2026-11-23：运行中会话固定模型选择

会话有未结束的 Turn 时，首次绑定、会话模型选择器和 `settings_apply` 均不得改写该会话的 Provider/model。会话写入和 Turn 准入在 Room 中各自原子检查原绑定。用户可在 Turn 结束后重新选择。工具可显式传入原 Provider/model，并在原有授权与队列检查下调整后续输入的模式和推理强度。共享 Provider 的编辑、删除继续沿用配置管理流程。

## Decision history — 2026-11-23：Turn 准入与绑定后的连接变更

首次创建 Turn 的推理客户端时，将运行记录中的传输身份、模型和配置绑定摘要与当前配置核对。摘要只使用来源身份、配置类型、凭据引用及规范化请求头，不读取密钥。准入后、绑定前发生漂移时阻止推理。已绑定且通过准入的自定义 API 仅变更端点时，可以继续使用原客户端、原协议和原模型；新端点仍需按正常流程测试后供新请求使用。凭据引用、请求头、协议、来源类型变更或配置被删除使后续发送以 CONFIGURATION 阶段的 INVALID_CONFIGURATION 终止；账号撤销和实际认证失败保留 AUTH。每次发送继续核对授权与模型用途，多个 Turn 之间不增加共享锁。

## Decision history — 2026-11-23：按当前来源核验托管账号

参考 [Codex ModelClient 的逐请求认证解析](https://github.com/openai/codex/blob/main/codex-rs/core/src/client.rs)，已绑定模型在发送前核验本次来源的账号身份，保留原端点和模型。订阅运行时只查询所选账号，账号管理界面保留全量刷新。状态暂不可读时，本次发送返回可恢复的 `ACCOUNT_STATE_UNAVAILABLE`；已确认登出、凭据无效或账号身份变化继续阻止旧绑定。沿用现有模型重试预算和用户 Stop 语义。

## Decision history — 2026-11-23：Agent 打开原生服务设置

`provider_setup` 只请求原生页面，不直接保存、测试或登录。自定义 API 仅预填显示名、协议、端点和模型；用户检查实际地址，在原生表单内私密填写密钥后显式保存，沿用手工新增的保存与验证路径。已有渠道支持的托管订阅按服务 ID 定位其账号对话框，由用户选择进入专属登录流程。未提供订阅的渠道不公布订阅选项。工具不接受密钥、登录令牌、授权头或带认证参数的 URL，不要求用户将凭证放入聊天。路由仅带不透明请求 ID，不携带配置或凭据。导航请求成功不证明页面已展示、保存、授权或连接可用。

### Decision history — 2026-11-25：Luna 原生搜索使用账号 Responses 路由

网关交接 `ai-gateway/docs/luna-allowance.md` 将内置网页搜索限定于 Luna 的 `/v1/responses`。当本次请求获准使用该能力时，即使思考强度为 `none` 也在发送前选择 Responses，保持同一账号、模型及思考选择。普通请求继续按已选思考强度路由。目录声明与用户设置、会话限制的关系见[工具契约](../tools/001-descriptor-contract.md)。

### Decision history — 2026-11-25：Luna 多图请求的大小与预留额度

按网关交接 `client-handoff.md` 与 `luna-allowance.md`，完整 JSON 的传输上限和推理预留额度分开计算。网关按文本 UTF-8 字节与协议余量估计文本输入，每张图片另预留 100,000 tokens；预估输入、请求的最大输出和已启用的网页搜索预留（128,000 tokens）合计不超过 1,050,000 tokens。旧的 250,000 字节部署口径不再适用。该变化仅针对内置 Luna；不扩展会话图片披露范围、允许的图片来源或 Android 解码内存上限。

## Decision history — 2026-12-07：聊天上下文用量明细

点击聊天输入区的占比圆圈，在当前会话查看窗口总量、已用量和分类明细。Claude Code 的 `/context` 用颜色和分类说明窗口的消耗，Owner 提供的界面以整个窗口为百分比分母。Helix 采用相同分母，按实际保存的请求预算列出历史、系统指令、工具定义和图片。窗口容量和来源均取自当前生效的配置。最近一次普通请求实测输入、该请求后的新增估算、压缩后的估算分别呈现。若仅知道已用量下限，则剩余容量显示上限，未确定的占用不绘制分段条。缓存命中属于实测输入的子集。分类估算与实测值可能有差异；缺失或损坏的分类数据保留未知状态。查看面板仅使用本地已有记录。[Claude Code 命令参考](https://code.claude.com/docs/en/commands#commands-across-a-typical-workflow)

## Decision history — 2026-12-09：按端点编码输出上限并保留本轮上下文

所有者选择按组装完成的输入发送，让网关报告实际限制。Chat 编码器对 OpenAI 官方端点及内置网关使用 `max_completion_tokens`，其余兼容端点沿用 `max_tokens`。Responses 使用 `max_output_tokens`。这三个字段都只在调用方指定输出上限时发送，Provider 保留原值。OpenAI 的 [Chat 类型声明](https://github.com/openai/openai-python/blob/main/src/openai/types/chat/completion_create_params.py)将两个 Chat 字段均列为可选，并标注 `max_tokens` 已弃用；[SGLang 0.5.21 Chat 声明](https://github.com/sgl-project/sglang/blob/v0.5.21/python/sglang/srt/entrypoints/openai/protocol.py)也声明了两个字段。端点能力与已选择的模型名称分开处理。

Luna 已有的 OFF 映射只在协议选择处执行一次。Provider 不再按部署的历史限额模拟网关转发、裁剪历史结果或图片，也不在 HTTP 413 后自动缩减内容重发。截图与其他工具图片共用同一归一化流程，根据源格式和通用视觉字节上限生成制品。图片来源、哈希、披露授权、账号及请求绑定仍在各自边界校验。应用保留实际 HTTP 状态、请求标识和经筛选的错误，重试由用户决定。

双渠道完整 Debug 门禁及 AndroidTest APK 构建通过。宿主回归覆盖 HTTPS 默认端口正规化后的字段选择、显式与省略预算、长历史与工具结果的保留，以及收到 HTTP 413 时只发送一次请求。API 36 模拟器上两个渠道均通过内置模型多轮工具回填和本地图片授权检查，Developer 另通过 8 项图片归一化检查。日用 `Helix_API_36` 已覆盖安装该 Developer 候选，设备 APK 摘要与验收候选一致。

官方网关的 Luna Chat 流结束检查与预算字段选择共用正规化端点标识。先前流结束检查遗漏 HTTPS 默认端口，导致该检查未启用。双渠道宿主测试从内置 Provider 入口验证：工具参数收齐后，完整流正常完成，单独缺少用量块或 `[DONE]` 均以协议错误结束，每次仅发送一个请求。

该修复通过完整 Debug 门禁和 API 36 双渠道模拟器验证。Standard 首次真实模型会话正常结束但未读取指定章节；同一候选、相同断言在干净安装后复测通过。Developer 通过真实模型工具回填及 8 项图片归一化检查。日用 `Helix_API_36` 覆盖安装后，设备端 Developer APK 摘要与双渠道验收所用候选一致。

## Decision history — 2026-12-09：本地模型加载只扫描实际交接的 FD

首次加载或切换模型时，主进程省去打开 FD 前的整文件扫描。下载发布和复用仍各自验证内容。服务校验失败在客户端返回 `MODEL_ASSET_INVALID`，加载期间取消仍需终止私有运行时并确认退出。

## Decision history — 2026-12-11：流阶段的纯文本重试资格

自配网络适配器识别流阶段的缺终态 EOF、读取超时，以及仅缺可选 usage 的合法终态。已见工具片段、原生搜索、已提交托管执行或无充分诊断的订阅调用不会因此获得重放资格。适配器提供资格，Agent Loop 统一计数和发送。五次额外尝试沿用既有产品决定。[竞品依据及协议差异](../../research/topics/agent-turn-stop-behavior-2026-12-10.md)
