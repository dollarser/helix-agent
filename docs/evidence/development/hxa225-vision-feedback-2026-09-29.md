# HXA-225 自主读图的设计与验证方法

覆盖主动文件读图、浏览器视觉产物、三协议请求、绑定、预算、披露及订阅图片 IPC。

## 存储与主机验证

沿用 Room schema v1。视觉反馈使用既有存储，不新增表或重建草稿表。

定向回归：

```bash
python3 scripts/with-host-slot.py -- ./gradlew spotlessCheck detekt \
  :core:model:test :infrastructure:storage:testDebugUnitTest :tools:framework:test :tools:files:test \
  :tools:browser:testDebugUnitTest :provider:openai-responses:test :provider:openai-chat:test \
  :provider:anthropic:test :runtime:cli-client:testDebugUnitTest \
  :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest
```

全量主机：

```bash
python3 scripts/with-host-slot.py -- ./scripts/check-all.sh --all
```

格式与文档检查：

```bash
python3 scripts/with-host-slot.py -- ./gradlew spotlessCheck
./scripts/check-all.sh --source
git diff --check
```

## 测试职责

| 类 | 覆盖 |
| --- | --- |
| ToolImageContractTest | 角色、图像绑定、sidecar、无图提示的互斥与字段限制 |
| ViewImageToolTest | 工具声明、路径/调用与可信图像准备 |
| ToolImageEncodingTest | Responses/Chat Completions/Anthropic 真实图像结构和工具配对 |
| ToolVisualFeedbackTest | 拒绝、未支持、跨 Turn、来源缺失/变化、回填 |
| ToolImageWindowTest | 当前 Turn 最新窗口与总图片预算 |
| ToolVisionConsentTest | 精确批准、重用、拒绝/过期/取消等 |
| VerifiedImageBytesTest | 过大元数据、源增长/无界流、截短、同尺寸篡改、MIME、停滞与取消 |
| ToolImageProjectionContractTest | 无图提示不改历史、压缩匹配不放松、全编码路径和输入估算 |
| CliToolImageCodecTest | TOOL role/call、去重相同字节、拒绝冲突字节、无图提示 IPC |
| SubscriptionImageSnapshotsTest | 使用逐图/目标解析；拒绝不可回退全局指针；无图不打开图片源 |

补充回归由 `FileToolArguments`、`SessionToolEffectClassifier`、`ArtifactVisionImageSource` 和 `BrowserToolsMapping` 覆盖文件参数、效果分类、产物来源与浏览器映射。

## 历史匹配、字节验证与协议边界

旧图省略说明通过 `ToolImageOmission` 投影到 wire 和预算使用的 modelText；直接追加 canonical 正文会破坏压缩历史匹配。
图片在同一次有界读取后校验 hash、MIME 与长度，防止两次读取之间源发生变化。Anthropic fixture 构造完整 assistant 调用批次，encoder 拒绝孤立工具结果。

`ToolVisionFlowDeviceTest` 覆盖真实 PNG、Room 与 Android 位图链路。协议 fixture 检查编码和调用配对，第三方服务接受格式及模型像素识别需单独验证。内置本地多模态、Mobile Use 截屏获取、OCR、视频和任意 MCP 图片上传在此任务范围外。

[完成记录](../../completion-records/HXA-225.md) · [长期契约](../../adr/agent/011-tool-multimodal-vision-feedback.md) · [使用与竞品取舍](../../product/image-reading.md)
