# 本机验证缺口进展

更新时间：2026-09-05

本文记录 `codex/verification-gaps` 对可在本机完成的补充验证；不是 HXA 完成记录，
不修改 `docs/development/status.md`，也不把模拟器、结构性或本地服务证据写成物理真机或发布证据。
复现命令：

```sh
ANDROID_SERIAL=emulator-5570 ./gradlew \
  :tools:root:connectedDebugAndroidTest \
  :app:connectedConsumerDebugAndroidTest \
  :app:connectedDeveloperDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.notClass=com.helix.app.provider.SglangUiSmokeTest \
  --no-daemon --max-workers=2 --no-configuration-cache
```

## ABI 与宿主

SDK 提供 API 34/35 x86_64 镜像。主 APK 包含 x86_64 的 libquickjs.so 和 libandroidx.graphics.path.so。PRoot loader 的 ABI、来宾资产以及宿主能否运行该镜像需独立确认。

## 16 KiB 页环境与取消竞态

`send` 登记非终态 Turn 后，Stop 可能在协程进入 `runTurn` 的 try/catch 之前取消 Job，使终态无法持久化。修复使用 `CoroutineStart.UNDISPATCHED` 先进入受保护的 `startGate.await()`，再发布。mid-stream 测试等待 wire 打开且首个 delta 已显示。

## PRoot 生命周期与资产可重复性

锁定 Alpine 资产使用 `https://mirrors.aliyun.com/alpine` 作为默认镜像，`ALPINE_MIRROR` 用于诊断覆盖。以锁定 raw tar 摘要校验重建结果。
