# 本机回复朗读验收（2026-10-19）

范围：[HXA-310](../../development/tasks/HXA-310.md)、[ADR-PLATFORM-004](../../adr/platform/004-offline-voice-input.md)。起点 `639223bd`，在知识库 `655bd2f2`、提醒 `639223bd` 后继续 Owner 明确授权的第三阶段。本地提交，不 push/发布；版本 0.0.6/code 1、工具声明 1 不变。

## 实际实现与模型取舍

完整普通 assistant 回复操作提供主动朗读/停止/重新朗读；不读流式半成品、用户/工具消息。冻结正文，最多 20000 字符，按不超过 64 UTF-16 单元且不拆代理对的片段合成。单物理合成互斥保持到原生退出和音轨/焦点释放；切换消息/会话、离开聊天、后台、启动语音输入、焦点丢失/duck、耳机断开即停止，无自动恢复、提醒自动播报或环境录音。

MeloTTS Chinese INT8 单音色，模型 53,517,430 字节，词表/分词/数字日期电话规则和 MIT LICENSE 合计后完整必需下载为 60,569,075 字节（57.8 MiB）。固定 revision 与逐文件 SHA-256 见 `config/tts/model.lock.json`。当前 sherpa 1.13.8 的 Melo 不再使用旧 jieba dictDir；不下载旧字典、FP32 模型或其他音色。权重体积不等于 RAM。

首次点击缺资源明确说明来源/体积/本机处理，用户点击下载才访问固定公开 Hugging Face URL。HTTPS/重定向限域、逐文件限长/哈希、私有暂存后安装；失败/取消清理，中断残片下次显式下载时清理，读取前完整校验。不自动下载、云端合成或发送正文；下载完成也不自动播放。

双 ABI 专用 JNI 复用已锁定 ASR/sherpa/ORT 依赖，只保留 ASR+VITS/Melo，删除默认 Piper/eSpeak 依赖和其他 TTS 实现。模型/前端 MIT、sherpa Apache、ORT MIT、既有其他归属随 APK 保留；没有将框架许可当成所有权重的许可。`scripts/build-tts-assets.py` 可在冷构建下载固定模型/测试输入，CI 仅构建不启动设备。

豆包、ChatGPT、Edge 的显式朗读/中断与 Android 焦点是交互参考；Melo、Kokoro、Matcha、系统 TTS 的完整依赖、许可和 OEM 可用性取舍见 ADR。未复制参考项目代码。没有同设备 Kokoro 对照或主观自然度评分，不宣称达到豆包听感；Melo 的英文依赖词表，生僻混合词和多音字仍有边界。

## 失败与修正

sherpa JNI 查找 `invoke(float[]) -> Integer`，Kotlin indy lambda 只有擦除入口，会触发 NoSuchMethodError/CheckJNI abort。采用显式对象实现 typed invoke，并用 R8 精确保留回调。

合成夹具检查 44.1 kHz 单声道 16-bit WAV 及有限非零 PCM。停止音轨以 pause/flush 核验，原生合成退出单独观察。模型权重独立下载，普通包仅包含所需 JNI 与许可。
