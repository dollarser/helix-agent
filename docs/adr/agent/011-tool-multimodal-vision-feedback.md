# ADR-AGENT-011: 工具产出多模态视觉回流与生命周期管理

Status: accepted
Date: 2026-09-24
Accepted: 2026-09-29
HXA: HXA-225
Deciders: Project owner

## Context

Helix 在 HXA-060～063 中构建了完备的 12 个 `browser.*` 浏览器控制工具，并通过 HXA-055 与 [ADR-AGENT-003](003-attachments.md) 实现了用户消息维度的图片附件摄入（`AttachmentPurpose.REFERENCE`）。

本提案创建时的执行架构在“感知—思考—行动”（Observe-Think-Act）闭环中存在以下视觉断层；这段是历史问题描述，不替代 HXA-225 的当前实现与验证状态：
1. `browser_screenshot` 工具仅将截图以 PNG 文件形式写入工作区 `artifacts/`，并向模型返回纯文本路径引用（`scope:<id>:<path>`，受限于 `maxOutputBytes = 4096` 硬上限）；
2. 请求装配层 `ChatRequestAssembler` 存在严格的硬守卫（`require(userRows.size == userMessages.size)`），仅针对 `ModelRole.USER` 行加载并绑定 `images` 列表，工具消息（`ModelRole.TOOL`）没有多模态图像通路；
3. 这导致 Agent 在执行浏览器交互、UI 自动化测试、Canvas 渲染检查或排版验证时，无法“看见”页面真实渲染结果，成为视觉盲区。

2026-09-29 根据所有者接受与实施要求重新核验一手资料：Codex `view_image` 提供专门像素读取；Claude Code Read 可读取图片；OpenCode V2 的 read 有图片归一化与限制，而其直接附件按当前文档绕过该归一化。Helix 复用自己的附件预处理器属于本项目选择，不是照抄竞品两条入口的行为。这些支持“发现文件/产物 → 受控读取 → 真正视觉输入”的能力，不证明任意文件工具返回 Base64 就等于看图。

原提案将 Responses 与 Chat Completions 一概视为纯文本工具结果并不准确：当前 Responses 官方 SDK 的 `FunctionCallOutput.output` 类型接受文字或图片/文件项列表，Codex 的 view_image 也返回原生 InputImage；Anthropic 支持 `tool_result.content` 内图像；Chat Completions 使用独立 wire 投影。删除未经本次独立核验的具体社区工单、统一协议断言和“仅最新图片一定足够”的结论。

## Decision

1. **通用入口与共享管线**：增加 `view_image(path)`，支持已授权文件范围内的照片、图表、截图。相对路径沿用请求工作目录冻结与 FileToolArguments 规范化。文件读取执行审批按会话模式和工作区归属判定，路径须解析到允许访问的文件资源，任意 URL 不放行。`browser_screenshot` 复用相同本地准备过程；生成图表可随后调用 view_image。普通 read 仍是文本/字节读取，不伪装为视觉工具。
2. **工具 sidecar 与持久绑定**：可信 executor 的 Completed/BoundToolResult 携带类型化 `VisualArtifact`，不扫描任意 MCP JSON 寻找上传指令。消息历史仅保留 ID、哈希、尺寸、类型等事实，TOOL 消息与 `message_attachments` 的 `TOOL_OBSERVATION` 绑定同事务提交。复用 Artifact、内容存储与现有引用回收，不新增数据库表；原执行结果不被后续披露或模型文本改写。
3. **像素准备**：源流读取在大小门内完成，受 scope、取消与期限控制；归一化复用 ImageNormalizer（EXIF/方向/解码/像素/字节上限），串行限制大图解码峰值。快照写入宿主管理的独立产物，不修改源文件。沿用已验证 VisionLimits，不在本次凭经验强降到 1280px/500KiB，也不声称能识别任意小字。
4. **协议映射**：Responses 原生 `function_call_output` 图像数组；Anthropic 原生 tool_result 图像块；Chat Completions 在同一批全部 tool receipt 之后追加带原 tool/call 标记的只读视觉观察。后者只存在于请求编码，不成为新的持久 USER 消息、用户输入或权限。协议失败明确暴露，不暗中切协议。
5. **窗口与预算**：当前 Turn 内，普通文件 `view_image` 结果在后续请求中继续参与预算分配，便于比较分次打开的图片。其他工具图、原生截图和继承屏幕来源的图片沿用当前 Turn 最近两条含图结果及末尾完整工具批次的窗口。跨 Turn 或超出窗口的观察保留引用与本次省略原因。用户参考图不被工具窗口淘汰，但所有图片共用总请求字节与模型上下文预算。窗口大小是当前策略，不是证明两张永远足够；无图、超限或不支持不能宣称看过。 未展示原因用封闭的 `ToolImageOmission` 请求投影表示，canonical TOOL 文本和调用身份保持原样；编码及容量估算使用带提示的 modelText，压缩匹配仅忽略类型化视觉投影，不忽略任意正文变化。
6. **独立数据披露**：普通工具图像在请求投影和发送时须具备有效披露依据。符合下述 2026-12-09 决定的观察可由当前会话预设授权。需要单独确认时，对图像、hash、Provider endpoint/配置、实际模型、session/turn/message 建立现有 InteractionReceipt 的专用披露身份，用户明确允许才发送。回执不进入工具 Approval、不放大后续权限；同一短期有效绑定复用，不每轮重复询问；拒绝/超时/旧 pending 不自动重问或上传。

   后台Mobile Use等待普通图片披露时，原生浮窗显示“等待图片发送确认 · 查看会话”，导航到现有确认界面，不把它误显示为模型仍在生成。该提示来自宿主已发布的原session/turn/到期身份快照，显示路径不访问DAO；不产生工具Approval或任何自动许可。当前手机画面优先使用授权内的 `mobile_screen(view=image)`；重读文件的普通披露与同源截图授权复用边界见 2026-11-09 决定。
7. **发送前再验证**：ImageReference 携带逐请求来源而非依赖全局 session 指针。物化时读取确切消息关系，复核会话、活动 Turn、目标配置、视觉能力、该类图像所需的披露依据、长度、MIME 与同一份实际字节的 hash；取消/终态和被篡改图像禁止出网。拒绝/窗口淘汰可带显式无像素说明继续，完整性损坏则失败关闭，不偷偷当作已观察。
   对成功的 `mobile_screen(view=image)` 和 `mobile_capture_series`，采集时须遵守用户显式截图共享选择。只有可信工具结果已绑定原会话、原调用及活动原 Turn 的 TOOL 消息与附件，才可直接回填。请求投影和最终字节读取均不查询截图专用来源记录或重新核验原采集范围；两处仍受上述请求绑定与完整性约束。`view_image` 重读同一文件属于新调用，按其自身来源和披露规则处理。
8. **恢复、渠道与边界**：consumer/developer 共享本机能力；没有图片的请求不产生额外视觉工作。进程死亡终结旧 Turn，新 Turn 不继承工具图片披露，按需重新读取。内置本地 Runtime 本次仍不支持图片，不能通过手工勾选获得编码能力；MCP 自动图像接入、Mobile Use 截屏获取、视频/OCR服务不在本次范围。 现有订阅图像传输也必须使用相同的逐请求解析器；进入 Runtime 的是校验后的不可变字节快照，不传递本机授权对象，同内容可去重但相同引用的不同字节必须拒绝。

## Alternatives considered

- **在工具返回值中直接内联 Base64 文本**：直接打破 `maxOutputBytes = 4096` 限制，严重污染工具调用历史、日志与数据库，且模型将其视作纯文本字符而非视觉特征，坚决拒绝。
- **要求所有 Provider 同一种图片工具格式**：拒绝；独立适配协议，不承诺所有兼容端点支持相同扩展。
- **全历史图片常驻**：拒绝；有界窗口与全请求预算，旧引用可再次显式读取。
- **为了看图等待完整 Observation/Node/R2 平台**：拒绝；按当前稳定管线完成纵向能力，未来保留类型化引用接口。
- **无条件取消图片出网确认**：拒绝。会话预设覆盖的工具观察须满足下述来源和绑定条件；其他普通图像继续按既有披露流程处理。

## Consequences

- 从“产物文件存在”提升到“像素能够进入模型请求”；实际识别质量由模型与输入决定，代码接线不等于真实模型验收。
- 修改 model/tool result DTO、三个协议编码、工具准备、消息绑定、窗口、披露及字节解析；不新建 AgentLoop/权限系统或 schema 表。
- 共享归一化、窗口和控制规则有额外资源成本，按实际测试记录，不承诺 consumer 零开销。

## Verification

1. **单元测试**：
   - 装配器在多轮工具调用下仅物化最新截图、历史截图退化为纯文本引用的滑动窗口单测；
   - Responses、Chat Completions、Anthropic 三种编码器正确输出视觉消息体，保持完整工具配对；订阅 IPC 和本地纯文本路径不丢失无像素说明。
   - 覆盖源流变大/截短/同尺寸篡改/MIME 伪装/取消、上下文压缩匹配、拒绝/过期披露、目标变化和请求级绑定。
2. **集成与设备验证**：
   - 模拟器/真机端到端执行 `browser_screenshot`，断言模型后续回复能够针对页面具体视觉特征（如按钮颜色、文字排版）做出准确推断；
   - 验证滑动窗口在长交互场景下 Token 预算稳定、无内存泄漏。

## Reconsider when

- 业界对多模态工具交互形成完全统一的 API 标准协议；
- 端侧专用小型视觉模型能够在本地毫秒级输出高质量语义描述，从而免去将高分辨率图像回传云端大模型的开销。

## Decision history

- **2026-12-09**　`view_image` 收到 Linux guest 的 `/tmp` 或其子路径时，在参数准备阶段拒绝，并提示在生成图片的同一个 Job 内将图片写入 `/workspace`，随后从同一工作目录用相对路径读图。提示只描述目录，不回显文件名。Codex 的 `view_image` 在调用所属文件系统上下文中解析和读取图片。Helix 的 PRoot 为每个 Job 单独挂载 `/tmp`，只有 `/workspace` 映射到该 Job 绑定的工作目录，因此宿主不能用 guest 临时路径定位图片。[Codex handler（固定版本）](https://github.com/openai/codex/blob/6933743d6eeabb395edd053583b3a89968cecd5b/codex-rs/core/src/tools/handlers/view_image.rs#L153-L185) · [PRoot Job 挂载实现](../../../runtime/proot-app/src/main/kotlin/com/hilex/runtime/proot/app/ProotJobRunner.kt) · [媒体用法](../../../runtime/proot-app/src/main/assets/runtime/media/README.md)

- **2026-12-09**　允许当前 Turn 中串行打开的普通文件图片在同一请求中比较。每个结果独立校验原调用、来源和本次接收方。先预留用户图字节，再从新到旧分配剩余预算，按原调用顺序输出。屏幕来源延用较短窗口。Anthropic Computer Use 的采样循环把历次工具结果放入后续请求，是否裁剪旧图片由配置决定。Helix 把这一做法限于普通文件读图，沿用每消息四张、请求合计 15,200,000 个 Base64 字节及上下文准入限制。[示例循环（固定版本）](https://github.com/anthropics/anthropic-quickstarts/blob/4a4224bdf0e9cfb3332167b69c90457403813625/computer-use-demo/computer_use_demo/loop.py)

- **2026-12-09**　同一批首次回填多张图时，让模型在一次请求中比较预算内的画面。通过末尾连续工具结果与前一条助手消息逐项匹配调用 ID 定位整批，纯文本工具结果也参与匹配。下一步只延续当前 Turn 最近两条含图结果，除非该步另有新的完整批次。沿用用户图片优先、最新观察优先分配字节及原序输出。被省略的像素在原位置说明，本次提示不要求重开图片。窗口是 Helix 的本地选择，协议与竞品依据见[多个工具图片结果](#多个工具图片结果的请求投影依据2026-12-09)。

- **2026-11-23**　当前 Turn 最近两条工具观察共享用户图使用后的剩余预算。优先装入最新的可披露截图，按原调用顺序返回各条工具结果及省略原因。这样在连续两次截图只能容纳一张时，模型可以看到操作后的画面。参考 Anthropic 示例对旧工具截图的清理顺序。[Computer Use 示例](https://github.com/anthropics/anthropic-quickstarts/blob/main/computer-use-demo/computer_use_demo/loop.py)

- 2026-10-14：真实抖音旅程发现后台`view_image`等待图片披露600秒，下一model call尚未发网，而浮窗持续显示处理中。补充精确原Turn的只读提示及工具/Skill路由指导；不改变披露身份、有效期、取消、拒绝或出网门禁。详见[本轮证据](../../evidence/development/autonomous-app-and-stability-2026-10-14.md)。

- **2026-09-29**：所有者明确接受并授权完善需求与实现；从浏览器截图扩为通用 view_image＋共享工具观察，修正 Responses 原生输出假设，增加数据披露和逐请求绑定。实施与证据见 [HXA-225 主机完成记录](../../completion-records/HXA-225.md)；设备和真实识别仍需独立证据，不是接受即完成。
- **2026-09-24**：初始 proposed 提案；当时未形成正式任务规格。

## References

- [ADR-AGENT-003: 附件快照与请求物化](003-attachments.md)
- [ADR-AGENT-002: 模型请求上下文与步骤边界压缩](002-context-compaction.md)
- [ADR-AGENT-006: 模型结果投影、预算诊断与明确继续](006-model-data-budget-boundaries.md)
- [ADR-AGENT-005: 请求上下文清单与轻量记录](005-session-jsonl-export.md)
- [Codex 浏览器能力 vs Helix](../../research/modules/04-tools-browser-and-extensions.md)
- [Codex view_image](https://github.com/openai/codex/blob/main/codex-rs/core/src/tools/handlers/view_image.rs)
- [Claude Code Tools](https://code.claude.com/docs/en/tools-reference)
- [OpenCode attachments/read](https://opencode.ai/v2/docs/attachments)
- [Responses function calling 流程](https://developers.openai.com/api/docs/guides/function-calling)
- [Responses 官方 SDK 输出类型](https://github.com/openai/openai-python/blob/main/src/openai/types/responses/response_input_param.py)
- [Anthropic 工具结果内容](https://platform.claude.com/docs/en/agents-and-tools/tool-use/handle-tool-calls)

本次一手资料核验日期 2026-09-29；只借鉴契约，不复制竞争项目实现。

### Decision history — 2026-11-09：同会话截图内容的可信来源继承

图库任务中 `ui_screenshot` 后又调用 `view_image` 读取相同截图，原实现生成普通图片产物而丢失截图来源，按此前契约再次确认。另一次“模型等待”现象由监控只看 WAITING_MODEL、忽略 PENDING 图片披露回执造成；产品已有精确 session/turn/有效期的等待提示和确认入口，本次不新增 Turn 状态或重复 UI 提示。

在原 Conversation 手机屏幕共享授权下，可信原生截图发布器记录采集范围、会话及原始 PNG／归一化内容的 SHA-256 和媒体类型。`view_image` 仍先经过正常文件权限、请求目录、大小及取消检查，复制到私有暂存区后计算实际字节身份；只有同会话的可信内容记录匹配且原采集范围仍有效，才给新归一化产物登记当前 Turn、实际哈希及原范围来源。相同字节复制到不同文件名仍可复用，文件名、工具 JSON、普通 artifact 元数据或未登记的哈希均不授予共享权限。普通图片、改变的内容、跨会话或失效来源不自动继承，保留原独立披露流程，不偷偷贴上当前新授权。

新产物保持独立 TOOL 消息与 attachment 绑定，原调用和历史不改写。模型投影依据可信来源选择屏幕共享校验，同时保留原生截图缺失来源时的拒绝；本地模型也校验继承来源，网络请求仍绑定实际接收方。继承后发生撤权或范围变化，最终字节物化继续拒绝；没有新增 TTL、逐图授权或后台自动重试。内部版本保持 1。回归分别验证同字节复用、不同哈希／类型／会话、来源重建、撤权／替换／过期、普通图片待确认以及实际归一化、持久消息和最终像素读取。

### 2026-11-10：有界设备端多帧观察

`ui_screenshot` 保持同一 Dispatcher、原 session/Turn/call/scope 和共享图片发布通道，增加可选 count（默认 1，最多 4）和 intervalMillis（500–3000，默认 1000）。多帧采样在设备端串行执行，每次成功截图完成后等待指定间隔，不经过模型往返、不补赶错过的采样，也不触发播放、输入或重播。多帧执行截止时间取原调用与 15 秒中较早者；等待分片检查取消/截止，底层截图继续执行原有窗口、显示映射、授权、平台能力与回调资源保护。只沿用该次截图返回的 frame，不自动刷新目标或切换窗口/后端；任一截图拒绝、取消、映射或授权范围变化均丢弃整组未发布图像，不冒充完整序列。

返回单个带 Frame 序号的拼图，经原共享 vision 归一化、内容身份和 disclosure 通道发布。最多四块、每块长边不超过 1280 像素，逐张解码/绘制并释放，不保留全部原始 PNG；输出仍受既有图片字节预算。拼图不返回手机 screenBounds 或手势 frame，禁止将拼图坐标直接用于输入；动作需要新的单帧观测。缩放可能降低小字可读性，不能视为原视频或完整逐帧记录。

单帧与多帧均报告真实 UTC 请求起止、单调时钟偏移与耗时，明确 `timingBasis=capture_request_interval`。这些字段是截图调用的实际时间区间，包含获取/编码等耗时，不是媒体 PTS 或精确像素采集时刻，也不包含发布后模型请求时间。采样只能取得本次调用开始后的内容，无法恢复前一次模型往返中已经播完的视频；无音频采集。模型应先按用户目标和已观察到的控制选择暂停/定位/回看等明确动作，再采样或检查，不能从未看到的片段推断转录完成。

采用现有截图 API 而非引入常驻录屏/新执行引擎。Android 对截图请求频率有平台限制，参见 [官方 CTS 截图测试](https://android.googlesource.com/platform/cts/+/master/tests/accessibilityservice/src/android/accessibilityservice/cts/AccessibilityTakeScreenshotTest.java)；最小间隔不承诺 OEM 恒定帧率，平台失败如实返回。没有原子“点击播放并录制”工具，本轮也不隐式组合外部动作与采集；首次采样仍受模型在前一动作后的往返延迟影响。

### Decision history — 2026-11-27：原生截图直接结果的回填

所有者确认，成功采集后关闭 Mobile Use 或改变范围，影响下一次采集；活动原 Turn 仍可消费已绑定的直接结果。投影和读取均以原 TOOL 消息及附件绑定识别该结果。停止 Turn 后不得继续请求，缺失绑定或字节校验失败不得发送。2026-11-09 的来源登记、原范围有效性与撤权检查继续适用于 `view_image` 派生重读。

Anthropic 示例将 PNG 图像放入带原 `tool_use_id` 的工具结果，再请求模型。OpenAI 示例将图像放入对应 `call_id` 的 `function_call_output`，用 `previous_response_id` 继续请求并检查取消。两份示例在此步骤均未重查采集授权；Helix 使用持久消息绑定来识别活动原 Turn 的结果。[Anthropic Computer Use 示例](https://github.com/anthropics/anthropic-quickstarts/blob/main/computer-use-demo/computer_use_demo/loop.py) · [OpenAI CUA 示例（固定版本）](https://github.com/openai/openai-cua-sample-app/blob/6dd34b40acc1d002696ccd41aaf0a1f2f2be290c/python-app/app/responses_loop.py)

### 多个工具图片结果的请求投影依据（2026-12-09）

Codex 在构造请求时逐项用占位文本替换不可用图片，保留对应工具结果。Anthropic Computer Use 示例可跨多个工具结果删除较旧图片，其启用条件取决于提示缓存配置。两者均没有规定 Helix 每次只可呈现两张图片。判断模型能否检查某一帧，应核对本次请求中的像素或省略原因。验收分别统计实际工具调用与写入请求的图片；旧工具结果随请求历史再次出现时，工具可能只执行过一次。[Codex 图片不可用处理](https://github.com/openai/codex/blob/6933743d6eeabb395edd053583b3a89968cecd5b/codex-rs/core/src/context_manager/media_availability.rs#L106-L129) · [Anthropic 图片筛选](https://github.com/anthropics/anthropic-quickstarts/blob/4a4224bdf0e9cfb3332167b69c90457403813625/computer-use-demo/computer_use_demo/loop.py#L244-L291)

### Decision history — 2026-12-09 `view_image` 文件读取审批

所有者决定，工具已启用且平台允许读取时，完全访问会话直接执行 `view_image`，信任工作区会话直接读取当前工作区内的图片。相对路径先绑定到请求发出时的目录，再按实际文件身份核对工作区。信任工作区读取同一存储根下相邻目录的图片仍需逐次执行审批。此决定覆盖本地文件读取；像素进入哪次模型请求由本 ADR 的视觉回填契约决定。

对普通工具图像，完全访问预设可直接回填活动原 Turn 已绑定、验证成功的工具观察。信任工作区预设还须从原调用确定源文件位于当前工作区，例如 `view_image` 已绑定的读取路径，或 `documents_view` 快照的原文档路径。把浏览器截图或外部工具产物保存到工作区不能证明其来源。其他模式、已有披露回执以及原生或继承的屏幕共享授权沿用各自规则。逐请求接收方、消息、附件、内容身份与最终读取校验仍适用。

工具调用和回填由宿主记录的原调用 ID 关联。回填沿本次 TOOL 消息的附件绑定校验实际产物，即使同一路径后来被覆盖，也只消费本次读取产生的快照。另一次独立调用获得新的调用 ID，重新按当前会话权限判断。文件路径、内容哈希和模型即使全部相同，也不能据此复用上一次的逐次许可。向另一个服务上传属于新的工具操作，按该操作的接收方和效果裁决。

Codex 的 `view_image` handler 从当前 Turn 取得沙箱上下文，附加权限为 `None`，查询元数据和读取文件均传入同一上下文。Claude Code 的 Read 可读取图片，其权限文档明确工作目录和附加工作目录内的文件读取默认免确认。Helix 用会话文件规则和工作区身份实现相同的目录内读取体验。[Codex handler（固定版本）](https://github.com/openai/codex/blob/6933743d6eeabb395edd053583b3a89968cecd5b/codex-rs/core/src/tools/handlers/view_image.rs#L153-L185) · [Claude Code 权限](https://code.claude.com/docs/en/permissions#permission-system) · [Claude Code Read](https://code.claude.com/docs/en/tools-reference#read-tool-behavior)

### 2026-12-14 · 单张截图与连续采样的入口

`mobile_screen(view=image)` 采集单张截图；`mobile_capture_series(count, intervalMs)` 在同一次授权调用内采集连续画面，通过同一披露通道返回带序号的拼图和采集时间。拼图不提供手势映射。[会话授权决定](../permissions/001-session-authorization.md)
