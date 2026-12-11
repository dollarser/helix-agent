# 有界会话性能对照：夹具与执行准备

范围：[HXA-261](../../completion-records/HXA-261.md)。性能对照使用合成负载，无需调用模型。

## 固定输入与口径

SessionProjectionLoadDeviceTest仅在明确projectionLoad=synthetic-owned-avd且硬件ranchu/goldfish时运行；缺可选profile为skip、错误profile/硬件失败。授权执行必须精确选择此类，并要求非空、零失败、零跳过，不能将未提供profile当设备通过。只创建固定600个合成会话及重会话1000条USER/TEXT，普通正文1024字节，末消息含5个搜索词；不绑定Provider、不发送模型请求、不删除已有数据。固定ID存在时拒绝，应使用fresh自有实例，不能清日常库。

各5次：目录刷新从一次新标题写入开始，直到600个合成行及当次标题投影、Compose空闲；会话先稳定导航并关闭旧选择，再从openSession到1000条完整消息投影、Compose空闲，断言首尾ID；搜索包括原200ms debounce，逐词等待正确message命中且无其他会话命中。原搜索默认500候选/256KiB上限不变，验证最近消息标记，不要求所有历史正文都扫描。不是只等待旧缓存数量；完整投影不等于Lazy列表全部行渲染。30秒是有界功能等待，不是产品时延阈值。

JSON仅含固定计数与三组5次毫秒耗时；collector拒绝空/缺失/负数/非整数或错误计数。随后采集定向gfxinfo/meminfo，以及5次真实主进程SIGKILL和am start -W；检查Status ok、LaunchState COLD、PID变化及TotalTime，热启动/缺时长拒绝。每个ADB动作前核对owner PID/serial/AVD，只操作允许的Helix包，无force-stop、清数据、安全权限修改或持久访问设置；稳定runner冻结SHA并finally关闭自有进程。

参考[Android启动时间](https://developer.android.com/topic/performance/issues/launch-time)及[dumpsys](https://developer.android.com/tools/dumpsys)，复用现有ADB和runner，不引入新框架。debug模拟器、Compose轮询/导航、写入/文件读取、JIT/OS缓存影响结果；am start -W是首次显示，不是fully-drawn、磁盘冷缓存或真实手机体验。原始gfxinfo/meminfo不直接证明整体内存泄漏或帧率改善。

## 执行步骤：仅本轮Owner明确要求后

先核对没有在途设备任务，选同一API36 arm64 AVD/4GiB，依次运行Consumer/Developer基线及候选四个fresh只读实例，不借用/关闭日常实例。基线可选HXA-256冻结APK，以原artifacts.json核对路径/SHA，不作为release来源。旧App与当前Test仅验证这两个精确类的公共接口兼容；不兼容则报告失败、准备匹配测试制品，不计作性能退化。

Developer候选示例（未执行；替换授权AVD、空闲端口及fresh输出）：

```sh
FIXTURE_PACKAGE=com.helix.agent.developer python3 scripts/with-host-slot.py -- \
  python3 scripts/run-owned-emulator.py \
  --avd YOUR_AUTHORIZED_INACTIVE_API36_AVD --port 5680 --memory-mb 4096 --raw-results \
  --apk app/build/outputs/apk/developer/debug/app-developer-debug.apk \
  --test-apk app/build/outputs/apk/androidTest/developer/debug/app-developer-debug-androidTest.apk \
  --runner com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner \
  --classes com.helix.app.ui.PinyinComposerDeviceTest,com.helix.app.chat.SessionProjectionLoadDeviceTest \
  --instrument-arg projectionLoad=synthetic-owned-avd --timeout 360 \
  --after-script scripts/debug/2026-10-10/projection-load-after.py \
  --output build/debug/2026-10-10/projection-developer-candidate-unique
```

Consumer对应consumer制品及com.helix.agent.test runner、FIXTURE_PACKAGE=com.helix.agent，另一授权空闲端口/fresh输出。基线只替换明确冻结的--apk，硬件/输入/采样/Test SHA一致。保留owner/artifacts/closed、原JUnit/进程/测量，报告失败/跳过；每渠道各项5个原值、median/范围，不合并渠道或删除失败。原PinyinComposer验证实际候选/中文commit，稳定runner应用键盘与IME偏好。

HXA-259页面补验可另选同渠道原ProjectLifecycleUiDeviceTest、ProjectSessionsUiDeviceTest、ProviderSettingsFormDeviceTest、ProviderContextRecoveryDeviceTest、ProviderModelSelectionFeedbackDeviceTest、GroupedNavigationDeviceTest及PinyinComposer，先核对渠道前提。完整取消/恢复/并发、其他IME/OEM/长稳及真实模型故障矩阵为独立边界；真机黑屏仍需实体设备与日志。
导航与关闭完成后才开始计时，保留全部五个样本及首尾完整性断言。
