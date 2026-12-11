# HXA-191 深色主题切片证据：统一跟随系统主题与四象限设备验收（2026-09-18）

本切片涉及 HXA-191 跟随系统的深色主题与系统栏。

## 本轮交付（实现，非既有证据）

1. **Compose 侧显式接线（复审退回的核心缺陷，本轮新增）**
   - `app/src/main/kotlin/com/helix/app/Theme.kt`（新）：`HelixTheme` 用 `isSystemInDarkTheme()` 显式选 `darkColorScheme()`/`lightColorScheme()`。material3 1.4 的 `MaterialTheme` composable **不读**系统夜间模式——裸 `MaterialTheme {}` 落到静态 `LocalColorScheme` 默认 `lightColorScheme()`（固定浅色）；已对照 material3 1.4.0 字节核验：无任何 material3 类引用 `isSystemInDarkTheme`/`uiMode`。
   - `app/src/main/kotlin/com/helix/app/MainActivity.kt`：`HelixApp` 的两个组合根（首启提示 + 主壳）由 `MaterialTheme {}` 改为 `HelixTheme {}`。对话框为树内 M3 `AlertDialog`，随这两个根一起翻转，未改任何扩展组件。
2. **`values-night` 平台主题（窗口侧）**
   - `app/src/main/res/values-night/themes.xml`：`Theme.Helix` 父 `android:Theme.Material.NoActionBar`（深色平台主题 → 深色窗口背景，避免 Compose 绘制前浅色闪现）；`statusBarColor`/`navigationBarColor` = `#FF1C1B1F`（M3 深色 surface）、`windowLightStatusBar=false`（深栏浅图标）。与浅色基线 `values/themes.xml`（`Theme.Material.Light.NoActionBar`、`#FFF9F9`、`windowLightStatusBar=true`）**逐项对应**；`windowLightNavigationBar` 沿用平台默认（false=浅图标），镜像浅色主题做法。

3. **具名设备测试 `app/src/androidTest/kotlin/com/helix/app/ui/HelixThemeDeviceTest.kt`（6 面）**——窗口侧读**已解析**平台主题属性（`obtainStyledAttributes`），Compose 侧采**真实渲染像素**（`UiDevice.takeScreenshot`），均**不**读裸 `dumpsys statusBarColor`（API 36 edge-to-edge 会强制合成状态栏透明，裸读会误导）：
   - `systemBarsAndThemeFollowCurrentSystemMode`：状态栏/导航栏/窗口背景亮度带 + 浅色状态栏标志 + 窗口/正文 **WCAG AA 4.5 对比度**契约，随真实系统夜间模式翻转；
   - `composeSurfaceColorMatchesCurrentSystemMode`：**真实渲染的 Compose surface 颜色**——采中央内容带中位数亮度，夜间必须为深（<0.4）、日间必须为浅（>0.6）；该带是不透明 Compose Scaffold surface（窗口背景不穿透），故为**真正的 Compose 颜色断言**而非窗口读取；
   - `themeSurvivesActivityRebuild`：portrait-locked AVD 上 `recreate`×2（旋转等价）后契约仍成立；
   - `themeRestoredAfterRealProcessRestart`：**真实进程重启**两阶段（`recoveryPhase=setup` 写 `no_backup/theme-recovery-pid` 并 `killProcess` → `recoveryPhase=verify` 断言新 `Process.myPid()`≠标记 PID，且主题由资源重推、不携带被杀进程主题）；
   - `shellDestinationsOperableInCurrentMode`：主页面 + 文件/任务/授权/浏览器/设置 5 目的地可导航、可交互，且契约仍成立；
   - `themeStableAcrossAppLanguages`：EN / ZH_CN / SYSTEM 三语言下契约稳定（主题与 locale 正交；`persistChoiceOnly` 记录选择、不做异步 `setApplicationLocales` 推送，避免 HXA-069 选择器中途 flake）。
   - 深色象限以 `font_scale=1.3` 覆盖「大字体」验收（`luminance`/`contrast`/`medianLuminance` 为共享颜色助手；`saveSurfaceEvidence` 落 `cacheDir/hxa191-theme/compose-surface-<mode>.png` 供在设备取证）。

- **不新增手动主题选择器**：本版本以「跟随系统」为完整方案；新增手动选择器会把范围扩到共享设置 UI 与持久化（超本轮边界）。若日后引入用户主题选择器，须在此窗口侧 `values-night` 之上叠加显式覆盖并补持久化与设备回归。
- **不强制改写外部网页配色**：浏览器目的地只验证其在当前主题下**可操作**，不改写被加载网页的颜色（超范围）。
- **对话框覆盖方式**：对话框是**树内** M3 `AlertDialog`，随 `HelixTheme` 的两个组合根一起翻转（显式接线，非「M3 默认跟随系统」）；具名测试**未单独**对某对话框做在设备断言（`composeSurfaceColorMatchesCurrentSystemMode` 的整壳 surface 颜色断言已覆盖对话框所展示的同一 Compose 根，属可接受的次要缺口，非缺陷）。

## 复现入口

```bash
# 一次性跑完整回归：四象限主题矩阵 + 四象限会话搜索回归（均经 with-host-slot.py 串行）
bash scripts/debug/2026-09-18/run-191-full-regression.sh
# 单独四象限主题矩阵 / 单象限
bash scripts/debug/2026-09-18/run-191-theme-matrix.sh                     # 四象限
bash scripts/debug/2026-09-18/run-191-theme-matrix.sh consumer 36 5700    # 单象限
# 门禁（--source 无需 host-slot，无 Gradle）
./gradlew spotlessCheck detekt test                 # 经 with-host-slot.py
bash scripts/check-all.sh --artifacts               # 经 with-host-slot.py
bash scripts/check-all.sh --source                  # 无构建，直接跑
git diff --check
```
