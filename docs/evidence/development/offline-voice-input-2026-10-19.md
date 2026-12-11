# 离线语音输入：2026-10-19 有界验收

起点 `113c253c`，工作区干净。原实现是 `SpeechRecognitionLauncher` → 系统 Activity → composer 草稿，仅最终文字，没有本地流式引擎。当前按钮改用 `OfflineVoiceDialog` → `VoiceCapture` → `StreamingAsrFactory`，不调用该系统路径；现有系统语音诊断页保留。

三段相同公开夹具分别为中文 5.611 秒、中文 5.153 秒、中英混合 10.053 秒。每 100 ms PCM 推送一次；以尽快处理模式喂入，不等待墙钟，所以吞吐/第一字对应音频位置并非真实麦克风端到端延迟。比较循环采样 `Debug.getPss()`，耗时包含该采样开销；PSS 是完整测试进程的近似观测，不是模型独立峰值内存。顺序运行及 allocator 缓存也影响该值。

## Owner 追加安装与方案复核

最新官方方案复核及未实测候选见 [ADR 同主题补充](../../adr/platform/004-offline-voice-input.md)。当日复核采用的框架与模型定位为已验证的基础方案；本页不持续声明上游最新版本或截至今日全面最优。

## 正式采用确认

Owner 在十模型比较后明确要求使用当前方案正式接入。核查确认：`OfflineAsrFactory`、录音控制器和编辑面板已经位于 `app/src/main`，Standard/Advanced 普通构建均默认包含固定双语模型和 ASR-only JNI；不需要 `helix.asrValidation` 或 `helix.asrBenchmark`。这两个属性分别只用于保护现有安装的独立验证包及实验测试源集，不是正式功能开关。

普通构建应检查模型必需文件、许可目录与实验原生库的排除。后续离线选型见 [ModelScope 选型](modelscope-asr-selection-2026-10-26.md)，线上与离线装配见[语音集成](../../development/cloud-speech-integration.md)。
