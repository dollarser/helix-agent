# HXA-190 真机覆盖更新与有界回归

Runtime 原先四个登录 Activity 各自声明 MAIN/LAUNCHER，实际只有一个安装包。新构建只保留 `CliRuntimeHomeActivity` 一个启动入口，四项登录操作在主页选择；原登录 Activity 的显式入口保留。真机发现主页内容被标题栏遮挡，主页根据窗口 inset 避让标题栏。

## 可重复入口与主机检查

日期脚本位于 `scripts/debug/2026-09-10/`：

- `run-codex-account-diagnostic.py`：保留 vault，限定真实账号诊断类，要求非空通过结果。
- `install-physical-developer.py`：覆盖安装并启动主应用。
- `run-physical-codex-chat.py`：仅执行 opt-in 真实 Codex 会话，不运行清理 Provider 的其他夹具。
- `run-physical-permission-ui.py`：仅使用原先不存在的 consumer 沙箱，结束清理。
- `verify-phone-installed-artifacts.py`：读取已安装 APK 哈希、包列表及唯一启动入口。

这些历史脚本要求显式指定 `--serial` 和 `--output`。

### 后续显示名称与界面统一

所有者随后要求按实际功能更名。当前该包的生产路径负责订阅认证、凭据保管与模型请求转发，不提供通用 CLI 终端；用户可见名称改为 `Helix Subscription Provider`。内部 `com.helix.runtime.cli`、组件名、签名权限、Binder 描述符和凭据目录保留，历史 ADR 的 CLI Runtime 名称仍用于追溯。此为可回滚显示层调整，没有更改 ADR-PROVIDER-002/0007 的安全或生命周期边界。

首页及 Codex/Copilot/Claude/Grok 登录页共用原生 `SubscriptionScreen`：与 Helix 当前浅色界面协调的背景/强调色、48dp 顶栏、圆角控件、文字与间距、返回入口和可滚动正文。设备码复制/打开验证页、取消和退出回调均保留。统一 shell 接管窗口 insets，删除旧页面重复计算，避免标题遮挡或双重顶部留白。没有引入 UI 依赖，也没有为界面刷新发起账号登录或网络探测。

### 名称复核与桌面残留纠正

后续复核采用 **Helix Subscriptions**（Helix 订阅），比 `Helix Subscription Provider` 简短且更适合面向用户；`Helix Accounts` 不足以表达模型调用职责，`Helix Connect` 容易与已有 Connector 功能混淆。仅是当前产品命名判断，不声明商标或全球名称唯一性。

历史材料维护（2026-10-10）：本页提及的`install-physical-developer.py`已退役；以上为当时执行记录，现行入口与删除来源见[整理摘要](historical-version-retirement-2026-10-10.md)。
