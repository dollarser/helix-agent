# HXA-302：插件、工作导航、终端与图片体验

日期：2026-10-16。范围由 Owner 追加的界面优化与后续“已安装／市场／导入”命名决定；基线为 `193a1f87`，起始工作区干净。允许日常模拟器、真实模型及分阶段本地提交，不推送或发布，不改变上一轮冻结候选。任务与参考来源见 [HXA-302](../../completion-records/HXA-302.md)。

## 实现与审查

- 插件入口统一中英文命名，三个并列标签分别管理已安装内容、浏览市场和导入外部包。导入结果仍需明确安装，安装不等于当前会话选用或授权。卡片的管理与会话选用直接可见；独立 Skill 导入和创建收起，避免默认铺开工作区路径等配置。插件与工作导航首先提交为 `cc6d1f3e`。
- 工作菜单只保留任务和成果，提供用途及空态说明；存储与诊断进入设置，既有路由和页面能力保留。导航单测及窄屏、大字体夹具验证归属与操作可达。
- Advanced 人工进入终端时查询并连接保留实例；首次且没有保留实例才启动。后台返回、旋转和启动失败不自动重复创建，UNKNOWN 与待结算保留显式处置；帮助、运行环境、刷新和停止归入菜单。仍使用现有 PRoot/ConnectBot、租期、容量和单写者边界，没有启用模型 PTY。参考 Termux 交互，未复制其 GPL 实现。
- 图片缩略图位于输入框内左上，可查看、关闭、缩放、平移和移除；消息历史也有图片入口。平移范围根据图像适配后的实际尺寸计算，避免横图被拖进上下留白。UI 只接收标识与字节，文件和 SAF 读取属于应用服务。草稿预览不建立持久会话、不发送模型；已暂存/历史图按规范化文件与原消息绑定哈希验证，移除或切换会话后不返回旧结果。
- 读取上限沿用 10 MiB，缩略图最长边 192 px，大图 2048 px；解码在后台执行并遵循相机 EXIF 方向，损坏、缺失、篡改或不匹配引用显示不可用，不伪造成功。授权、附件字节物化和工具调度不改。
- 图片元数据缺少宽高时不再显示 `0x0`；保留真实字节大小和绑定哈希。深色预览的系统栏图标在弹窗自己的 Window 内设置为浅色，关闭时恢复该窗口状态，不修改会话 Activity 的系统栏。

## 主要改动入口

| 范围 | 主要文件 |
| --- | --- |
| 插件与工作导航 | [ExtensionsScreen](../../../app/src/main/kotlin/com/hilex/app/ui/ExtensionsScreen.kt)、[PluginManagementCard](../../../app/src/main/kotlin/com/hilex/app/plugin/PluginManagementCard.kt)、[GroupedNavigation](../../../app/src/main/kotlin/com/hilex/app/ui/GroupedNavigation.kt) |
| 终端进入及控制 | [ManualTerminalViewModel](../../../app/src/developer/kotlin/com/hilex/app/terminal/ManualTerminalViewModel.kt)、[ManualTerminalScreen](../../../app/src/developer/kotlin/com/hilex/app/terminal/ManualTerminalScreen.kt)、[TerminalToolbar](../../../app/src/developer/kotlin/com/hilex/app/terminal/TerminalToolbar.kt) |
| 图片读取与事实描述 | [ChatImagePreview 应用服务](../../../app/src/main/kotlin/com/hilex/app/infrastructure/chat/ChatImagePreview.kt)、[ChatService](../../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/application/ChatService.kt)、[AttachmentContext](../../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/application/attachment/AttachmentContext.kt) |
| 图片界面 | [ChatImagePreview 界面](../../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/ChatImagePreview.kt)、[PendingAttachmentStrip](../../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/PendingAttachmentStrip.kt) |
图片预览的平移边界按图片实际显示区域计算。
历史附件缺宽高时省略尺寸描述。

### 本地改进与取舍

- `LiveImagePreviewDeviceTest` 方法改名以明确检查边界，收到模型回复后立即输出独立 `LIVE_IMAGE_MODEL_ACCURACY=PASS/FAIL`，后续预览失败不再遮住已取得的识别结果；整个方法仍要求准确性与 UI 两部分都通过。
- 增加显式 `imageScale=1|2`，默认保留原始 640×360 图片；2 倍模式只用于诊断，以 Android 位图过滤缩放同一原图。该缩放实现与主机 `sips` 对照区分记录，不假定两者字节相同。新增规范化后宽高校验及尺寸日志，避免误把客户端降采样当成模型质量。
- 部分模型参数或非法 scale 必须失败；只有完全没有配置时沿用显式 opt-in 跳过。没有修改期待数字、放宽断言、添加自动模型重试或把未知答案升级为事实。
- 修正本记录“服务收到”的过强措辞为客户端出站观察。生产编码器、图片归一化、权限及 Mobile Use 插件均未改变；没有默认启用放大、OCR 替答、关闭思考或服务专属参数。

参考 [Qwen 官方模型说明](https://huggingface.co/Qwen/Qwen3.8-27B) 的默认思考及显式关闭参数、[SGLang 模型部署说明](https://docs.sglang.io/cookbook/autoregressive/Qwen/Qwen3.8-27B) 的视觉路径，以及 [OpenAI 图片 detail 说明](https://developers.openai.com/api/docs/guides/images-vision#choose-an-image-detail-level)。采用单变量验证和明确协议差异，未复制外部实现。官方 SGLang 配方列出的原始 checkpoint 为 BF16，与 Owner 后续权重核验一致；不再将 FP16 权重或低比特权重量化列为本次误读线索，运行时、KV/SSM 与视觉计算精度仍不能仅凭权重类型外推。

只保存合成测试内容，密钥仅驻留临时客户端/转发进程内。服务内视觉解码/权重加载、具体 SGLang 版本与启动配置仍未核验；后续应在相同固定输入下结合这些服务侧事实定位，不能靠持续重复当前测试凑通过。

### Owner 提供的 SGLang 启动配置

后续 Owner 提供实际启动命令：TP=2、上下文 262144、静态显存比例 0.90、最大并发 4，使用 `qwen3` reasoning parser 与 `qwen3_coder` tool parser；启用 EAGLE、steps=3、topk=1、draft tokens=4，draft 路径与主模型相同。命令没有显式 dtype、KV/SSM 精度或图片尺寸限制。Owner 随后检查 checkpoint 的 safetensors 张量为 **BF16**，并报告服务 `dtype=auto`、`quantization=null`；这是 Owner 提供的服务侧核验，不是本机远程读取结果。启动环境目录名不改变实际运行模块 `sglang.launch_server`；上述信息不等于已核验所有算子和缓存的实际精度。

[SGLang 官方 Qwen 配方](https://docs.sglang.io/cookbook/autoregressive/Qwen/Qwen3.8-27B) 明确支持内置 MTP，并列出 EAGLE 3/1/4；因此启用 EAGLE 或同一 checkpoint 作为 draft 本身不构成缺陷证据。下一项有信息量的对照是仅移除五项 `--speculative-*`，复用同一原图请求；这是排除变量，不是宣称推测解码必然损失准确性。`--enforce-disable-flashinfer-allreduce-fusion` 与 backend 选择并列时不据此认定融合正在使用，保持参数不动以免同时引入第二变量。

服务侧对照方案包含保持其余参数的完整候选命令、只读版本查询和固定输入路径；没有在服务机器执行、重启或升级。SGLang/Transformers/Torch 版本、GPU、各计算/缓存精度、权重与 processor revision 未核验；本机只有已授权推理接口，没有该服务进程的执行连接。该服务侧对照当时 pending，后按下方 Owner 确认收口，不再作为本次待办，也没有改记执行通过。

### Owner 确认模型能力限制并收口

Owner 将此次误读归因为当前线上模型视觉理解能力，决定保持客户端默认图像尺寸与协议。
