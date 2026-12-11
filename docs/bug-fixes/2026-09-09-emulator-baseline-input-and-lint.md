# Bug Fix: Compose 窗口尺寸读取与双渠道 lint

Status: fixed
Date: 2026-09-09
Related HXA: HXA-160, HXA-147
Affected modules: app UI, browser androidTest, host test scripts

日期：2026-09-09。本修复由所有者根据EV-01报告明确授权；在隔离工作区与专用AVD执行，避免覆盖另一执行者的浏览器诊断。

## Problem

两处 App 布局读取 `Configuration.screenHeightDp`，两个渠道的 App lint 均报错。

## Impact

窗口尺寸读取阻断 App 布局质量门禁。

## Root cause

布局直接依赖 Configuration 屏幕高度。HXA-160 曾执行的根级 lintDebug 没有覆盖 App 的 flavor lint 任务。

## Fix and invariants

从 `LocalWindowInfo` 读取当前窗口高度，通过 `LocalDensity` 转换为 dp，保留原有 640dp 和 fontScale 判定。

## Alternatives considered

保留 lint 检查和原有布局阈值，分别运行两个渠道的 App lint。

## Regression verification

`test_summarize_android_tests.py` 覆盖根 suite/wrapper、失败和 skip、空结果、计数矛盾和重复 case。`scripts/run-android-test-attempt.py` 接收显式 serial、单一 connectedAndroidTest task、新输出目录和可选 class，归档新鲜 XML 与 SHA-256。核对 opt-in 跳过的 case 身份，保留 INCOMPLETE。对照 API 29/WebView 91 与 API 36/WebView 133 的 Autofill 单例，再运行浏览器和输入界面组合检查。

- `python3 -m unittest discover -s scripts/tests -p test_summarize_android_tests.py`
- `JAVA_HOME=JDK17 ./gradlew :feature:browser:assembleDebugAndroidTest :app:lintConsumerDebug :app:lintDeveloperDebug :app:assembleConsumerDebug :app:assembleConsumerDebugAndroidTest --max-workers=1`
- `JAVA_HOME=JDK17 ./gradlew spotlessApply :feature:browser:assembleDebugAndroidTest :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest detekt --max-workers=1`

## Residual risk

本轮是短时修复与回归；系统JNI/Binder根因、长稳、真机和外部账号仍开放。通用短测runner不提供完整的长稳安装身份或系统设置恢复契约，取消/超时后须核实设备未有遗留测试，再启动下一轮。

## Related records

- [HXA-160](../completion-records/HXA-160.md)
- [模拟器总计划](../evidence/development/verification-plans/emulator-verification-master-plan-2026-09-09.md)
- [浏览器专项](../evidence/development/verification-plans/browser-autofill-soak-plan-2026-09-09.md)
