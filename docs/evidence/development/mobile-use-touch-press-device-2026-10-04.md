# Mobile Use 模拟短按：模拟器验证

生产短按请求为 60–120 ms。Android 调度可能延长实际事件时间，设备断言使用 60–250 ms 容差。

- 授权范围或页面切换后，等待两次相同 generation 的观察再派发，保留 UNKNOWN 和拒绝断言。

```bash
./gradlew :app:assembleDeveloperDebugAndroidTest --max-workers=2
python3 scripts/debug/2026-10-04/run-touch-press-device.py --serial emulator-5554 --backend shizuku
python3 scripts/debug/2026-10-04/run-touch-press-device.py --serial emulator-5572 --backend root
./gradlew spotlessCheck detekt --max-workers=2
bash scripts/check-docs.sh
git diff --check
```

独立测试 APK 用 Activity 字段记录触摸次数，避免引入额外 Kotlin runtime。夹具预留标题栏空间，等待首次满足条件后立即返回，不重试点击。
