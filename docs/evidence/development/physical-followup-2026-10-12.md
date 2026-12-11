# Android 14 UiAutomation 注册约束

Android14 [UiAutomationManager源码](https://android.googlesource.com/platform/frameworks/base/+/android-14.0.0_r1/services/accessibility/java/com/android/server/accessibility/UiAutomationManager.java)核实同一UIAutomation服务重复注册会拒绝。系统自动化测试和独立探针应分别取得 UiAutomation，避免同一服务重复注册。
