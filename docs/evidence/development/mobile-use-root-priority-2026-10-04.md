# Mobile Use：Root 接入、自动优先级与插件边界验证

## 交付范围

`ui.click_match` v5 默认 `backend=auto`：对于精确 `packageName`、`viewId`、`text` 且没有其他筛选参数的点击，执行前只选择一次已授权且连接的 Root → Shizuku → Accessibility。显式后端固定路径；拒绝、断连、取消或 UNKNOWN 不跨后端重放。其他筛选参数、节点 token、截图、手势与输入仍使用 Accessibility。`ui.device` v3 返回 `rootState`、`shizukuState`、`clickMatchBackend`，最后一项不代表所有操作的后端。

Root 复用既有 libsu 6.0.0 非 daemon RootService，不自建 ADB，不提供任意 shell 或静默安装工具。`RootAutomationService` 未注册成 Android manifest service。Root 与 Shizuku 共享有界 UiAutomation 观察、双次唯一节点匹配、固定 input tap 协议与原调用 guard；Root 验证 Binder 对端 UID 0。XML 留在辅助进程。工具仍经原 Plugin、Dispatcher、会话范围、无障碍租约、物理输入占用、取消和审计。

Mobile Use 设置提供独立显式 Root 授权/断开入口；查询和工具调用不创建 Root shell、不弹授权、不冷绑定。连接允许切换目标应用；原 `root.*` 的后台失权规则不变。两者共享 libsu 底座，不声称进程/凭据隔离。Root manager 撤销未来 su 授权未必终止已运行的 UID 0 服务，界面和 ADR 明示此边界；主动断开、停止/接管、关闭/替换会话范围及锁屏仍约束后续动作。

临时 Root 使用 [Magisk v30.7 官方版本](https://github.com/topjohnwu/Magisk/releases/tag/v30.7) 的 `build.py emulator`，不覆盖 SDK 共享 system image；冷启动后可能需要重新准备。

- 直接复用原 `root.*` 连接会在 Helix 退后台时断开，跨应用无法工作。新增 Mobile Use 显式连接 owner；原只读 Root 规则保持。

- 共享特权执行把悬浮窗隐藏纳入 try/finally，避免隐藏异常泄漏物理输入槽。

## 插件分析与剩余边界

Mobile Use 仍是有 manifest、PluginOrigin、注册/启停与统一工具发布的 **host-native 插件**，编译进 Advanced APK，尚非独立可加载外部插件。`extensions/mobile-use` 负责插件组合/呈现，依赖 `tools/automation` 的 Android 执行能力，没有两套重复快照/手势引擎，暂不需要合并。宿主仍有专用设置、grant store、`ui.*` scope 接线与 Root/Shizuku 适配器，后续应优先收敛这些耦合。详见[研究第 23 节](../../research/topics/mobile-use-packageinstaller-visibility-vision-and-privileged-backends-2026-10-04.md#23-插件边界与模块职责复核)，本轮未合并模块。
