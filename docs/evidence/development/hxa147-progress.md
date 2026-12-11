# HXA-147 交互与界面进展

## 官方资料与取舍

见 [研究记录](hxa147-interaction-research.md)。官方资料支持的交互与 Helix 自身取舍分开记录，不移植竞品权限或执行语义。

## 首次使用与发送确认

三语言首次使用说明改为当前本机/模型服务/外部工具、凭据配置入口和用户授权行为；删除面向用户的 ADR/FR 编号、旧“Standard不提供永久允许”和“规则未来提供”描述。Consumer 说明准确指向当前安装包的入口差异。单次发送确认说明只陈述本次授权，不改动已有规则。原来两端对齐的正文改为默认起始对齐，避免中文与英文产生不自然的字距。

DisclosureDialog 的 text slot 现在仅有一个带间距的可滚动 Column，明细和单次确认说明顺序布局，确认/取消按钮保持独立。新 DisclosureReadableUiTest 使用八个长文件名，验证最后附件和说明可滚动读取，说明完整位于可见容器内且不与确认按钮重叠，再能返回 Provider 明细。

## 最新回复与阅读位置

ConversationTimeline 已接入真实聊天页：跟随时滚动到末尾锚点，用户上翻或无障碍滚动后保持阅读位置，提供“回到最新”按钮；切换会话重置跟随。

真实模型 Goal UI 验收加强为未裁剪边界检查：两次 Continue 后均断言最新短回复整体位于聊天视口，末尾锚点可见；测试不主动滚动聊天列表。

## 长目标与模型标识

新增 ExpandableSummary，Goal 标题默认三行、聊天模型/Provider 默认两行；超出时提供展开/收起，文本变化后重置折叠，短文本不显示无用入口。展开箭头与标题同行并提供三语言无障碍说明；聊天优先显示模型名称。同行图标节省纵向空间，使用本地简单矢量而不新增图标依赖。

## 窄屏与大字体模式入口

新增 ModeLayoutDeviceTest，在240dp容器、1.8倍字体下检查所有模式完整位于视口并具有至少48dp触摸高度。生产布局改为 FlowRow 内 FilterChip，当前模式使用 selected 语义和选中外观；运行期间全部禁用，点击已选模式不重新触发模式修改。测试继续检查选中状态、实际模式切换和运行期间禁用。

## 输入区布局

将输入框从附件/语音/发送的同一行提取为全宽编辑区，最多显示五行（更长输入由输入框滚动），下方保留附件/语音和发送/停止操作。辅助操作可换行，发送/停止占独立空间。回调、输入期间禁用和仅附件可发送的规则沿用原行为。新增 ConversationComposerDeviceTest 检查240dp/1.8倍字体的完整可见、编辑宽度、空输入/附件/文字发送、运行时禁用和停止回调。

## 执行状态反馈

原界面在没有流式文字时一律显示“等待模型响应”，工具执行/审批和取消时含义不准确。新增 TurnProgressLabel 按当前Turn状态显示准备、等待模型、接收响应、工具执行、结果保存、中断及停止状态；RUNNING_TOOL中当前Turn存在PENDING审批卡时提示等待审批。取消优先于仍存在的审批卡；完成/失败沿用原结果或错误区。已有流式文字保留并与状态纵向排列。状态文本带polite live-region语义，三语言资源一致，不改变执行/重试/授权。

## 失败重试入口

新增实际UI重试测试首先揭示失败Goal仍展示重试按钮的问题：断开模型流后Goal已进入FAILED，点击重试被现有Goal准入拒绝，没有第二个Turn。ADR-GOAL-001与当前GoalReducer语义未改变；不通过放宽终态重启让界面测试通过。

ChatService的retryTargetFor呈现查询现在对绑定Goal复用GoalSummaryQuery.canContinue（状态/预算/未决调用/open run），保持最新失败Turn选择规则，不回退重试更旧的Turn。普通聊天仍可显式重试；不可继续的Goal保留错误说明和“目标”管理入口。新增测试分开验证普通聊天重试产生恰好两个Turn（FAILED、COMPLETED）、失败Goal无重试按钮且不增Turn、实际Stop结算。

## 空会话与Goal主操作

空会话根据Provider是否绑定及当前Goal模式显示下一步提示，已有消息/工具/恢复行/Turn时不显示空态。Goal模式输入区原“发送”实际只打开目标管理面板，现明确标为“打开目标”，空输入也允许查看已有目标；普通聊天保留空输入禁止发送，运行时仍为Stop。没有改动目标创建、验收条件、Continue或授权语义。

实际UI测试增加空态文案与可见性断言，Goal空输入点击打开目标再关闭后Turn数仍为0，开始请求后空态消失。

## 实际页面语言与布局矩阵

新增显式布局参数与截图夹具，使用实际Chat/Goal空态、运行、Stop、失败和重试流程，保存六种状态图片，并断言Activity真实资源语言。

修正夹具改为实际设置页语言选择入口，等待Activity语言生效，退出恢复既有测试中文固定语言；默认runner不增加语言覆盖行为。补齐空会话截图调用。此处修正的是验收夹具，没有改动产品语言机制。

进一步新增AdaptiveConversationHeader：屏幕高度≤640dp或字体≥1.3时，主页面保留模式/模型摘要、返回和会话设置入口，完整模式/预算/Provider内容置于可滚动设置对话框。普通布局继续直接展示详情；执行、授权和模型配置行为不变。实际小屏测试增加打开设置、滚动查看预算和Provider、关闭后继续原流程。

## 工具执行卡片

工具名/状态改为FlowRow；参数默认三行、结果默认五行，并复用可展开全文组件。原请求/结果字符串未截断存储，审批卡完整字段和动作保持原样，不改动Dispatcher/权限。

## 大字体操作布局与空态滚动

输入区操作在 FlowRow 内按可用宽度换行。空会话从开头阅读，出现实际对话内容后恢复自动跟随。

## Provider 滚动与跨页面首轮

NavigationLayoutDeviceTest 通过实际设置、Provider 模板、文件、浏览器及会话入口检查导航，并在模板列表内滚动到目标控件。

## 文件控件与列表空间

新增AdaptiveFileControls：≤640dp高度或≥1.3倍字体时主页面保留当前来源/路径及文件选项入口，原来源、面包屑、排序、视图和动作在可滚动面板中显示；普通尺寸保留直接显示。排序/动作改用FlowRow，长面包屑可横向滚动。只改变呈现，原授权、数据与文件动作回调保持不变。

NavigationLayoutDeviceTest补充面板打开、来源/网格/导入/新建文件夹入口滚动可见、关闭并点击work目录。

## 浏览器清理入口

清理按钮由 Row 改为 FlowRow，测试检查三个按钮均完整位于视口内。

## Provider 说明本地化

Provider表单此前直接展示catalog英文notes，中文界面仍出现英文及provider doc 2.5内部引用。App展示层为OpenAI、通用OpenAI兼容、Ollama、SGLang、OpenRouter、vLLM和LM Studio七类已有说明接入三语言资源，清晰描述地址、协议选择、连接测试和原HTTP主机准入；catalog配置和授权规则未改，未知模板保留其原说明。新增实际Ollama说明完整文案断言。

## 长文本可访问性

新增SummaryAccessibilityDeviceTest，在240dp容器/2倍字体下分别构造中文与英文资源上下文，验证展开/收起的可访问名称和点击语义、实际48×48dp触摸区域、完整文本保留、语义滚动至全文末尾、返回收起后恢复原高度。

## 窄屏审批操作

新增ApprovalLayoutDeviceTest，240dp宽/2倍字体下分别使用中英文资源，检查长参数完整语义文本、滚动到批准/拒绝、视口边界与回调。生产审批动作Row改FlowRow，并增加至少48dp可见宽度断言；不改审批字段、状态、授权或回调含义。

## 复跑入口

- `./gradlew spotlessApply detekt :app:assembleConsumerDebug :app:assembleDeveloperDebug :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest --max-workers=1`
