# 真机无障碍观察失效：定位、修复与回归

日期：2026-10-12。Owner授权修复同一OnePlus/API34的无障碍输入后连续TARGET_CHANGED，并使用现有本机Qwen合成表单回归。沿用已批准的临时无障碍、悬浮窗及已有Root范围；没有新增权限、安装Shizuku、操作真实账号或再次重建数据库。代码提交 `78afcad3`；APK在提交前从包含这些改动的工作树编译，不是发布包。

## 原因与失败对照

直接无障碍端口的中文输入及后续观察正常。进入实际Dispatcher及运行中悬浮窗包装后，隐藏浮窗并等待两帧，仍会收到延迟窗口层级事件。日志记录后台Helix窗口 `TYPE_WINDOWS_CHANGED=4194304`、`WINDOWS_CHANGE_LAYER=16`，活动合成表单窗口未变，generation在遍历期间增加。例如事件窗口729、活动窗口735、generation135；随后捕获135与当前136不匹配。自有浮窗事件另有正确own标记，不能归因于所有浮窗都未识别。

安全拒绝正确，遍历完成的节点已经过期。原实现直接把过期读数交给模型，下一次调用又隐藏浮窗，引发新的层级事件，容易反复TARGET_CHANGED。两帧渲染完成不能保证无障碍事件队列稳定。

## 修复与参考

只对遍历期间失效的只读观察最多重新采集三次：清除过期token，再从当前节点树重新读取。每次前后检查同一服务、原自动化会话、范围及系统设置授权；真实工具还检查原Conversation授权、取消及deadline。锁屏或会话失效退出，最终保留generation检查。敏感界面、范围拒绝、无服务等原始失败不重试；事件风暴仍返回TARGET_CHANGED，不发布过期节点。点击/输入没有自动重放，不跨后端恢复未知结果。

保留所有窗口事件失效逻辑，不忽略后台窗口/层级事件；没有新增主线程节点查询、框架或执行域。Root路径不修改，黑屏结算保持关闭。

参考[Android AccessibilityEvent](https://developer.android.com/reference/android/view/accessibility/AccessibilityEvent)的窗口层级定义及[AccessibilityNodeInfo](https://developer.android.com/reference/android/view/accessibility/AccessibilityNodeInfo)的更新/失效语义，对照[agent-device inspect-act-verify](https://github.com/callstack/agent-device)及[移动端示例](https://www.callstack.com/blog/agent-device-ai-native-mobile-automation-for-ios-android)。采用新观察及独立核验原则，独立实现，不沿用缓存坐标或复制竞品代码。读取日期2026-10-12；竞品原则不是本机原因的证明，原因来自真实日志对照。

主机命令：`ORG_GRADLE_PROJECT_includeSpikes=true ./gradlew --no-daemon --offline test spotlessCheck detekt :app:lintConsumerDebug :app:lintDeveloperDebug :app:assembleConsumerDebug :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest` 及 `./scripts/check-all.sh --source`。

实体命令始终显式指定唯一OnePlus。以下serial为占位符：

```sh
adb -s "$ONEPLUS_SERIAL" shell am instrument -w -r \
  -e class com.helix.app.eval.AccessibilityInputObservationDeviceTest \
  -e helixAccessibilityInput true \
  com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner
adb -s "$ONEPLUS_SERIAL" shell am instrument -w -r \
  -e class com.helix.app.plugin.ProgressiveSkillModelDeviceTest#mobileSyntheticForm \
  -e pluginSkillPort 30008 -e pluginSkillModel Qwen3.8-27B \
  com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner
```

第二条默认accessibility；复跑按当前 [AGENTS.md](../../../AGENTS.md#verification-and-device-authorization) 核对真机当轮授权与已配置模型服务的实际授权范围，不从历史命令推定目标或账号可用。完整instrumentation状态经原严格解析器核实，不根据shell退出或单独OK字样判通过。
