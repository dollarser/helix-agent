# 云端语音接入与增量回答朗读

保留现有 Agent/LLM、工具权限、离线语音及用户模型文件。当前 OpenAI 云语音使用 HTTP 文件识别/PCM 合成，自建语音保留 WebSocket 与一个回答一个连接的持续文本输入。本文较早日期的 HTTP/缺失 WS 记录保留其历史阶段，当前云模型契约见 2026-11-15 交接小节。持续语音不等于原生语音大模型或自动全双工轮次。

## 当前可操作入口

- 设置→语音服务：无显式配置且账号已登录时默认使用官方云模型 HTTP；显式离线保持离线。官方账号模式选择语音模型与 HTTP/自建 WS，不编辑独立 ASR/TTS 地址；地址由下述统一基址派生。自定义无鉴权 HTTP/HTTPS 保留独立地址，不推断聊天 provider 地址或 Key，不发送账号令牌。
- 麦克风入口：离线模式先检查本机模型，缺失时显示来源、体积与显式下载入口；下载成功后用户主动开始才申请麦克风，不自动录音。HTTP 模式先确认目标与上传范围，短录音结束后上传本次 WAV；长录音达到五分钟边界后分段上传，最终文字预览后由用户加入草稿。没有用假 partial 冒充流式转写。
- 正在生成的普通可见回答：用户点击朗读后接收该回答后续文本增量；停止仅停止声音，不取消 Agent。普通完整回答仍可点击朗读/停止。
- 云 HTTP TTS 按最多 2000 Unicode 码点分段，明确请求 `stream=true` PCM（24kHz、16-bit、单声道），边接收边播放；自定义旧 HTTP WAV 服务保留。WS 模式在同一个连接内持续追加可见文本，并行接收和播放 PCM；HTTP 分句不是持续 WS。
- `127.0.0.1` 在 Android 上指设备自身。Owner 的 Mac loopback 映射仅用于本轮主机联调，不会自动让手机可访问；客户端不创建 ADB 转发、防火墙规则或持久端口开放。

## 已核实的服务契约

### 当前统一网关（Owner 契约，2026-10-28）

2026-11-15 官方部署改用 hilex.me，沿用既有协议路径。

仅配置 `ACCOUNT_BASE_URL=https://accounts.hilex.me`、`INFERENCE_BASE_URL=https://api.hilex.me/v1`、`SPEECH_WS_BASE_URL=wss://api.hilex.me`，由 `OfficialServices` 统一派生官方端点。账号登录/注册/刷新/退出仍是 accounts 的 `/auth/*`。Owner 确认既有令牌通用，不按旧新签发域区分或仅因换域要求登录；请求目标仍受当前官方白名单与精确路径约束。此次直接切换，不保留旧语音域名、重定向或旧域回退；历史日期的记录不代表当前地址。

| 能力 | 当前端点与实现范围 |
| --- | --- |
| 模型目录 | `GET https://api.hilex.me/v1/models?output_modalities=all`；按用途分流，目录不等于模型能力验证 |
| LLM 对话 | 按所选模型/推理配置使用 `POST /v1/chat/completions` 或 `/v1/responses`；准确路由见 Provider ADR，不因失败跨协议重试 |
| 文件 ASR | `POST https://api.hilex.me/v1/audio/transcriptions`，multipart `model=gpt-transcribe` + 真实音频 `file` |
| 文件 TTS | `POST https://api.hilex.me/v1/audio/speech`，JSON `model=gpt-realtime-2.1-mini/input/voice/response_format`，显式 PCM |
| 实时 ASR | `wss://api.hilex.me/ws/asr` |
| 双流 TTS | `wss://api.hilex.me/ws/tts` |
| 公开健康检查 | `GET https://api.hilex.me/healthz`，无认证，根路径无 `/v1` |

契约另提供 `/v1/completions`、`/v1/embeddings` 和 `/v1/audio/transcriptions/vibevoice`；当前已通过知识库显式选择接入受限的官方 Embedding 调用，见 [Provider ADR](../adr/provider/001-models-and-connection.md)；专用文本补全与 VibeVoice 文件识别选择流程仍未提供，也不把目录可列出模型当作已经接通。第三方 provider 和自定义语音地址不改写。Bearer、ClientID、401 刷新与取消/迟到回调边界不变，后续设备、账号与服务联调按 [AGENTS](../../AGENTS.md) 的实际授权范围执行。该接入批次以进程内 Wire/Socket mock 校验实际调用，不把 mock 当真实服务 E2E。

`ExistingAccountSpeechDeviceTest` 使用显式 profile 和指定的 Advanced 模拟器。缺少 profile 时跳过，提供无效 profile 时失败。

以下为初版自建 HTTP 服务的历史协议（20 MiB/120 秒与 WAV），不是当前云模型限制。初版已读取 OpenAPI 与 `/docs`；后来 Owner 提供统一客户端接入文档，明确 WS 契约。当前云识别的五分钟/21 MiB 与 PCM 合成见 2026-11-15 小节。

- `POST /v1/audio/transcriptions`：multipart 字段 `file`，WAV/FLAC/OGG，最多 20 MiB/120 秒。响应包含 JSON `text` 字符串及 `language`、`sample_rate`、`audio_seconds`。客户端只取有界 `text`，缺失或类型错误必须失败。
- `POST /v1/audio/speech`：JSON `{"input":"文本"}`，文档限定 1–2000 字符，返回单声道 PCM16 WAV。客户端支持 8–48 kHz 的单声道 PCM16 RIFF/WAVE，校验格式、大小、采样率、时长及数据块，不支持的音频必须报错。
- 公开 ClientID 阶段已按 Owner 新账号要求替换；客户端提供官方 HTTPS 账号模式，不复用用户自配模型 Key。HTTP 是用户明确选择并提示风险的地址，不会将 HTTPS 自动降级。

`CloudSpeechConfig` 保留独立 endpoint、显式协议与超时；HTTP 使用明确协议标识 `http-file-wav-v1`，通过既有 `NormalizedEndpoint` 和 `OkHttpWireClient`。连接复用 Native DNS，禁重定向、自动连接重试与 HTTP follow-up 重放，响应、录音、文本、音频均有界。语音 HTTP 显式将写入与读取超时设为本次请求预算（默认 180 秒），整个交换仍受同一总时限和取消控制；不继承通用传输的 10 秒默认写入超时，也不因上传超时自动重发。multipart 需要请求体 Content-Type 与 header 一致，本轮修正 wire seam 并增加真实本地 socket 测试，原 JSON 默认行为保留。

## 增量文本提交与安全边界

`visibleReplyFrame` 只消费现有 `TurnUi.streamingText` 和同 Turn 的普通可见 assistant 最终消息。`ModelStreamState` 原有边界只把 `TextDelta` 追加到 answer；`ReasoningDelta` 不触发 textChanged，工具 JSON/结果及日志没有接入朗读输入。

`LiveReplySpeech` 必须显式 `start`，绑定 session/turn 的独立身份；后续 `update` 永远不会自行开启或重启朗读。累计快照以已提交原文前缀作游标，完整句子或最多约 64 字符的稳定段才提交，未完成尾部继续保留；重复快照不重播。数字中的英文句点、Unicode 代理对和未完成 Markdown 链接有针对性边界，链接按可见标签朗读，不读隐藏 URL。

最终消息可替换尚未提交的尾部，仅补剩余文本；最终消息操作绑定同一 Turn 的活动朗读，完成投影后仍可停止未播完的声音，不误触发整段重播。如果已经提交的前缀被改写，停止并清空旧声音，不重播互相矛盾的回答。终态先于最终消息投影时，最多等待 5 秒，不猜测 final；超时停止。工具等待、取消/失败/中断、会话或 Turn 切换均停止，未提交尾部丢弃；工具之后不自动再开，需要用户对新出现的回答明确点击。用户手动停止后，后续 token/final 同样不能重开声音。

文本队列虽然使用无阻塞投递，但单次累计原文总量由 20,000 字符限制，不能无限积累；音频队列仅一块。`ReadAloudService` 保留 epoch、物理合成 Mutex、焦点及输出 flush；换配置创建服务实例时共享同一物理 Mutex，避免取消尚未退出就重占播放容量。会话切换/离开前台清空旧输出并关闭连接，迟到文字/PCM 不回灌。停止声音不调用 Agent cancel。HTTP 取消只关闭本地待处理请求/读取，不能证明服务端合成计算已回滚；当前没有取消 ACK 契约。

`ContinuousTextSpeechEngine.generateStream(nextText, keepGoing, consume)` 是可替换的持续文本输入端口：生产适配器可在发送文本同时接收 PCM，`nextText` 直到输入结束才返回 null。现有本地/HTTP 引擎按段降级，未来实际 CosyVoice 双流适配可直接实现此端口，不被完整文本字符串接口锁死。真实适配器必须保证跨线程中断连接、解除读写阻塞、同步有序音频回调及幂等关闭；工厂只创建可中断端口，不阻塞握手。

## 录音取消与端侧资源

录音开关通过 `remember(screen.openSessionId)` 和 `key(screen.openSessionId)` 绑定会话，旧弹窗销毁会取消旧控制器、关闭网络端口并阻止旧 partial/final 发布。新会话录音创建独立控制器；同一控制器在旧 worker 未退出前拒绝再次 start，清理期间的立即重试不排队，退出后可重试。

本轮没有实施新的端侧权重可选化：`LocalModelService` 原本就是显式按需安装，初始化仅恢复已有资源登记；Melo 权重同样由用户点击下载。该历史阶段保留随包小型 ASR 和本地推理 JNI。2026-10-23 起 ASR 默认权重也改为用户主动按需安装，推理引擎保留；不删除已有模型或用户文件。

## 主机验证

首次端口测试 8 项覆盖：等待中断、partial/final 分离、final 失败不提升 partial、迟到 partial 拒绝、停止后 PCM 丢弃、音频副本/采样率变化、空/非法音频、安全配置。复核追加 3 项覆盖旧 final 与新录音隔离、跨会话旧音频隔离、上一 TTS 请求返回后回调隔离。

后续 `LiveReplySpeechTest` 覆盖增量在完成前提交、累计重复、最终尾部替换、已读前缀改写、停止黏性、会话/Turn 隔离、工具等待、取消/超限、等待最终投影、持续文本端口在输入完成前返回音频，以及链接/数字/Unicode 边界。`LiveReplyProjectionTest` 检查可见输入、排除工具/其他 Turn/进度消息及缺失 final。`HttpSpeechTest` 检查实际 multipart/WAV/JSON、错误和连接取消；另有显式环境配置才执行的真实服务用例，缺失 profile 记为 skip，提供错误输入必须失败。

主机检查命令：

```sh
./gradlew detekt spotlessCheck :provider:api:test :core:agent:test \
  :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest \
  :app:lintConsumerDebug :app:lintDeveloperDebug --offline --max-workers=1
bash scripts/check-i18n.sh
```

可重跑的真实主机 profile（仅 Mac 本机映射，非手机默认地址）：

```sh
HELIX_SPEECH_HOST_ASR_URL=http://127.0.0.1:18767/v1/audio/transcriptions \
HELIX_SPEECH_HOST_TTS_URL=http://127.0.0.1:18768/v1/audio/speech \
./gradlew :app:testConsumerDebugUnitTest \
  --tests com.hilex.app.voice.HttpSpeechTest.configuredHostServiceRoundTripUsesOnlyGeneratedSpeech \
  --offline --max-workers=1
```

真实探测使用生成的静音和固定中文句。固定句经 TTS、重采样与 ASR 后比较文字；保留合法汉字，分别核对原 WAV 与重采样输入。

## 仍需的最小联调信息

HTTP 与 WS 的地址、双头认证、ready、PCM、end、final/done、错误和取消均已有 Owner 提供的协议，不再索取这些已知信息。仍需服务端配合确认同样本识别差异、实际繁忙关闭码与排队配置。取消契约仅为关闭连接，不存在服务端推理已停止的 ACK；不能据此立即释放原生执行位。真机声学验收仍未授权。

## 初版文件与关键类型（历史路径）

原有未提交的 `docs/development/implementation-guide.md` 始终未纳入该初版编辑。下表保存当时路径；对话 UI 后来迁入 `feature/conversation`，当前定位以源码为准。

| 路径 | 关键内容 |
| --- | --- |
| `app/src/main/kotlin/com/hilex/app/voice/CloudSpeech.kt` | 配置、ASR/TTS 端口、可中断云端引擎 |
| `app/src/main/kotlin/com/hilex/app/voice/StreamingAsr.kt` | 网络上传目标、partial 能力与中断接口 |
| `app/src/main/kotlin/com/hilex/app/voice/VoiceCapture.kt` | 网络取消所有权、连接失败状态 |
| `app/src/main/kotlin/com/hilex/app/voice/ReadAloudService.kt` | 活动文本输入、音频输出、取消/容量 |
| `app/src/main/kotlin/com/hilex/app/voice/LiveReplySpeech.kt` | 可见回答帧、游标、持续文本端口 |
| `app/src/main/kotlin/com/hilex/app/voice/SpeechTextStream.kt` | 持续输入和逐段引擎的选择 |
| `app/src/main/kotlin/com/hilex/app/voice/HttpSpeech.kt` | 真实文件 ASR、WAV TTS、HTTP 生命周期 |
| `app/src/main/kotlin/com/hilex/app/voice/SpeechWav.kt` | 有界 PCM16 RIFF/WAVE 编解码 |
| `app/src/main/kotlin/com/hilex/app/voice/SpeechSettingsStore.kt` | 独立显式服务设置，不存凭据 |
| `app/src/main/kotlin/com/hilex/app/HelixApplication.kt` | 服务构建、配置更新、共享播放容量 |
| `app/src/main/kotlin/com/hilex/app/ui/InlineVoiceInput.kt` | 上传确认、目标、HTTP 无 partial 提示；转写在 composer 预览，完成后原处编辑，取消恢复旧稿，不自动发送 |
| `app/src/main/kotlin/com/hilex/app/ui/ReadAloudAction.kt` | 完整/增量朗读的用户入口与上传确认 |
| `app/src/main/kotlin/com/hilex/app/ui/LiveReplyReadAloud.kt` | 严格可见输出投影及最终消息等待 |
| `app/src/main/kotlin/com/hilex/app/ui/ConversationSection.kt` | 活动回答增量观察与显式朗读入口 |
| `app/src/main/kotlin/com/hilex/app/ui/ConversationMessage.kt` | 最终消息绑定活动回答的停止入口 |
| `app/src/main/kotlin/com/hilex/app/ui/CloudSpeechSettings.kt` | HTTP 配置与能力说明 |
| `app/src/main/kotlin/com/hilex/app/ui/SettingsScreen.kt` | 沿用现有设置结构 |
| `app/src/main/res/values/strings.xml`、`values-en/strings.xml`、`values-zh-rCN/strings.xml` | 对应三套提示文案 |
| `app/src/test/kotlin/com/hilex/app/voice/CloudSpeechTest.kt` | 原 11 项端口边界测试 |
| `app/src/test/kotlin/com/hilex/app/voice/LiveReplySpeechTest.kt` | 增量、身份、取消、文本提交测试 |
| `app/src/test/kotlin/com/hilex/app/voice/HttpSpeechTest.kt` | HTTP/格式/取消及显式真实服务 profile |
| `app/src/test/kotlin/com/hilex/app/ui/LiveReplyProjectionTest.kt` | 现有可见投影边界 |
| `provider/api/src/main/kotlin/com/hilex/provider/api/wire/OkHttpWireClient.kt` | 正确设置显式请求体 Content-Type |
| `provider/api/src/test/kotlin/com/hilex/provider/api/wire/OkHttpWireClientTest.kt` | multipart socket 回归 |
| `docs/adr/platform/004-offline-voice-input.md`、`docs/development/status.md`、本说明 | 同一 ADR、实施事实与证据 |

## 模拟器验证
当前正式包的模拟器验收使用同一次构建的主 APK 和测试 APK。以下为 Standard（`consumer`，安装包 `com.hilex.agent`）示例。将 AVD、空闲端口和新输出目录替换为本轮实际值。Advanced（安装包 `com.hilex.agent.pro`）将两个 APK 路径中的 `consumer` 换成 `developer`，runner 换成 `com.hilex.agent.pro.test/com.hilex.app.HelixAndroidJUnitRunner`。

```sh
python3 scripts/run-owned-emulator.py \
  --avd YOUR_INACTIVE_API36_AVD --port 5598 \
  --apk app/build/outputs/apk/consumer/debug/app-consumer-debug.apk \
  --test-apk app/build/outputs/apk/androidTest/consumer/debug/app-consumer-debug-androidTest.apk \
  --classes com.hilex.app.voice.CloudSpeechDeviceTest,com.hilex.app.voice.VoiceCaptureDeviceTest,com.hilex.app.ui.ReadAloudUiDeviceTest,com.hilex.app.ui.InlineVoiceInputDeviceTest \
  --runner com.hilex.agent.test/com.hilex.app.HelixAndroidJUnitRunner \
  --output build/speech/YOUR_FRESH_ATTEMPT \
  --raw-results --gpu swiftshader --timeout 600
```

设备用例覆盖增量提交与停止、录音时限、取消后的迟到结果、音频焦点、前后台切换和会话草稿隔离。检查 final 只发布一次，用户审阅后才把文字加入草稿。

## 公开 ClientID 适配（2026-10-21）

Owner 已确认语音与 Qwen 使用同一个 ClientID。经现有 `BuiltInModel` / `PublicClientWireClient` 核实，这是项目公开分发标识，请求头为 `X-Client-Id`，不是 API Key。语音设置增加“复用内置 Qwen 的公开 ClientID”开关，默认关闭；只有显式开启才向设置的 ASR/TTS URL 发送，仍禁止重定向与自动重试。既有三行设置兼容读取为关闭，四行新记录严格校验布尔字段；不复制聊天凭据、不生成凭据。原先“无鉴权”说明已从设置 UI 修正。

## 后续账号接入

账号接入后，语音使用显式登录模式，按官方 HTTPS 白名单和当前账号会话鉴权。旧开关不能授予 Bearer 发送许可。`speechUseAccountLogin` 使用应用已登录账号，旧 `speechUseBuiltInClientId` 参数明确拒绝。[账号接入](account-login-integration.md)

### 移除公开ID兼容

Owner追加要求删除单独ClientID与内置Key入口、不再兼容旧格式。旧语音3/4行设置不再读取端点或标识，当前仅解析account-v1格式；用户需显式重新配置。以上公开ID联调记录为历史证据，不表示当前仍有该开关。内置模型必须登录并同时携带固定客户端标识。

## WebSocket 持续语音接入（2026-10-21）

采用 Owner 提供的《统一 AI 服务客户端接入文档》第 8 节。ASR 固定 `wss://asr.sunlingzhang.com/ws/asr`，TTS 固定 `wss://tts.sunlingzhang.com/ws/tts`，两者由同一 AccountSession 自动添加 Bearer 与固定 ClientID。建连前检查令牌到期，只有握手 401 最多刷新重连一次；403 不循环刷新。已打开会话、音频帧和文字片段不自动重放。身份与 revision 绑定每次收发，退出或换账号丢弃迟到结果。

收到并校验 `ready` 后才发送：ASR 为 16 kHz、TTS 为 24 kHz，均 mono/s16le。ASR 每个约 100 ms PCM 帧发送一次，最后只发一次 `{"type":"end"}`，必须收到 final；text 整体覆盖，缺少 text 时才追加 delta，不删重复汉字。TTS 每个回答建立一个连接，逐次发送 `{"type":"text","text":"新增片段"}`，输入结束发送 end，同时接收二进制 PCM，必须收到 done。跨消息的奇数字节保留到下一片，终态仍有半个样本则失败。1000 关闭不能替代终态；1013 单独报告繁忙，1011 是服务异常，未知关闭均失败。error 内容不直接展示，避免泄露远端日志。

SocketWire 复用既有 OkHttp 依赖，有界入站队列与出站积压检查；收发及增量文字等待均可中断。ReadAloudService 继续共享物理合成 Mutex，取消旧任务退出前不开始新生产者。客户端不自动忙碌重试，界面提示稍后手动重试，避免取消后原生推理仍占位时形成重连风暴。服务端文档说明 HTTP FIFO 等待队列上限 8、45 秒，队满/超时 503 + Retry-After:2；WS 不排队、忙关闭 1013。仓库没有相应服务端源码，本轮不修改远端队列或网关；文档声称透传关闭码仍须实际对照，不以文档代替实测。

设置沿用现有语音服务面板：默认离线；启用云端后可明确选择 HTTP 或 WS。WS 强制账号登录及官方地址，HTTP 自配无鉴权地址保持独立。新 account-v2 格式记录模式，当前 account-v1 HTTP 配置可读取；退休的单独 ClientID/内置 Key 格式不恢复。不下载或删除用户本地模型。

### WebSocket 主机用例

| 测试 | 数量 | 覆盖 |
| --- | --- | --- |
| WebSocketSpeechTest | 10 | 累计快照覆盖、delta保留真实重复、final一次刷新/缺失终态失败、ready格式与先后顺序、取消/新会话隔离、同连接并行收发、接收失败解除输入等待、奇数PCM截断/缺done、设置与账号目标、取消后迟到音频 |
| AccountSpeechSocketTest | 5 | 双头与固定目标/未登录拒绝、仅握手401刷新一次/403不重试、退出中迟到结果、切账号使已开与未开调用失效、鉴权deadline分类 |
| SocketWireTest | 3 | 实际本地socket的1013/1011、超大首消息安全关闭、握手失败类型与静默读取消 |
| HttpSpeechTest新增 | 1 | 服务deadline成为IO失败而不是用户取消；既有主动取消测试继续通过 |

核心文件：provider API `wire/SocketWire.kt` 定义有界duplex传输；app `account/AccountSpeechSocket.kt` 绑定身份与双头；`voice/WebSocketSpeech.kt` 实现PCM、ASR及ContinuousTextSpeechEngine；`SpeechSettingsStore`选择明确HTTP/WS模式，`HelixApplication`接入朗读，`SpeechTextStream`/`VoiceCapture`负责可中断等待，现有设置/朗读/录音弹窗提示模式及繁忙。`WebSocketSpeechDeviceCheck`只用合成数据，现有账号runner通过 `--with-ws` 显式启用，不新增设备框架。

复验入口：

```sh
python3 scripts/run-account-service-emulator.py \
  --profile scripts/local/profiles/account-test.json --channel consumer \
  --avd Helix_Validation_API36_20261012 --port 5576 \
  --output build/ws-consumer-recheck --with-speech --with-ws
```

Advanced对应developer/5574，串行执行。profile必须由owner提供、Git忽略且0600，不含于源码、测试夹具、日志或提交；应用只保存加密令牌。复跑按 [AGENTS](../../AGENTS.md) 区分项目模拟器、真机与外部账号/服务；命令示例本身不扩大授权。当前用户入口为先登录→设置语音服务→选择持续WebSocket并启用云端→保存；录音仍先确认上传范围，final预览后才进草稿；朗读需主动开启，停止不取消Agent。同一回答停止后后续token不重启。

## 2026-10-23：离线 ASR 默认模型按需安装

Owner 确认保留离线能力，将原随包 Zipformer 权重改为用户显式下载。Standard 与 Advanced 的生产 assets 均只包含下载锁和归属，原生 sherpa/ONNX 引擎保留。模型没有更换；固定逐文件来源与完整性见 [ASR 模型锁](../../config/asr/model.lock.json)。首次下载约 58 MiB，安装后无需云端语音服务或账号；聊天是否离线仍取决于用户选用的聊天模型。

入口为设置→语音服务→离线语音识别，以及离线模式下点击输入框麦克风。模型未就绪时先提供下载、状态、进度、取消和显式重试；完成下载不自动申请麦克风或录音，需主动开始。退后台/关闭下载面板取消传输，校验失败或中断不安装半成品。云端语音选择保持原配置，不在云端失败后自动下载、上传或切换模式；识别文字仍在原输入框编辑，不自动发送。

`LocalSpeechModel` 是原 Melo 下载实现的共享版本，ASR/TTS 使用独立锁和安装目录，原 TTS 文件位置不变。`OfflineAsrModel` 只协调一个受控下载，文件校验决定可用性；`OfflineAsrFactory` 从已校验文件打开引擎，不发起网络请求。准备链见 [ASR 构建说明](../../config/asr/README.md)，正式 APK 无权重检查纳入变体门禁；模型夹具只进入 AndroidTest。

`OfflineAsrDownloadDeviceTest` 覆盖显式下载、下载后仍需主动开始、错误哈希、明确重试、取消及连接错误；`LocalSpeechModelDeviceTest` 继续覆盖共享下载器及 TTS 默认安装路径。`OfflineAsrDownloadLiveDeviceTest` 仅在独立验证包且显式传入 `asrDownloadAcceptance=true` 时访问公开锁定模型，以公开 WAV 验证下载后的本地识别，不申请麦克风。真实下载与模型夹具推理的结果必须分开记录，不能互相替代；本轮不做真机或真实麦克风体验验收。

## 2026-10-26：账号默认路由、ModelScope 与提示精简

### 提示审查范围与交付核对

Git 操作展示本地化失败提示。Advanced 的 All-files 提示使用用户可理解的术语，并说明 Standard 也可使用系统目录选择器。模型侧错误保留可查询的调用身份和必要事实。

未保存手动语音配置时，已登录账号使用官方 WebSocket ASR/TTS；打开输入前先恢复本地账号状态，再决定路由。显式离线或自配 HTTP 配置不会被登录覆盖。损坏配置、账号不可用和账号失效分别报错，不静默改为下载或上传。打开后的账号身份固定，切换账号不复用旧识别或朗读实例。

首次在线使用保留必要发送告知，确认按识别/朗读、准确服务地址和账号身份保存；再次使用同一授权不反复询问。录音仍需系统麦克风权限，识别结果直接进入原输入框，不自动发送；停止朗读仍不取消 Agent。下载面板只展示必要体积、进度、状态和动作，技术恢复计数不再展示。

TTS 下载改用 [ModelScope 镜像](https://modelscope.cn/models/AdamLee/vits-melo-tts-zh_en_copy)，全部七个文件实际下载后的大小和 SHA-256 与原可信模型锁一致，模型、许可及离线推理未更换。重定向只允许明确的 ModelScope 域，并校验固定字节。最初未找到旧 ASR 的字节一致镜像；Owner 随后授权更换模型，现已改为 [pkufool small streaming](https://modelscope.cn/models/pkufool/zipformer-small-streaming) 的 FP16 transducer（chunk16/left64），只下载四个必要文件，约 79.4 MiB。固定版本、许可及完整性记录在模型锁；无需作者 Python SDK，不新增模型选择系统，不删除或读取旧下载作为兼容路径。

[模型选型调研](../evidence/development/modelscope-asr-selection-2026-10-26.md)比较中文、混合输入、加载时间与内存代价。APK 保留运行引擎，权重按需下载。

全 App 提示按账号/Provider、语音/资源、知识库、文件授权、能力启用、连接器、存储删除与上下文反馈分类复核，精简中英文重复说明及内部流程；保留权限范围、明文传输、费用和不可逆删除等必要后果。未改变 Dispatcher、审批、计费或数据清理权限。模型输入提示、协议错误以及开发诊断不因普通 UI 文案审查而机械改写。

本轮提示复核示例（中英文同步，42 项既有提示调整，4 项重复/无效提示删除）：

| 位置 | 原先问题 | 当前行为 |
| --- | --- | --- |
| 语音下载 | 来源站点、内部流程和隐私说明重复出现 | 必要模型体积、状态、下载/取消动作 |
| 在线识别/朗读 | 每次询问发送；身份变化缺少统一绑定 | 首次按目标/账号确认；保存失败不连接；身份变化停止旧实例 |
| 语音失败 | 统一要求检查用户配置，夹杂原生收尾说明 | 暂时无法连接与服务繁忙分别简短提示，不自动重传 |
| 上下文用量 | 百分比、窗口和实现过程大段解释 | 最近已确认输入、估算边界和压缩消耗；不暴露缓存术语 |
| 文件预览/分享 | 原始异常可能展示私有路径或厂商信息 | 文件不可用、访问受限和操作失败分别提示；开发日志只留异常类型 |
| 设置/能力启用 | 反复解释模式切换不授予各种权限 | 保留一次简短范围说明，具体授权仍由原系统处理 |
| 删除/明文传输/定时执行 | 属于必要后果或执行范围 | 保留真实影响与取消/恢复边界，不为了短而取消告知 |

路由回归应覆盖账号失效时保留在线错误、显式离线时忽略已有云端字段，以及首次授权保存失败或不可读时不打开传输。

## 2026-11-05：自动朗读只播放最终回答

Owner 要求客户端避免朗读中间过程。全局自动开关、默认关闭、目的地／账号上传同意和手动入口保留；开启期间先观察活动会话／Turn，只有 COMPLETED 且普通助手最终消息已投影时播放其可见正文一次。工具前后步骤、进度、独立 reasoning 和最终消息的隐藏 think 段不作为自动朗读内容；不另生成摘要或只截取结论标题。历史会话先投影终态再加载正文不会触发，关闭再开启不补播，离页清除待朗读意图，切换任务及原账号／授权／物理资源边界继续停止。最终文字确认后，既有文本分片、WebSocket 音频接收与边收边播能力保留；本变更不要求等待完整音频返回。当前契约及决定历史见 [ADR-PLATFORM-004](../adr/platform/004-offline-voice-input.md#decision-history--2026-11-05自动朗读仅限最终回答)。

## hilex.me 域名切换与不可用路径（2026-11-15）

当前官方 HTTP/WS 地址使用 hilex.me，沿用既有路径。自定义地址不变。ASR/TTS 按网络、超时、账号拒绝、协议、繁忙或服务错误显示本地化提示，不自动回退或展示远端错误正文。

## 2026-11-15 云模型交接落地

- 云识别 `gpt-transcribe` 和云合成 `gpt-realtime-2.1-mini` 使用上述 HTTP 接口。原 `/ws/asr`、`/ws/tts` 只接自建模型，不能通过换模型名转发 OpenAI；没有原生 `/v1/realtime` 客户端入口。
- 识别上传实际 WAV 数据，multipart boundary 交给 OkHttp。每段最多 5 分钟、21 MiB；长录音顺序分段，任何分段提交失败都终止本次操作，不自动重放已提交音频。保留已录音本地预览不表示云请求成功。
- 合成按 Unicode 码点计数，包含空格标点，每段 1–2000；默认 voice `marin`，speed `1`。服务端支持 mp3/wav/pcm/opus/flac，当前客户端选用 PCM 24kHz、16-bit、单声道。指定云模型现在支持 `stream=true` 的原始 PCM HTTP 流，客户端边接收边播放并跨奇数字节分块拼接；这不是原生 Realtime WebSocket。未知第三方模型仍保留缓冲式兼容路径。
- 云模型目录按 `architecture.output_modalities` 与 `endpoints` 分类为文本、识别、合成，不把独立语音模型放入聊天选择器。当前服务契约允许语音专用账号发现其有权限的模型，不要求额外 qwen 权限。历史交接的 qwen 目录权限限制已被此契约替代；目录失败时仍允许直接指定语音模型，不靠目录推断调用权限。
- 账号请求使用 Bearer access_token 和 X-Client-ID；用户选择的 API 服务凭据只用于其明确配置端点。禁止内部 Worker/OpenAI 上游密钥注入客户端或使用免认证本机入口。
- 429 保留服务端 detail/Retry-After，错误显示可复制的 X-Request-ID；401 仅正规刷新一次，403 保留服务端说明。断网/超时不无条件重放文本或音频。普通日志不写识别内容、待合成文本、原始音频或凭据。
- 真实服务联调与 Android 集成验收分别记录；主机收到有效音频不能代替 Android 录制、播放与界面验收。
