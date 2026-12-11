# 页面迁移与连续压缩的运行方法

以下Developer模型命令为本轮完整入口；重复时须使用新的输出目录及空闲端口，并重新核对制品SHA，不能覆盖原证据。页面回归用同一入口，去掉reverse/context参数，按渠道替换App/Test/runner和端口，将classes改为`com.helix.app.ui.PinyinComposerDeviceTest,com.helix.app.ui.ProjectLifecycleUiDeviceTest,com.helix.app.ui.ProjectSessionsUiDeviceTest,com.helix.app.ui.ProviderSettingsFormDeviceTest,com.helix.app.ui.ProviderContextRecoveryDeviceTest,com.helix.app.ui.ProviderModelSelectionFeedbackDeviceTest,com.helix.app.ui.GroupedNavigationDeviceTest`，timeout为900。

```sh
python3 scripts/with-host-slot.py -- python3 scripts/run-owned-emulator.py \
  --avd Helix_Main_Verify_API36 --port 5680 --memory-mb 4096 --raw-results \
  --apk "$APP_APK" \
  --test-apk "$TEST_APK" \
  --runner com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner \
  --classes com.helix.app.ui.PinyinComposerDeviceTest,com.helix.app.ui.LiveContextCompactionDeviceTest \
  --reverse-port 30008 --instrument-arg contextPort=30008 \
  --instrument-arg contextModel=Qwen3.8-27B --timeout 1200 \
  --output "$NEW_OUTPUT_DIR"
```
