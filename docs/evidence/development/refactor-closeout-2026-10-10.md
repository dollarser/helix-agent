# 重构余项本地补验：2026-10-10

范围：[HXA-251](../../completion-records/HXA-251.md)。本轮所有者明确授权 API29/API36 模拟器及现有 Qwen；没有真机、发布或其他账号验收。
模型表单 Dialog 使用 decorFitsSystemWindows=false、safeDrawingPadding/imePadding，并在切换高级选项时结束编辑。另核对大字体、窄屏下保存按钮的屏内可见性。[Android 官方 Insets](https://developer.android.com/develop/ui/compose/system/insets-ui)

## 六轮真实模型发现提示对照

同一 `LiveJobAwaitDeviceTest` 固定预算、模型、任务及编码器，只更改组合检索及窗口替换提示。各轮建立独立合成会话，核对 start 一次、原句柄 await/collect、文件内容及结算。

## 真实 Memory 读取与隔离

`LiveMemoryRecallDeviceTest` 使用独立 Room/Markdown、两个 Project 和 Global 摘要，通过生产上下文与 Provider 检查授权读取、未授权请求及跨项目隔离。
