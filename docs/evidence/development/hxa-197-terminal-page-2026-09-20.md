# HXA-197 手动终端页面接线与验收

页面由 developer Workspace 打开，连接应用服务已有的终端会话。会话身份、租期与停止结算见[产品会话接线](hxa-197-product-session-2026-09-20.md)。

## 本次实现

- developer Workspace 目录入口 → 非导出主进程 `ManualTerminalActivity` → 应用 `ManualTerminal` → 已有私有 Runtime；没有新增模型工具或自动输入入口。consumer 不打包页面、渲染组件、native 库及许可证资产。
- 固定 ConnectBot termlib 0.2.1：构建从固定 sources JAR生成源码并应用已验证的显式 close 补丁，从同版本 AAR 取 native/资源/混淆规则，不重复打包原 classes.jar。许可证和归属可在页面读取。
- compileSdk 37、Compose BOM 2026.09.00，targetSdk 36/minSdk 29 不变；版本、36 份锁文件、校验 metadata、CI SDK 和开发环境同步。既有 OkHttp JVM 选择保持不变。
- 单写连接跨 Activity 重建；页面退出 detach，停止与结算是独立用户动作。输入四个 8 KiB 块，拒绝/未知结果不重发；resize 合并；输出单读者按有界页解析，缺口换新解析器。移除视图并停止生产者后在 callback looper 释放组件。
- 应用内语言与 Helix 主题；键盘、控制键、起始目录、连接/执行阶段和结算入口。连接时单个只读观察循环更新阶段，避免首次 STARTING 快照一直显示。

## 产品设备旅程

复现入口：

```bash
python3 scripts/with-host-slot.py -- python3 scripts/debug/2026-09-20/run-terminal-page-gates.py "hxa197-page-$(date +%s)" --runtime-only
```

脚本构建测试 APK，使用全新独占 API29/API36 模拟器，关闭只针对本次进程；拒绝借用既有 serial。默认不带 `--runtime-only` 时也运行主题四象限。`--ui-only` 用于只重跑实际页面与截图，不宣称整套 Runtime 被重跑。 页面旅程通过 InputConnection 输入中文并回读 Workspace 文件，在 Python REPL 分次输入，重建 Activity 后核对原环境；打开软键盘后检查稳定帧字形及状态更新。

## 失败与修正

- AGP 不接受 SourceSet Provider 接线，改用 Variant generated-source API，未关闭检查。
- consumer lint 指出公共资源中未使用的终端文案，将专用文案移到 developer，不 suppress UnusedResources。
- 状态快照曾一直停在 STARTING；截图揭示后增加有界状态观察，并加入页面自动更新断言。
- 新模块依赖目录警告改用 catalog；恢复原 AAR 混淆规则；新页面补应用语言上下文。
- 软键盘截图曾捕获动画过渡帧，截图辅助逻辑增加稳定帧检查；不把旧过渡帧当作最终界面证明。

## 复跑入口

- `./scripts/check-all.sh --all`
- `./gradlew :app:assembleDeveloperDebugAndroidTest :app:assembleConsumerDebugAndroidTest`
- `python3 scripts/verify-integrated-runtime-apks.py --build-type release`
