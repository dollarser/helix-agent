# 账号接入历史验收（截至 2026-11-17）

真实主机请求只向确认的官方账号/API域发送测试账号；终端隐藏输入，凭据/令牌只在进程内存，结束时退出。报告仅记录HTTP状态及合成回答，不含账号、密码、token或服务原始响应。

主机fake测试覆盖未登录不出网、登录原子保存/不存密码、HTTPS/目标/认证头边界、并发单飞旋转、401仅重发一次、刷新不确定不重试、远端退出失败仍清除并拒绝迟到正文、保存失败不发布成功。原模型SSE/图片/工具分片/错误和目录socket回归已改为账号Bearer夹具，不调用真实账号。目录新增账号变更及迟到旧身份写入检查；语音设置覆盖旧公开标识不会变为登录许可。

mock模拟器表单测试只使用合成字符串，不向账号服务发送、也不持久化测试账号；验证空/非法邮箱、显式注册与确认、请求中禁用、密码显隐及空白表单截图。

## 账号初版实现与验证（真实Android验收之前）

账号适配器在创建时固定本进程账号版本，在授权锁内核对；即使旧适配器尚未发出第一次请求，之后登录/退出也不能使它借用新账号。访问令牌轮换保持原会话身份，登录/清除改变版本，正文同时校验版本与持久会话标识。存储清理失败会报告错误并阻断本进程后续授权，不把内存清空误报为持久清理成功；远端撤销失败不等于服务端凭据已经撤销。TTL采用正数和精确算术溢出校验，不假设服务未声明的最长年限。

最终主机命令：

```sh
./gradlew :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest detekt \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest \
  --offline --max-workers=1
./gradlew spotlessCheck :app:lintConsumerDebug :app:lintDeveloperDebug --offline --max-workers=1
./scripts/check-secrets.sh
./scripts/check-docs.sh
./scripts/verify-adr.sh
./scripts/check-i18n.sh
```

最终模拟器命令与真实账号隔离：

```sh
# ANDROID_HOME 使用本机SDK位置；output每次须为新目录。
python3 scripts/run-owned-emulator.py \
  --avd Helix_Validation_API36_20261012 --port 5576 \
  --apk app/build/outputs/apk/consumer/debug/app-consumer-debug.apk \
  --test-apk app/build/outputs/apk/androidTest/consumer/debug/app-consumer-debug-androidTest.apk \
  --classes com.helix.app.ui.AccountLoginFormDeviceTest \
  --runner com.helix.agent.test/com.helix.app.HelixAndroidJUnitRunner \
  --output build/account-final-consumer-20261021 --raw-results --gpu swiftshader --timeout 600
```

4项为：空/非法邮箱不能提交且合法邮箱后可提交；注册确认不一致不能提交且匹配后必须显式点击；提交期间禁用输入、密码显隐及模式切换且只提交一次；空白表单显隐控件与无账号截图。Next/Done和退出确认已实现，不把这4项冒充所有IME、验证码或全账号中心验收。

## 账号与客户端标识补充

Owner进一步明确：内置模型目录与生成请求必须同时携带账号Bearer和原固定ClientID。ClientID仅标识客户端，不能代替登录。标识由账号鉴权后的固定内置服务适配层注入，调用方不能覆盖；未登录不发网络请求，401仅按既有账号刷新策略重试，不尝试单独ClientID、内置Key或其他Provider。自配Provider能力保留，不能作为内置服务的自动兜底。本次不改变语音服务的独立显式账号配置，也未新增真实账号登录验证。

已移除无生产调用的旧 PublicClientWireClient 及其单标识协议测试，相关固定端点、禁止覆盖认证、重定向与无兜底边界由 AccountSessionTest、BuiltInAccountWireTest 和内置模型HTTP测试覆盖。内置服务连接固定为无自配Key alias，测试中的凭据查找器一旦被调用即失败。

## 仅账号访问内置模型

Owner明确删除单独ClientID和内置Key入口，不再兼容。生产内置服务仅保留账号Bearer加固定客户端标识；退出或未登录时目录为空、不请求目录、不能选择或执行内置模型，历史Session/Turn目标保留但不授予访问权。未登录用户可自行配置API、订阅或下载本地模型，现有各渠道平台约束保持。旧公开ID语音设置的3/4行格式不再解析，不复制地址或认证开关；必须通过当前设置重新配置。未删除用户既有文件或Keystore内容。Connector OAuth的Client ID属于第三方连接器协议，不是内置模型直调入口。

Owner明确授权除真机以外的剩余验收与本地提交，并允许长期测试账号写入不提交Git的合适文件。测试profile位于Git忽略的 `scripts/local/profiles/account-test.json`，权限0600；不在命令参数、源码、日志或截图写入其内容。应用仍不保存密码。维护脚本 `scripts/run-account-service-emulator.py` 验证profile未跟踪且被忽略，只通过一次性host-loopback桥交给自建模拟器，然后清除桥内存；依赖现有owned runner冻结APK、启用键盘与IME并关闭自建实例。

官方账号登录、刷新、退出与账号服务请求统一带固定ClientID；模型及显式账号语音额外带Bearer，不实现管理员Key入口、仅ClientID直调或失败回退。已认证ASR/TTS OpenAPI实际包含ClientID与AccountKey/Bearer安全定义；客户端只采用账号access_token。

当前公开与已认证语音文档均只给health/file-ASR/complete-WAV-TTS，没有WebSocket路径、消息或事件定义，仓库中也无可用部署契约；不能虚构生产协议。剩余最小输入为WS完整地址、鉴权头/握手、起始参数/采样率/音频帧编码、partial/final快照或增量语义、结束/flush/取消/错误与请求身份、TTS追加文本及PCM/容器格式、并发/复用限制。HTTP模式继续明确整段上传、分句请求、整段WAV返回后播放，不声称原生双流或持续ASR partial。

实际命令使用 `python3 scripts/run-account-service-emulator.py --profile scripts/local/profiles/account-test.json --channel consumer|developer --avd Helix_Validation_API36_20261012 --port 5576|5574 --output build/<新证据目录> --with-speech`；渠道/端口分别执行，原始命令日志仅含profile路径，不含凭据。维护runner从APK冻结后按项目HelixAndroidJUnitRunner执行受控setup与恢复、一次性凭据桥、显式官方语音profile与后续12项边界；不使用真机。

## 模型选择列表的账号通知修正

最终审查发现底层目录和请求权限虽已阻断，但ProviderRowUi快照未统一订阅账号变化，退出后UI候选可能短暂残留。AccountSession现发布不含令牌的账号身份StateFlow（读取/登录成功和清除后更新，刷新不换身份）；组合根沿用appScope订阅并刷新ProviderService行，覆盖设置页退出、过期清除和账号切换，不依赖选模页回调。真实账号测试新增等待可见模型行出现及退出后行模型清空的断言，不再把缓存store为空当作UI列表通过。该修正后的。

当前HTTP取消仅停止本机等待/输出并关闭连接，不证明服务端合成已经终止或占用立即释放；409和WS取消ACK仍需要服务端契约。既有Agent任务和工具权限不由停止朗读改变。

Owner 后续提供持续 WS 的完整协议。

## 原型到 Compose 的第一组界面（2026-10-21）

Owner 采纳 HTML 原型确定交互、Android 继续使用 Compose 的方案。本轮仅调整抽屉—账号—模型选择—返回会话。设计参考为 [HTML 原型片段](../../design/helix-account-navigation.html)，包含未登录、已登录、需重新登录，以及模拟等待、失败重试、取消返回和模型搜索词保留。它只使用合成展示状态，账号操作不联网；需要在支持片段的预览容器中渲染，不是生产 H5 页面或登录实现。生成的独立预览放在忽略的 `build/ui-proposals/`，不打入 APK。

`GroupedNavigation` 的 header slot 承载固定顶部账号；`DrawerSettingsNavigation` 通过现有 `ConversationSheet` 保留六个设置权威。中部内容滚动，底部设置/权限模式不跟随滚动。抽屉为窗口 88%、最大 360dp。账号入口复用 `AccountAccessEntry` 和既有邮箱密码表单；模型选择器以 accountEntry slot 复用同一交互。登录成功只关闭账号面板，原选择器继续存在，用户仍需明确选择并保存；取消与失败不替换草稿、不触发发送。退出确认及账号双头鉴权不变。

`AccountStatus` 仅供展示，不授予访问。恢复时清除 refresh 已到期的本地记录，access 到期但 refresh 有效时仍可正常刷新。刷新被拒绝或结果不确定时要求重新登录；存储不可用与一般模型网络失败分别处理。重新登录原因不新增持久字段：后续进程没有该原因时显示未登录，不伪称确定过期。未获取已确认的账号展示资料，登录后采用通用账号标题。

新增主机覆盖：恢复时 refresh 到期与 access 可刷新分别处理、刷新失败与普通模型网络故障区分、远端注销失败仍显示本地退出、存储不可读不冒充过期。新增 Compose fixtures 覆盖固定顶部/底部、四态入口，以及真实模型选择器中的合成登录成功/失败取消返回与草稿保留；后续设备执行遵循 [AGENTS](../../../AGENTS.md) 的模拟器预授权与真机单独授权范围。旧设置展开断言改为面板打开/选择关闭/全部分类可达，保留受支持入口覆盖。

## 抽屉视觉还原修正（2026-10-21）

Owner 在实际安装后指出与已选 HTML 原型的布局、字体、圆角、间距和图标差异。本轮将原来 Material 默认抽屉条目改为原生 `DrawerRow`：正文14sp/21sp行高、次级12sp/18sp，普通字重、零额外字距，行圆角24dp，新会话16dp，头像40dp，线性图标20dp，图标与文字间距14dp。账号区18dp水平/20dp垂直内边距，列表外边距12dp、行内16dp；保留至少48dp触控区和用户字体缩放。Android系统无衬线字形与桌面浏览器系统字体可能不同，不打包来源不明字体。

`DrawerVisualTheme` 只作用于导航表面，使用原型的浅/深灰绿色、明确的表面层级和文字颜色；Drawer容器显式指定surface，避免Material默认surfaceContainerLow继续显示淡紫色。导航主项和展开子项均有原生矢量图标，模型及设置有进入箭头，分组使用展开箭头。权限模式改成单行，仍保留Advanced风险确认和原权限语义。没有改变会话、账号鉴权、模型选择、Agent执行或用户文件。

此修正继续使用Compose和现有依赖。Owner另询问M3 Expressive的新导航容器；[官方建议](https://m3.material.io/components/navigation-drawer/overview)在采用Expressive后使用展开式Navigation Rail。候选方向为手机模态展开、宽窗口可折叠侧栏，避免挤占对话；本轮没有把该建议当成容器迁移已经获准或完成，字体/颜色/间距token可复用。

### 2026-10-25 账号服务错误分类

登录/注册/退出表单此前将所有异常压成同一提示；账号刷新非 401 的 HTTP 失败被转换成普通 IOException，下游可能误判为连接问题。现在表单根据封闭类别显示简洁提示：账号服务暂不可用、连接未建立、响应超时、登录/访问被拒、限流或请求未接受。复用既有 `mapHttpStatus`，不猜测网关内部原因；HTTP 530 不再提示用户检查自己的网络。UI 不展示状态码、技术异常、响应正文或诊断详情入口。

共享账号 HTTP 与语音授权适配保留安全状态码给原有错误映射，丢弃错误响应正文。刷新结果不确定时仍清除可能已轮换的凭据并要求新的显式登录，不重放刷新或模型生成；错误分类改善不改变身份、权限和取消边界。模拟不可用与恢复使用合成 Wire/内存账号，不停止真实服务。

### 当前契约整理与保数据复验（2026-11-15）

按 Owner 明确更正，账号令牌不再记录或校验签发域。原有有效令牌无需仅因切换域名而重新登录或改写存储；刷新与退出使用新的账号服务。新增合成存储测试覆盖有效凭据直接复用、过期 access 的刷新、账号身份保持与退出，不读取真实账号秘密。官方请求仍只允许当前受信目标，不因令牌通用而向任意地址发送；自定义 Provider 和语音地址保持独立。

当前内置服务默认模型为 `gpt-6-luna`，不再用目录已不返回的 Qwen 作为新会话默认。服务稳定 ID 不变，已有会话/草稿的显式模型选择不自动替换。当前客户端将关闭推理显式编码为 `none` 并使用 Chat Completions，有推理请求预先选用 Responses，不因失败跨协议重试。

### 2026-11-17 原生密码找回与人机验证接入

登录页新增独立“忘记密码”入口，匿名请求重置码及提交新密码，不依赖公开注册开关；成功返回普通登录，不自动登录。注册、绑定、找回发送邮件前统一获取一次性用途 proof，取消验证不发邮件；原生找回固定保留 API Key。验证码、密码和 proof 不持久保存，冷却与迟到结果隔离见[账号契约](../../adr/provider/001-models-and-connection.md#2026-11-17邮箱找回与发码前人机验证)。

## 2026-11-17 设置与通知收尾

普通与强制修改密码共用确认表单；验证码输入和发送操作在窄屏保持同排可达。公告正文支持真实链接与复制；通知列表按账号身份持久缓存五小时，筛选切换复用同一快照，手动刷新、标读失效、身份切换和退出清理分别处理。这不改变独立未读角标检查的周期，也不由列表请求数推断角标轮询次数。额度界面纳入云文本用量，现行单请求快照与解析限制见[账号额度和诊断](../../development/account-login-integration.md#账号额度和诊断2026-11-18)。

域名切换涉及 `https://api.hilex.me:443/v1`。注销验证分别检查客户端是否拦截旧请求，以及服务端是否拒绝旧 access 和 refresh token，仅记录状态和 TTL。
