# 非真机客户端回归

## 有界范围

- 自然语言发现：通过真实 AgentRuntime 和请求装配器执行中文/英文压缩任务，并加入禁止写入对照；以实际 ZIP 内容及源文件是否不变判定效果，保存查询、结果、错误选择与额外调用。ZIP 是该用户任务明确要求的产物，不是所有命令的强制归档。另保留自然语言失败日志任务，读取原始调用证据、退出码并核对原命令仅提交一次，不由测试逐步指定模型工具选择。
- 模型只接触独立包内合成资料。测试会话只允许对应工作区读写，其他操作拒绝；进一步收紧工具可用性，不使用全访问模式。每任务最多六次模型调用或 90 秒，达到边界停止并保存失败，不无界重复。
- 语音：复用既有故障注入及 UI 生命周期测试，补 ASR/TTS 单调时钟超时、断线/繁忙不重连、前台恢复不自动采集。默认生产时限不变；没有新增业务恢复状态机。fake PCM、合成音频不代表真实麦克风验收。
- 分享：不同 UID 的测试接收器实际读取已分享快照，源文件随后改变不影响快照；无写授权、不持久授权，接收 Activity 结束后的 URI 生命周期单独核验。系统选择器打开与取消不等于已送达任意真实 App。
- 终端：使用已有真实 PRoot/PTY、前台私有进程及实际 UI 测试，覆盖持续执行、detach/attach、旋转/重开和停止结算。重连不重放原命令，仅清理本轮私有会话。
- OAuth 只检查既有无网络本地测试的回调错误和取消，不请求新账号授权、不测试真实发布或外部分享。

ACTION_SEND 可能重新授予 URI 访问权。以显式 ACTION_VIEW 且无 grant 作为外部 UID 的读取负例。[AOSP Intent 实现](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/java/android/content/Intent.java#L12537-L12584)

## 最终候选验证入口

- 主机：`scripts/check-all.sh --debug`；本地限制单 worker、单次 daemon、6 GiB heap，避免与已有进程争抢。
- 针对性构建：`./gradlew --no-daemon --max-workers=1 -Phelix.asrValidation=true :app:testDeveloperDebugUnitTest --tests 'com.helix.app.chat.ToolModelResultTest' --tests 'com.helix.app.proot.ProotLogToolTest' --tests 'com.helix.app.voice.*' :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest spotlessCheck detekt`。
- 模拟器：API 36 ARM64，独立 `com.helix.agent.developer.asrvalidation` / `.test`。`InPlaceLogCloseoutDeviceTest` 检查失败正文/退出码、跨会话拒绝、Room 重开、真实原位文件登记、live 读取、取消与原命令仅提交一次。
- 自然任务：`NaturalDiscoveryTaskDeviceTest`、`NaturalFailureLogTaskDeviceTest`，需显式 `naturalDiscovery=true` 与已授权账号；未提供时跳过，非法标记直接失败。使用正式 Agent/request/catalog 路径，但合成会话的工具可用性按任务收紧，不代表所有工具开启时的全目录统计。前者的成功条件是目标 ZIP 内容和源文件核验；只读对照只代表禁止写入的安全性，不冒充完成压缩。后者要求真实 stderr 标记与权威退出码进入回答，不强制下一步工具，不重新执行原命令。

### 实现边界

生产代码只修改日志补读的事实字段和语音时钟测试接缝；没有改变工具执行器、Agent 编排、权限、Provider、自动重试、文件原位执行或归档限制。日志引用取自已校验的原调用身份，不从日志内容生成路径；读取仍走原会话与工具权限边界，live EOF 不代表执行成功。

通过 `setSessionDirectory` 绑定合成目录，将归档目标置于允许的 `work/result.zip`。补读页从经原会话校验的调用类型取得 `logRef` 和 `logReadTool`。
