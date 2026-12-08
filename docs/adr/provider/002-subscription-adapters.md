# ADR-PROVIDER-002: 订阅适配、任务路由与流式结果

Status: accepted
Date: 2026-09-16
HXA: HXA-114, HXA-115, HXA-116, HXA-117, HXA-119, HXA-142, HXA-143, HXA-144, HXA-190
Deciders: Project owner（当前有效决定；授权按需求合并重编，不新增功能接受范围）

## Context

订阅账户和流式模型请求需要独立模块所有权、明确路由与可恢复结果，但不应引入另一套工具审批或独立 APK 安装流程。

## Decision

- 订阅模型是 ModelProvider，不是 Dispatcher 下的普通工具执行目标。链路为 Provider → 订阅 client → 私有 Binder/PFD → developer 的 `:subscriptions` → 服务端。私有组件绑定和逐事务调用方身份校验遵循 [ADR-RUNTIME-001](../runtime/001-execution-domains.md)。
- 使用明确标注的第三方协议适配器，通过自身登录流程交换/刷新 OAuth；不导入浏览器 Cookie、其他 App/CLI 的凭据。正常主进程 API 仅接收公开目录与模型结果，token 留在订阅模块；共享 UID 不构成 token 隔离保证。
- consumer 不包含订阅实现，developer 包含完整模块。发行资格和第三方服务条款需要真实渠道证据，不能把技术可用当发布许可。
- 账号订阅的固定展示顺序为 **Codex、Claude、Google Antigravity、GitHub Copilot、Grok (X Premium)**，不依赖数据库顺序或本地化名称。API Key 型套餐不进入此清单，仍属于普通 API 来源。
- Google Antigravity 作为 developer-only 适配器，以 `dsh-plugin-subscriptions` 的固定 MIT 源码版本作为协议依据：独立 Google OAuth code + PKCE、仅本机 loopback 回调、令牌刷新、`loadCodeAssist` 项目发现、认证模型目录以及 Gemini-shaped SSE。经所有者明确接受，Developer 实验性个人接入默认使用已核对的上游公开 installed-app 参数，允许构建者成对覆盖或同时置空禁用；该例外不代表 Google 授权 Helix 使用其客户端身份；界面必须披露非官方、资格、条款和额度风险。不得导入其他程序的用户令牌、轮换未授权 client 或绕过资格校验。
- 登录没有项目时要求用户先在官方客户端完成开通，不自动选择付费 tier、调用 onboarding 或购买套餐。普通 token 刷新保留登录 revision；过期刷新不能覆盖较新登录或复活退出。
- Antigravity 请求的原始签名 parts 留在订阅 Runtime 私有存储，绑定模型、登录 revision、消息和调用身份；工具回填保留原始函数 ID。签名不可放入业务参数，缺失/错绑/损坏不能用跳过校验的魔法值替代。工具仅在明确 STOP 且必要重放证据保存后交付；截断、断流及错误终态不释放待定调用。
- 回放不是 LRU 缓存。可信宿主在请求封装中绑定会话归属（探测明确为短期），以保留历史的实际引用保护分支和旧修订。清理使用有界元数据页及精确内容指纹，不将完整 parts 交给主进程；活跃 Runtime 或未确认结果阻止删除。清理候选后新发布/改变的记录保留；未知归属且仍有会话时保守保留。会话删除与私有证据清理不是跨进程原子事务，分别返回实际结果并支持再次清理，不用数据库删除成功冒充文件已清除。
- Google 生成使用现有增量事件与磁盘 spool，不设新的累计回复大小或总生成时长限制。OAuth/目录短请求、单 SSE 帧、工具扇出和未来请求/重放证据仍有资源边界；证据不可重放时报告失败，不伪造成功。当前新生成不进行不确定 POST 重放或跨 origin 自动回退。
- Copilot 的 Hilex Pro（`developer`）个人侧载 Device Flow 使用已明确接受的固定 client ID `Iv1.b507a08c87ecfe98` 与 endpoint，标明第三方、非官方及服务中断风险，不宣称注册者授权 Helix。不得搜索或轮换未知身份；Device Flow/entitlement 失败时不保留无效登录凭据。商店/官方发行仍需自有身份及可核验服务商授权。协议适配不等于采用官方 Copilot SDK。
- 每个模型 Job 显式携带平台/账号/目标路由，不从 prompt 或模型名前缀猜平台。认证、endpoint 与模型绑定变更时重新校验，不把凭据发给新 origin。
- Runtime 冷绑定仅由用户发起的连接、登录、修复或真实请求触发。被动 Registry 刷新不启动 Runtime。请求期间遵守 Android FGS 生命周期；解绑、取消和系统超时释放资源，不自动重启。
- 增量读取按 Job ID、generation 和偏移绑定，用有界单批传输与完整性校验。预览不是终态；成功结果与已交付前缀一致，完整 journal 为结算事实。Binder 丢失按原 Job 对账，不重发生成请求；工具片段不能提前触发执行。
- 不额外用固定总响应时长或累计字节数截断订阅长回复；单批传输保持有界。显式取消、I/O 失败、协议终态、系统限制、实际磁盘/内存不足及完整性校验仍生效，不承诺无限资源。
- 连接与能力验证遵循同主题模型决策，真实账号/配额调用不进入默认 hermetic 门禁。

## Alternatives considered

官方 CLI/SDK 只有在 Android 执行、依赖和权限边界获得证据后才可替换适配器，不保留独立的过时候选 ADR。把凭据转交主进程或靠回调代替持久结果都不能解决对账问题。

## Consequences

同一主题使用一份有效契约，避免并行实现各自解释权限和生命周期。代价是实现、UI、数据与恢复需要一起验证；accepted 表示决定，不代表相关任务全部完成。

## Verification

本次为现行决策整理，不新增功能通过结论。实现范围与实际命令结果以[实施状态](../../development/status.md)、对应 HXA 及完成记录为准；修改本契约后须覆盖成功、失败、取消、边界和恢复，不能用文档门禁代替设备/功能验收。

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## Decision history

- 2026-10-05：所有者要求删除旧订阅专用 DNS 代码；缓存迁入共享原生解析器，订阅生命周期直接初始化宿主持久配置。全局设置使用 hosts 多行文本，取消逐项有效期；不删除订阅登录或模型调用。

- 2026-10-05：所有者进一步要求全局统一域名解析，并明确删除订阅快捷入口。订阅 HTTP 使用宿主全局解析配置；编辑入口仅在设置中，主进程与 `:subscriptions` 不使用各自缓存的 SharedPreferences 作为配置真相。保持原订阅 DNS 缓存上限、超时、取消、凭据及 TLS 行为；完整覆盖范围见权限 ADR 的本日决定。

- 2026-10-05：所有者要求恢复可见域名解析入口；各订阅账号页顶部统一进入 Runtime 私有域名解析配置，不要求先登录。映射供订阅组件的 OAuth HTTP、目录、连接测试和模型请求共用，保存后新建连接读取，过期/删除回退系统 DNS；不修改 URL、Host、TLS 验证或系统 hosts。外部浏览器和普通 API Provider 不受此配置影响；不预填可能过期的固定 IP。

- 2026-10-05：按所有者要求，将 Codex 目录兼容默认版本更新为 `0.160.0`，依据[官方 2026-10-01 CLI 更新记录](https://learn.chatgpt.com/docs/changelog)。保留显式保存的版本；未配置、配置无效或恢复默认时使用新值。仅更新目录/连接测试的兼容参数，不安装 CLI，不推断真实账号连接通过。订阅组件内的域名解析覆盖保持独立，不修改系统 hosts。

- 2026-10-01：HXA-237 保留账号/连接/具体模型各自验证事实，增加高亮测试及会话选模修复入口，不把登录或填写版本视为连接通过。Codex 目录兼容版本默认 0.159.3，用户可在 Runtime 自有账号页面填写有界版本或恢复默认；只作用于下一次目录/连接请求的 client_version，不改 endpoint/凭据、不安装 CLI、不静默自动更新。版本更新不声称全部模型能力或服务商授权。

- 2026-10-01：所有者授权依次完成剩余工作；[HXA-233](../../completion-records/HXA-233.md) 接受上述引用感知生命周期与清理边界。它是设计接受，不是实现或设备已通过。

- 2026-09-30：所有者授权参考 `V1ki/dsh-plugin-subscriptions` 增加 Antigravity、固定账号顺序并排除 consumer；后续明确 Key 型套餐仍归 API。实现与实际验证见[接入记录](../../evidence/development/subscription-antigravity-2026-09-30.md)。本决定不把真实账号、设备或发行授权记成通过。

## References

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## Decision history — 2026-09-30：Antigravity 构建配置

所有者授权移除内置 Google OAuth 客户端参数，不再复用上游应用身份。构建者须通过环境变量 `HELIX_ANTIGRAVITY_CLIENT_ID` 和 `HELIX_ANTIGRAVITY_CLIENT_SECRET` 同时提供自己获准使用的 installed-app 客户端参数；默认均为空，缺少配置时登录入口明确解释原因并禁用，其他 Provider 不受影响。不把这些参数当作移动端可保密的秘密，不使用 confidential-client 凭据；参数会进入构建产物，不记录到源码、日志、证据或版本历史。生成与刷新路径也校验配置，不通过隐藏按钮替代运行时边界。

## Decision history — 2026-09-30：公开客户端的有限恢复

所有者重新评估后接受 Developer 实验性接入恢复 `dsh-plugin-subscriptions` 已公开的固定客户端参数，保留成对环境变量覆盖，同时显式置空仍禁用登录。此决定替代上节默认空配置的要求，consumer 不打包订阅 Runtime。只对指定声明的两个精确值设置本地扫描例外，并针对 GitHub 对应命中申请误报放行；不关闭全局扫描，不编码或拆分参数规避识别。客户端参数不是用户令牌，也不构成上游注册人或 Google 对 Helix 的官方授权；不据此扩大商店或真实账号验收。PKCE、state、loopback 与私有进程边界保持有效。

### 2026-10-05 订阅交互精简

所有者要求订阅首页仅保留统一的非官方提醒、账号状态和当前下一步，服务错误仍显示。Codex 浏览器登录与 Device Code 登录分区，登录前后及验证码生成状态控制操作可见性；客户端版本设置默认收起。打开验证码验证页由用户点击触发，同时复制本次验证码，保留独立复制入口，不拼接未经确认的自动填码参数。真实登录与模型验证另行授权。

### Decision history — 2026-11-23 订阅调用绑定登录身份

宿主将当前 Turn 绑定的账号修订写入订阅调用及其持久化执行身份。CLI Runtime 在获取和刷新凭据时核验该修订，允许同一次登录内的令牌轮换。排队后若发生重新登录，原调用停止，避免以替换后的账号发送。账号状态按目标读取，凭据存储读取失败单独报告，其他账号仍可使用。

### Decision history — 2026-12-02 订阅模型管理的登录状态

订阅服务沿用会话选模的账号就绪条件展示模型。未登录时保留账号入口；已有选择的用户重新登录后可继续管理原选择。账号不可确认或凭据出错时展示对应状态。已打开的模型管理页在账号变化时关闭，避免把上一账号的编辑草稿带入下一账号。登录后仍独立展示连接验证状态。 订阅服务的初始配置值不作为模型管理候选。Codex 和 Antigravity 使用认证目录；未接入目录的适配器报告目录不受支持，用户可显式添加模型并验证。

验收：完整 Debug 门禁通过。API 36 Developer Debug 模拟器上的账号状态切换、重新登录保留原选择及五个订阅入口展示共两项设备回归通过；使用合成账号，无真实订阅调用。

### Decision history — 2026-12-02 订阅注册与选模分开

五个订阅源以未选模型状态注册。用户可直接登录并检查账号支持的模型目录。Codex 与 Antigravity 读取当前账号目录；其他适配器提示手动添加模型。目录变化保留用户保存的选择及历史会话绑定的模型 ID。账号页检查不会发送生成请求或标记某个模型已验证。模型页的显式测试和实际会话使用用户指定的模型，服务端退役该模型时向用户返回实际失败。

验收：`scripts/check-all.sh --debug` 与 `:app:assembleDeveloperDebugAndroidTest` 通过；Developer Debug 已覆盖安装到 `Helix_API_36`（API 36），从设备取回的 APK 与本次构建逐字节一致。订阅注册、模型管理、账号页与逐模型操作错误处理共 29 项设备回归通过，包含目录变空、无目录不生成、显式指定模型生成及账号切换。使用合成账号和目录，未验证真实订阅服务。

### Decision history — 2026-12-02 订阅账号目录来源

账号页在 Runtime 中使用当前订阅凭据读取目录。成功的空列表可通过 Binder 返回；账号或网络失败保留实际错误。服务声明的上下文长度作为目录元数据。只有用户显式测试某个模型或发起会话时才执行生成。

- Claude 通过订阅 OAuth profile 取得组织 UUID，再读取该组织的 `model_selector/cc`。依据为 Claude Code 2.1.331 发布包中的选择器请求，Magpie 的本地 CLI 缓存仅作行为对照。Helix 只使用本次登录的组织标识；服务拒绝目录请求时显示失败。[Claude Code 2.1.331 发布包](https://www.npmjs.com/package/@anthropic-ai/claude-code-linux-x64/v/2.1.331)
- GitHub Copilot 使用交换后的 Copilot token 读取 `/models`。筛选与现有流式 Chat Completions 适配器相容且账号策略允许的候选。当前无法核实账号套餐，带套餐限制的条目可能少列。目录请求及其令牌刷新使用 Helix 标识，服务拒绝时显示失败。[Magpie 账号目录](https://github.com/yetone/magpie/blob/c2140d96259cacd667ed45cd405fa4190930e261/internal/provider/account.go#L2026-L2084) · [VS Code Copilot Chat](https://github.com/microsoft/vscode-copilot-chat/blob/5863f5a7088958050792b5dccbe8b46c6e13eccc/src/platform/endpoint/node/modelMetadataFetcher.ts#L234-L262)
- Codex 按目录 priority 排序并处理 visibility。Antigravity 使用服务端分组排序、禁用状态和声明的上下文窗口，保留可用且未排名的模型 ID。[Codex 排序](https://github.com/openai/codex/blob/badc482b81637799e6e333d295c6fbfcb49e6407/codex-rs/models-manager/src/manager.rs#L284-L288) · [Antigravity 响应夹具](https://github.com/yetone/magpie/blob/c2140d96259cacd667ed45cd405fa4190930e261/internal/provider/testdata/antigravity-models-2026-10-20.json)
- Grok Build 对会话认证使用独立的 CLI 代理域名。Helix 当前 Grok 订阅适配器使用 `api.x.ai`，没有该代理的凭据传递契约；用户可以手填并测试模型。[Grok Build 认证分支](https://github.com/xai-org/grok-build/blob/2bdd1d6a6369de0e8c68132ea4539e9abd9e14a8/crates/codegen/xai-grok-shell/src/remote/model_source/oai.rs#L109-L168)

本轮验收通过 `scripts/check-all.sh --debug` 和 `:app:assembleDeveloperDebugAndroidTest`。Developer Debug 已覆盖安装到 `Helix_API_36`，已安装 APK 与成功构建逐字节一致。四个设备测试类共 30 项通过，包含五个来源的未登录 Binder 结果。设备回归发现并修复 Codex 未登录时尝试刷新缺失凭据、将认证状态误报为传输失败的问题。目录成功响应、过滤与拒绝路径使用离线夹具验证；本轮未使用真实订阅账号。

### Decision history — 2026-12-02 Grok 订阅路径

按所有者选择，Developer 的 Grok (X Premium) 使用本应用设备登录取得的订阅访问令牌。账号目录和文本生成固定使用 `https://cli-chat-proxy.grok.com/v1` 下的 `GET /models` 和 `POST /responses`。注册时同步持久化的受管端点。用户单独配置的 xAI API Key 来源有独立的身份和配置。

Grok Build 按凭据来源选择目录，订阅请求使用 Bearer 和 `X-XAI-Token-Auth` 声明令牌类型。Magpie 的 Grok 插件在同一代理使用 Responses，并用 `api_backend` 筛选目录。Helix 仅使用服务端模型 ID，使用自身 User-Agent；不读取 Grok Build 的本地凭据，不声明官方客户端版本，不转发邮箱。拒绝、空目录或模型退役均不会触发 API Key 路径或替代模型。[Grok Build 目录请求与路由](https://github.com/xai-org/grok-build/blob/2bdd1d6a6369de0e8c68132ea4539e9abd9e14a8/crates/codegen/xai-grok-shell/src/remote/model_source/oai.rs#L30-L90) · [Magpie Grok 插件](https://github.com/magpie-community/plugins/blob/df2e37ea8254aa01d8825fd5568f68baa8f38813/packages/grok/index.mjs#L1058-L1076)

验收通过 `scripts/check-all.sh --debug`、`:app:assembleDeveloperDebugAndroidTest` 和 20 项 Grok 离线用例。Developer Debug 覆盖安装到 `Helix_API_36`（API 36），取回的 APK 与本轮构建逐字节一致。31 项设备回归通过，含旧订阅地址更新、未登录目录 Binder 和 Grok Provider 离线会话。未使用真实 Grok 账号；订阅代理对 Helix 的在线准入仍待实测。

## Decision history — 2026-12-02：当前内部格式边界

Antigravity 的私有模型请求和签名回放记录均要求显式归属，使用已有会话散列或 ephemeral。无归属签名不用于回放、覆盖或维护删除；fork 仍可凭原绑定读取已保存签名。
