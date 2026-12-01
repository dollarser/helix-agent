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

- `python3 -m unittest discover -s scripts/tests -p test_summarize_android_tests.py`：6项通过，覆盖根suite/wrapper、失败和skip、空结果、计数矛盾、重复case。
- `scripts/run-android-test-attempt.py`：必须显式传serial、单一connectedAndroidTest task、新output，可选class。每次保留完整Gradle日志、新鲜XML副本及SHA-256，避免重跑覆盖。已知opt-in仍输出INCOMPLETE并保留case身份；调用者复核预期skip后报告已执行范围，不把skip写成通过。
- `JAVA_HOME=JDK17 ./gradlew :feature:browser:assembleDebugAndroidTest :app:lintConsumerDebug :app:lintDeveloperDebug :app:assembleConsumerDebug :app:assembleConsumerDebugAndroidTest --max-workers=1`：通过；两flavor各0 errors/0 warnings/5 hints。
- `JAVA_HOME=JDK17 ./gradlew spotlessApply :feature:browser:assembleDebugAndroidTest :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest detekt --max-workers=1`：通过；Consumer336项、Developer360项，各4项既有条件skip，零failure/error。

原始验收证据位于隔离工作区的 `build/ev-repair/`。

这两个脚本仅修短测结果归档/判断，不是完整长稳runner，不宣称实现APK安装身份校验、72设备小时或EV-00～12验收。正式长稳仍需先按计划补齐夹具、冻结产物和pilot。

决策记录：不适用；不改变ADR-PLATFORM-002、生产浏览器生命周期、权限、依赖或外部协议。

最终设备验收：专用API29/WebView91与API36/WebView133各三次Autofill单例通过；完整浏览器各38项=36通过、2既有opt-in跳过、零失败；两API的ConversationComposer/ModeLayout/FilesScreen/MainActivity组合各11项通过、零skip。短测runner完整套件结果保留INCOMPLETE及精确skip身份，不伪造38项执行通过。

## Residual risk

本轮是短时修复与回归；系统JNI/Binder根因、长稳、真机和外部账号仍开放。通用短测runner不提供完整的长稳安装身份或系统设置恢复契约，取消/超时后须核实设备未有遗留测试，再启动下一轮。

## Related records

- [HXA-160](../completion-records/HXA-160.md)
- [模拟器总计划](../evidence/development/verification-plans/emulator-verification-master-plan-2026-09-09.md)
- [浏览器专项](../evidence/development/verification-plans/browser-autofill-soak-plan-2026-09-09.md)
