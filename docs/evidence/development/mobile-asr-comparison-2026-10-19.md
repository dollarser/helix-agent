# 移动端 ASR 候选对照（2026-10-19）

本页是 2026-10-19 的测量与当时选型。2026-10-26 后续离线默认选择见 [ModelScope 对照](modelscope-asr-selection-2026-10-26.md)，当前线上/离线装配见[语音集成](../../development/cloud-speech-integration.md)。

## 固定范围与方法

候选为当前中英小 Zipformer、中文 Zipformer 14M、中文小 CTC、2025 中文大 Zipformer、Streaming Paraformer 中英 INT8、SenseVoice INT8、Whisper Tiny ONNX INT8、Moonshine Mandarin Tiny Streaming、Vosk Small 中文，以及具体落实到 WSYue U2++ 中英粤 INT8 的 WeNet 路线。GB 级生成式模型不在 Owner 认可的手机默认体积范围内，本轮不运行它们。SenseVoice 选用 2024-07-17 通用 Small INT8；官方说明 2025-09-09 是 21.8k 小时粤语微调版，本轮没有混作同一个检查点的测量，也未做该版本或全模型目录遍历。WeNet 以 sherpa 的离线 CTC API 比较，不把该适配器称为流式输入。

共用语料为 31 段、363.4 秒：

- [Google FLEURS](https://huggingface.co/datasets/google/fleurs) `cmn_hans_cn/test` 前 20 行，保留官方参考转写；CC-BY-4.0。
- 前五段的确定性白噪声派生，目标 SNR 10 dB；不是现实噪声录音。
- whisper.cpp 的公开 JFK 英文演讲片段一段。
- 前三段中文与上述英文片段拼接，中间 0.5 秒静音；是人工构造的语言切换，不是自然中英混说。
- 全零、低幅白噪声各五秒的静音探针。

核对 FLEURS Parquet 的官方 LFS SHA-256、解码后每段帧数和 PCM 哈希。模型大小按所需运行文件的未压缩 MiB 计算。

评分使用语料微平均：中文 CER、英文 WER、构造混合样本 MER（中文按字、英文按词/数字），越低越好；静音单列非空输出数。Unicode NFKC、大小写及标点/空白归一，`<unk>` 算一个未知单位；同时保留严格字形与 OpenCC 简繁统一后的错误率。不把“十二”和“12”等价，因此数字格式也会影响 CER。英文只有一段、混合样本只有三段，不代表这些能力的总体准确率；20 段中文也不足以确立小差距的统计优势。最长夹具 25.36 秒，本矩阵不覆盖模型层 120 秒极限、连续热稳、GPU/NPU、其他 OEM 或自然技术词口述。

Sherpa CPU 双线程、greedy；Moonshine/Vosk 使用各自 SDK 支持的默认线程配置。Whisper 自动检测语言。本轮测量的是 sherpa 导出的 Whisper ONNX 权重，不是 whisper.cpp 性能；Moonshine 用其原版 SDK 运行库的独立 test APK，不能据此归纳所有模型的框架排名。

每段新建识别器，模型加载与解码分开计时；原生库及系统文件缓存不强制清空，不能叫设备冷存储启动。100 ms PCM 块尽快喂入得到吞吐 RTF；Android 处理耗时仅累计 accept/finalize 调用，不包括文件读取、内存查询及等待。RTF 为处理耗时/音频时长，低于 1 表示快于音频播放速度。主机计时包含 Python 包装开销，只作同平台对照。

首字测试另取前三段中文，按真实音频时间喂入；从音频起点计时，包含文件前导静音，不含模型加载/权限弹窗。音频结束到最终文字按实时轮次的处理总时长减原音频时长计算，包含最后块解码；原始 `finishMs` 只代表 finalize 调用，不叫 UI 停止按钮到显示的实测。最终计时版将 PSS 查询放在音频时钟之前，避免测量操作打乱初始节奏。离线引擎没有增量首字输出。PSS 只在解码前后采样整个测试进程，不是连续峰值或模型独占 RAM。

JUnit 通过表示该轮执行和记录完整，质量由错误率与静音输出衡量，不设一条统一 CER 达标线。

- 测试 APK 直接将公开/合成 PCM 输入真实原生识别器；没有调用 AudioRecord、授予手机录音权限、录制现实环境、上传音频或发送消息。真实麦克风说话、自然混说、口音及现实噪声仍需另外验收。

维护入口为[评测说明](../../../scripts/experiments/asr-benchmark/README.md)与同目录固定输入锁。

CER/RTF/加载中位数取同一批 20 段中文；PSS 取整个 31 段轮次前后采样的最大值。0.20 RTF 表示处理 10 秒音频约需 2 秒计算，不包括加载。内存并非模型独占或连续峰值。

静音样本是裸模型探针；没有为离线模型额外加 VAD，结果不能代替“加 VAD 后”的系统效果。混合样本由同一段英文复用构成，不能当作三位不同说话人的自然混说。

相同输入不保证不同 CPU/运行库导出的浮点/量化结果逐字一致，因此采用真机实际输出计分，没有照抄主机成绩。

节奏测量取前三段中文中位数。首个非空结果不保证该字正确；包含文件前导静音，不包括加载、权限、真实麦克风缓冲或 UI 绘制。音频结束延迟包含最后块解码，区别于原始 `finishMs`。新建加载应另外计入点击语音后的等待。

## 结论与当前产品选择

当时保留双语 Zipformer 默认。中文低体积候选为 Moonshine 中文 Tiny Streaming；SenseVoice 用于结束后识别时还需评估静音处理与 VAD。真实口述、自然技术词混说和现实噪声需要独立评估。

[ADR-PLATFORM-004](../../adr/platform/004-offline-voice-input.md)。
