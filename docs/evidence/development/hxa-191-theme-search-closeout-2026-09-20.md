# HXA-191：深色主题与会话搜索

前置条件：可独立；206整体验收前交付。

本次复核：审批折叠已归201，Goal创建归208，首次配置归205；这里只保留主题与会话/历史检索。

核对依据：[源码或有效证据](../../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/SessionListSection.kt)。本轮只审查，不新增测试通过或完成声明。

## 范围与验收要求

本任务属于应用功能。搜索供用户查找会话/历史，主题供用户设置；不新增跨会话搜索 Tool、不把搜索命中注入当前模型上下文，也不因查询获得其他会话的 Agent 权限。验证搜索/主题操作不会发起模型请求；不影响已有工具契约。 规划规则见[实施指南](../../development/implementation-guide.md#应用能力与-agent-工具的规划规则)。

- 深色主题：统一跟随系统/用户选择与持久化（若提供手动选择），覆盖主页面、对话框、系统栏、重启与旋转；不能只在单个预览套 dark color scheme。三语言、对比度、大字体一起验收。
- 会话搜索：标题与现有可检索消息文本、归档分组、清空/空结果/取消/切换会话；使用现有repository或专用只读查询，不在Compose主线程扫描全量历史。数据量边界与分页/截断明确，不默默只搜当前页。
- 审批卡折叠已有201证据，后续新授权UI归209；Goal创建归208；首次配置引导归205。这里只回归这些界面在主题切换时仍可用。
- 允许 app UI/主题/查询与必要 core/storage 索引及测试，不包含备份迁移。验证主机查询边界、双flavor实际UI、系统主题变化、搜索命中/归档/空态和配置恢复；已有实现先复用，不重复创建会话状态源。

## 验证入口

[公共验收规则](../../development/verification-matrix.md)规定默认/外部测试边界。具体类和 runner 必须实际存在且执行非零；本文件列出的新增用例是实现要求，不是现有证据。

任务验收条目（新增测试在交付前必须实现并执行）：

| 任务 | 验收维度 | 命令或证据入口 |
| --- | --- | --- |
| HXA-191 | 深色主题、会话/历史搜索 | 主机查询边界、双flavor UI、系统主题/归档/空态/取消与恢复 |

## 交付

通过本任务验证后更新完成记录和 status；未通过的设备/账号/发行项明确列出。允许已授权且验证通过的切片具名本地提交，不 push、合并或发布，不夹带其他任务改动。

## 会话搜索切片交付记录（2026-09-18，第二个执行者）

本轮只交付「会话/历史检索」部分（**PARTIAL**），深色主题未做，故 **HXA-191 整体仍为待实现，不写完成记录**。

- 只读 `SessionSearchRepository`（`core/storage/.../repository/SessionSearchRepository.kt`）+ 新增只读 `MessageDao.contentSearchCandidates(limit)`（JOIN + 最新会话/最新消息排序 + `LIMIT`，**无 schema 变更**）+ `HelixStorage.sessionSearch` 只读入口；复用既有 `SessionDao`/`MessageDao`/`ContentStore`，**无第二会话状态源**；候选 = 非空且有 `contentRef` 的正文，内容匹配是仓储职责。
- `ChatService.searchSessions`：200ms 防抖、workScope 扫描、一次性写回（query+hits+scanned+skipped+truncated）；**不在 Compose 主线程扫全量历史**；范围行显式呈现「已检索 N 条正文」，截断时 `truncated` 置位，不默默只搜当前页。
- 新增测试：宿主单测 12 例（`SessionSearchRepositoryTest`）+ Room 设备查询 4 例（`SessionSearchQueryDeviceTest`）+ app 真实 UI 7 例（`SessionSearchDeviceTest`）。

## 深色主题交付记录（2026-09-18，接续会话搜索切片）

- 统一**跟随系统**的深色/浅色，**两侧都显式接线**（复审纠正：material3 1.4 的 `MaterialTheme` composable **并不**读取系统夜间模式——裸 `MaterialTheme {}` 落到静态 `LocalColorScheme` 默认，即 `lightColorScheme()`，是**固定浅色**；已对照 material3 1.4.0 字节核验：无任何 material3 类引用 `isSystemInDarkTheme`/`uiMode`）：
  - **Compose 侧（复审退回的核心缺陷，本轮新增）**：`app/src/main/kotlin/com/helix/app/Theme.kt` 的 `HelixTheme` 在两个组合根（首启提示 + 主壳）显式按 `isSystemInDarkTheme()` 选 dark/light colorScheme；`MainActivity` 两处入口改用 `HelixTheme`。对话框是树内 M3 `AlertDialog`，随这两个根一起翻转，无需逐一改动扩展组件。
  - **Android 窗口侧**：`app/src/main/res/values-night/themes.xml`：`Theme.Helix` 父 `android:Theme.Material.NoActionBar`（深色平台主题，避免 Compose 绘制前的浅色闪现），status/nav 栏 `#FF1C1B1F`（M3 深色 surface）+ `windowLightStatusBar=false`（深栏浅图标），严格对应浅色基线 `values/themes.xml`（`#FFF9F9` + `windowLightStatusBar=true`）；
  - `runtime/cli-app/src/main/res/values-night/themes.xml`：developer 订阅/登录面（native-View 壳）`Theme.Helix.Subscription` 的**窗口/系统栏**同款深色（`colorAccent #D0BCFF`、`#FF1C1B1F`、`windowLightStatusBar`/`windowLightNavigationBar=false`）；其 View 内容色为本轮**残留边界**（见证据）。
- **不新增手动主题选择器**（会把范围扩到共享设置/持久化，超本轮边界）；**不强制改写外部网页配色**；主题与搜索均为应用能力，**无 Agent 工具、无模型请求、无跨会话权限扩展**。
- **具名设备测试** `app/src/androidTest/kotlin/com/helix/app/ui/HelixThemeDeviceTest.kt`（**6 面**；窗口侧读**已解析**平台主题属性，Compose 侧采**真实渲染像素**，均规避 API36 edge-to-edge 把合成状态栏强制透明的误导）：
  1. 状态栏/导航栏/窗口背景亮度 + 浅色状态栏标志 + 窗口/正文 **WCAG AA 4.5 对比度**契约；
  2. **真实渲染的 Compose surface 颜色**：`UiDevice.takeScreenshot()` 取真实合成显示、采中央内容带中位数亮度——夜间必须为深、日间必须为浅（该带是不透明 Compose Scaffold surface，窗口背景不穿透，故为**真正的 Compose 颜色断言**而非窗口读取）；
  3. 活动重建（portrait-locked AVD 上 `recreate`×2，旋转等价）后契约仍成立；
  4. **真实进程重启**：两阶段协议（`recoveryPhase=setup` 写 PID 标记并 `killProcess` → `recoveryPhase=verify` 断言新 PID≠标记 PID 且主题由资源重推，不携带被杀进程的主题）；
  5. 主页面 + 文件/任务/授权/浏览器/设置各目的地可操作且契约仍成立；
  6. 三语言（EN/ZH_CN/SYSTEM）下契约稳定（主题与 locale 正交）。
  大字体以矩阵自设 `font_scale=1.3` 覆盖验收（深色真实生效 API36；API29 该值落在浅色，因深色未生效）。

## 2026-09-20 接续：API29 夜间模式的真实验证

API29 的夜间模式可能被 `mNightModeLocked` 锁定。用 `dumpsys uimode` 核实实际系统模式和锁定状态，再决定测试准备方式。

[AOSP UiModeManagerService](https://android.googlesource.com/platform/frameworks/base/+/3b58eff/services/core/java/com/android/server/UiModeManagerService.java) 在夜间模式锁定时要求 MODIFY_DAY_NIGHT_MODE。runner 现在先保存系统状态，只在锁定的自有测试模拟器上使用 `su 0 cmd uimode night` 设置系统模式；应用没有获得 Root/额外权限，没有注入应用 uiMode 或放宽断言。普通未锁定镜像继续使用 shell cmd。

## 2026-09-20：订阅原生页面的系统主题配色

`SubscriptionScreen` 的背景、卡片、正文、主色、禁用色与 ripple 改为 `values/colors.xml` / `values-night/colors.xml` 资源，不再把深色窗口覆盖为浅色内容。系统栏的 LIGHT_STATUS_BAR / LIGHT_NAVIGATION_BAR 按当前夜间配置设置，修改时保留其余 decor 标志。所有页面继续使用同一原生展示入口，不改登录状态、权限或网络流程；consumer 仍不包含订阅模块。

新增 `SubscriptionThemeDeviceTest`，在真实 `:subscriptions` 页面等待标题可见，然后检查截图内容区匹配的背景/卡片与正文像素。依次覆盖订阅首页、Codex、Claude、Copilot、Grok 和网络设置；不开启 OAuth、账号验证或模型请求。此处只证明原生内容真实配色，不把主题属性读取冒充内容渲染，也不声称已经单独验收六个页面的系统栏图标。

## 2026-09-20：最终主题、对话框与系统栏矩阵

新增 `ThemeDialogDeviceTest`，沿真实文件页面打开共享来源与新建文件夹对话框，检查实际渲染颜色并通过真实按钮关闭，不创建文件。`SubscriptionWindowTheme` 读取六个远端订阅页面的实际 WindowManager 窗口，分别验证状态栏和导航栏 LIGHT 标志随模式变化；不是在主进程读取一份主题属性。订阅截图连续三次、每次间隔 100ms 相同后才用于检查，避免页面切换动画中过渡帧满足同色系像素条件。runner 在关闭模拟器前将合成截图和窗口块归档到各模式的 `rendered-evidence.tar`。

新建文件夹对话框须先进入工作目录并打开操作面板。大字体下 Button 的默认内边距会裁切返回箭头，修正采用零内边距、居中且不附加字体 padding，保持触摸区域和字体大小。
