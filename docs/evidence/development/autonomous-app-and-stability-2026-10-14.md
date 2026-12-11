# 自主 App 旅程与修后稳定性验收

日期：2026-10-14；范围：[HXA-282](../../completion-records/HXA-282.md)。Owner本轮明确授权自有API36、既有30008 Qwen、文件/浏览器/Mobile Use任务及最长两小时长稳。实际App为抖音官方下载、安装、观看和卸载，全部效果必须由Helix自主执行，可以提供上下文；不登录，必须登录才可观看时由Helix直接卸载。不会覆盖日常模拟器，不继承旧R5的结果。

### 本轮发现：截图帧参数恢复提示

冻结旧制品的抖音轨迹中，模型多次把page/chk等自造文字作为ui.screenshot.frame，返回NO_ACTIVE_SESSION；随后才发现ui.device并使用真实帧恢复。原始模型错误保留，不把所有下载等待都归因于该问题。局部修正仅在截图描述、参数说明、失败actionHint及内置Skill短指导中明确先发现/调用ui.device、原样复制opaque frame；不改变底层错误状态，不自动创建授权、重试、发布假图片或重放动作。ui.screenshot版本2→3，其他版本不动；沿用本页已有execute/observe参考设计，不引入框架或复制竞品代码。

新增回归覆盖无会话、旧帧、目标变化和范围拒绝时的原状态、无图片/引用、schema一致及没有暗中观察。

## Owner追加：动作回执语义优化

Owner在过滤诊断后要求优化“派发完成却返回success”的歧义。本阶段只改Mobile Use模型可见动作结果、输出schema、相关工具版本、描述和内置Skill；没有新的设备/模型授权，不启动模拟器、真机或Qwen，设备/真实模型均not requested。此前API36过滤复测证明的是原制品上的系统行为，不当作新工具契约的设备通过。

参考[OpenAI Computer use](https://developers.openai.com/api/docs/guides/tools-computer-use)和[Claude Computer use](https://platform.claude.com/docs/en/agents-and-tools/tool-use/computer-use-tool)的动作执行、返回观察、模型继续评估流程；Claude对普通动作的短确认也不等于用户任务完成。采纳这种职责分离，结合Android无法给普通无障碍回传目标View过滤原因的限制，Helix明确返回`status=DISPATCHED`、`effectStatus=UNVERIFIED`及必须观察的提示，不声称竞品使用同名字段。没有复制参考代码或引入执行引擎。

- 手势、节点动作、系统动作及启动共用同一回执schema。DISPATCHED仅确认当前输入/平台调用完成；schema拒绝SUCCEEDED、VERIFIED、缺失核验标记或不要求观察的假结果。受影响动作工具版本升级；device/apps/screenshot与snapshot/find/wait版本保持，历史结果不改写。
- 原生`AutomationActionStatus.SUCCEEDED`及外层ToolCall完成仍是执行事实，未改core、Room、预算、审批、物理租约或Loop。正常的UNVERIFIED不触发UNKNOWN/NEEDS_REVIEW；原ACTION_FAILED/ACTION_OUTCOME_UNKNOWN的review事实、执行前拒绝及取消/超时保持。
- SENSITIVE_UI明确为Helix自身的派发前拒绝，不冒充Android提供了过滤回执。缺少节点、页面未变化或截图中的按钮敏感都不能凭空生成`touchFiltered=true`等诊断。没有添加不可靠的自动结果判定、动作重试或跨后端重放。
- 修正click_match原“无需人工点击”的绝对承诺，说明安装授权不排除平台要求人工确认。Skill明确新回执含义、动作后直接业务核验及无可见进展时不猜测原因。图片披露、返回会话及scope边界保持。

回归保留原unsupported/uncertain两项测试，并增加正常回执、严格schema、全状态恢复事实、本地敏感拒绝四项；实际语义/手势executor测试增加新字段断言及派发前取消不得触达后端检查。旧设备用例只更新模型可见payload断言，实际点击计数、敏感拒绝、安装包状态及原生回调SUCCEEDED断言仍保持。完整主机及双渠道/SDK测试APK结果在本阶段结算；不把编译当设备验收。

## Owner追加：安装触摸过滤定点复测

Owner随后要求重新测试并查官方依据，判断坐标偏移还是触摸过滤，以及可用的输入接口。本次重新授权的范围是定点诊断，使用自有API36只读实例和自有小型`Helix Install Fixture`，不重新启动长稳、不调用真实模型、不操作抖音或账号。宿主对合成测试包的Shell点击是诊断对照，绝不计作Helix自主安装抖音。

### 官方机制与接口边界

[Android官方安全说明](https://developer.android.com/blog/posts/enhancing-android-security-stop-malware-from-snooping-on-your-app-data)明确：Android 16的敏感视图保护限制未声明为辅助功能工具的服务读取和交互；`setFilterTouchesWhenObscured(true)`也会使视图默认成为敏感视图。这与必须存在浮窗遮挡的过滤分支不同，不能把名称中的obscured理解为“隐藏浮窗后必然可点”。[AOSP View](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/java/android/view/View.java)的`onFilterTouchEventForSecurity`分别检查遮挡位，以及“来自无障碍服务、不是Accessibility Tool、目标敏感”的组合；[AOSP安装器](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/packages/PackageInstaller/src/com/android/packageinstaller/PackageInstallerActivity.java)对确认按钮启用该属性。不把参考分支冒充当前模拟器系统的精确构建源码。

- `dispatchGesture`的完成回调只说明手势序列完成，不说明目标View接受事件。截图、重复点按、长按或修改图片大小不能改变输入来源。
- 已明确授权的Shell/Root/Shizuku是不同权限与输入路径；当前Shell对照可判断此无障碍来源过滤，不代表所有OEM、安全窗口、锁屏或其他保护都可操作。现有Helix后端优先级与授权边界不变，不新增跨后端自动重放。
- `UiAutomation.injectInputEvent`是测试/特权执行环境的接口，不是普通App拿到无障碍权限后就能自由使用的公开全局注入能力。当前Helix已有Shizuku后端，本次不新增输入引擎。
- 普通App可用[PackageInstaller](https://developer.android.com/reference/android/content/pm/PackageInstaller)发起安装，但首次安装通常仍需系统用户确认；`setRequireUserAction(USER_ACTION_NOT_REQUIRED)`具有更新归属及权限等前提，不是通用静默安装开关。[官方参数约束](https://developer.android.com/reference/android/content/pm/PackageInstaller.SessionParams#setRequireUserAction(int))。
- [isAccessibilityTool的官方定义](https://developer.android.com/reference/android/accessibilityservice/AccessibilityServiceInfo#isAccessibilityTool())是用于帮助残障用户的服务。Helix的通用Agent定位保持，不为此将声明改为true，也不修改系统安全开关或安装器。

新`InstallerTouchFilterDeviceTest`使用生产`PermissionCenterDevicePort`与实际会话授权，先通过只读特权观察获取确认按钮的真实屏幕矩形，核对其敏感标记；无障碍树独立核对节点缺失。原截图尺寸、屏幕尺寸、旋转及同坐标均记录，先调用Helix无障碍手势再被动查包，确认页面与按钮矩形未变后才发出合成包的Shell对照。没有依赖模型坐标，也没有把特权观察树当作普通无障碍树。另以恢复包装复用原`AccessibilityTouchReviewDeviceTest`四模式及全部原断言，不复制或放宽其用例。

复现前置：显式Owner授权的自有API36实例，Developer及匹配测试APK；自建或核实最小无代码`com.helix.validation.installfixture`包，暂存到测试APK的`cache/install-fixture.apk`，只为该测试来源临时允许安装。两个诊断方法使用`helixInstallerTouchProbe=true`、`helixTouchReview=true`分别执行，方法间核对恢复；缺少前置不得借用日常设备或第三方安装包。暂存、Shell控制、独立observer及原始日志均属诊断夹具，不属于Helix自主业务结果。

## 验收设计

- 复用支持的`run-owned-emulator.py`、实际拼音夹具、连续Mobile Use资源夹具与原两小时报告器。冻结主/测试APK、记录所有者PID；只读AVD退出不保存快照。
- 固定两次文件汇总、Skill、浏览器、离屏查找、中文表单；文件检查原CSV未变及实际两行输出，浏览器检查实际DOM及单次点击，Mobile Use保留实际表单结果和后台返回验证。
- 抖音完整旅程使用单个明确原Turn，最多一次人工上下文提示；两次请求及失败均保存，不通过模型“完成”或仅Turn COMPLETED判定业务成功。模型自行选择、调用工具和操作系统UI；测试宿主不下载APK、不安装或卸载抖音、不操作其界面。
- 被动观察包状态、窗口、截图及media诊断，独立核对安装后卸载。包断言通过只证明安装/卸载顺序；观看或真实强制登录分支必须另核对实际证据，证据不足为pending/inconclusive。截图变化或前台停留本身不能证明视频播放。[Android MediaCodec](https://developer.android.com/reference/android/media/MediaCodec)提供编解码/渲染信息，但目标App未必向系统报告足够可读统计，不能把没有指标误判为没播放。
- 测试Provider明确来自`generic-openai`自定义入口，使Debug关联头可实际验收。录制器只增加本机元数据记录，原请求/响应字节转发；记录Turn/model-call、代理request ID，原SSE响应ID可从私有原帧独立核对。
- 临时AX共用`OwnedAccessibilityBackend`连接、失效重绑与恢复夹具；停止原执行后清理，恢复前后设置独立比对。没有改生产loop、默认预算、权限或资源阈值。

官方入口：[抖音移动下载页](https://m.douyin.com/app_download)。主机只核实页面，没有替Helix获取安装包。模拟器外部网络/厂商策略和模型效果单独归因，不将失败隐藏为通过。

### 测试发现的两项生产UI问题

1. 普通字体英文“Take over”在固定80dp宽、48dp高的控件内换行并被裁切。当前按实际本地化/字体/变换后的文字及原生padding计算宽度，保留状态与控制窗间距；按钮高度自适应、最小48dp，窄屏单行省略。审批、接管、查看会话和隐藏确认逻辑保持。[Android触控目标指导](https://developer.android.com/guide/topics/ui/accessibility/apps#large-controls)是尺寸依据；不引入桌面布局或复制竞品代码。新增真实原生窗口四种语言/字体组合及回调回归，待当前设备运行结算。
2. 新增精确session/turn/到期的非阻塞显示快照，浮窗提示查看会话完成图片确认；普通图片回执仍独立、不成为工具Approval。工具与Skill提示当前画面优先`ui.screenshot`，不通过`view_image`重读保存文件绕过披露。两项新JVM测试保留拒绝/取消/过期/跨身份保护；真实浮窗及离线图像管线补验待运行。

诊断后端采用[Shizuku 官方 13.6.0 发布源](https://github.com/RikkaApps/Shizuku/releases/tag/v13.6.0)，通过系统显式授权。

### 窗口结束后的主机硬化

Shizuku bootstrap原来在connect失败后直接close；close的InvocationTargetException会覆盖原connect异常，与“rethrow unchanged”注释不符。现释放后仍抛出同一个原异常，清理异常只作为suppressed附加；自抑制及取消保持。

归档夹具还修正了tool_results的外键查找：使用ToolCallEntity.id，而非上游callId；原轨迹的TOOL消息仍包含完整事实，原失败不改写。最终完整主机/两渠道及SDK测试APK、文档检查继续结算；没有新的模型、设备或账号操作。
