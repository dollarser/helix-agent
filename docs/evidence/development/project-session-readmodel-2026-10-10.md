# 项目会话实时读模型验收（2026-10-10）

## 缺陷与实现

原页面以成员集合/加入模式触发一次性 `SessionEntity` 读取。成员不变时，其他入口重命名、归档/恢复会话不会刷新；加入页也不会看到新候选。可复现步骤：进入项目会话页，保持成员集合，从另一个入口重命名或归档成员；原页面保留旧标题/状态。

现在 DAO 的 Room Flow 仅查询 ID、标题和归档标记，ProjectService 转成应用读模型，页面按生命周期订阅。加载、读取失败、成功空列表分别显示；读取失败可重新订阅，取消/致命错误不转为普通失败。项目切换和归档清理临时加入状态，归属转移、活动 Turn 拒绝和目录保护保持原事务 owner。

参考 [Android 官方 UDF/生命周期](https://developer.android.com/topic/architecture/recommendations)、[OpenCode Client 边界](https://raw.githubusercontent.com/anomalyco/opencode/dev/AGENTS.md)、[RikkaHub 页面 Flow](https://raw.githubusercontent.com/rikkahub/rikkahub/master/app/src/main/java/me/rerere/rikkahub/service/ConversationSessionManager.kt)。只采纳分层/订阅原则，不复制参考代码、引入框架或用进程 Map 取代 Room。

稳定复跑入口为 `scripts/run-owned-emulator.py`，须按当前 [AGENTS.md](../../../AGENTS.md#verification-and-device-authorization) 的项目模拟器预授权范围使用自有实例及空闲端口；`--classes` 选择 `com.helix.app.projects.ProjectServiceDeviceTest,com.helix.app.ui.ProjectLifecycleUiDeviceTest,com.helix.app.ui.ProjectSessionsUiDeviceTest,com.helix.app.ui.PinyinComposerDeviceTest`，consumer runner=`com.helix.agent.test/com.helix.app.HelixAndroidJUnitRunner`，developer runner=`com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner`，相应 Debug APK/AndroidTest APK、API36自有AVD、`--timeout 600 --memory-mb 4096`。Consumer 本次7项主套件加同一自有进程 after-script 的1项拼音；Developer已直接用上述四类验证8项聚合入口。语言未配置时先在自有实例准备拼音，不借用日常实例或将缺条件计为 pass。
