# Helix 模拟器全量设备测试问题记录（2026-10-01）

> `HELIX_SWEEP_WORKTREE` 需指向独立测试工作树，不能指向主 checkout。

> 历史个人分析笔记，现由 [reviews 索引](../README.md)留存；不是当前规范或验收结论。

## 一、测试范围与方法

| 项 | 值 |
| --- | --- |
| worktree | `${HELIX_SWEEP_WORKTREE}`（`git worktree add --detach`，HEAD `05e91003`） |
| 变体 | `consumer`（主扫）、`developer`（对照复验） |
| 分批 | Compose UI 类与 `@Test≥8` 的重类**逐类独占**，纯逻辑类 6 个一组 |
| 复位 | 每批前 `pm clear com.helix.agent`（Room v1 baseline，无 destructive fallback，不清必假崩） |
| 执行 | `am instrument -w -r -e class ...`，按设备实况逐批解析 `INSTRUMENTATION_STATUS_CODE` |

> 构建前准备未跟踪的 PRoot 资产和 loader，并核对 rootfs tar 与 `runtime-lock.json` 的 SHA-256。

## 二、问题分类

### A 类｜需要专用多阶段宿主驱动器

这些测试自身要求「宿主起 fixture → 杀进程 → 新进程校验」的多阶段驱动，裸 `am instrument` 必然失败，报错本身就是这个契约：

| 类 | 驱动要求 |
| --- | --- |
| `chat.SessionInputProcessRecoveryDeviceTest` | seed 后向 verify 阶段提供 `files/session-input-process-fixture.json` |
| `connector.ConnectorInstallRecoveryDeviceTest` | 同上，缺 `connector-install-recovery-fixture.txt` |
| `export.SessionExportRecoveryDeviceTest` | 显式抛 `Use the two-phase owned runner` |
| `ui.SharedStorageDeviceTest` | 显式抛 `Use the mandatory host storage phases` / `Run the host-controlled granted and revoked phases` |
| `ui.ManualSharedFileDeviceTest` | 同上（`MANAGE_EXTERNAL_STORAGE` 变更会杀 instrumentation） |
| `chat.MemoryProcessRecoveryDeviceTest` | 缺 `no_backup/recovery-device-pid` |
| `files.WorkspaceBackupRecoveryDeviceTest` | 同上 |
| `localmodel.ModelPublicationRecoveryDeviceTest` | 同上 |
| `localmodel.FirstSuccessJourneyDeviceTest` | 缺 `no_backup/p4-first-success.properties` |
| `chat.ComposerProcessRecoveryDeviceTest` | 需 pid 文件驱动的多阶段 |
| `chat.WorkspaceProcessRecoveryDeviceTest` | 同上 |
| `ui.MessageEditRecoveryDeviceTest` | 先准备修订记录，再执行 `verifyRevisionRecovery` |

**结论**：不计入缺陷。要覆盖这些场景必须走 `scripts/run-*-process-kill.py` 一类的宿主驱动，或补一个通用的两阶段 runner。**建议**：在 `verification-matrix` 里把这些类明确标注为 "host-driver required"，避免后续再被当成失败重跑。

### B 类｜断言与契约漂移

**已定位的三个具体根因：**

1. **`MainActivityTest` 引用 HXA-226 已移除的标签**
   `drawer-search-conversations`、`drawer-recent` 在 `app/src/main` 中**已无任何产出**（`GroupedNavigation.kt` 现有 `drawer-new-conversation` / `drawer-current-conversation` / `drawer-all-conversations`）；同仓的 `GroupedNavigationDeviceTest`、`HierarchicalNavigationDeviceTest` 已经改为断言这两个标签**不存在**，只有 `MainActivityTest` 没跟上。

2. **`IaAuthorityDeviceTest` 断言了 consumer 渠道不存在的分组**
   `DefaultAppContainer.kt:214` → `managedAccountsEnabled = SubscriptionProviderModule.providerIds.isNotEmpty()`；consumer 的 `SubscriptionProviderModule` 不覆写 `providerIds`（接口默认 `emptyList()`）→ `ProviderChannelPolicy.groups(false)` 不含 `MANAGED_ACCOUNT` → 该分组按钮**在 consumer 下根本不渲染**。测试按 developer 的界面写死了断言。

3. **`ProviderModelDiscoveryUiTest` 的匹配器与「模型管理搬到对话框」不符**
   辅助函数 `editableProviderTag(tag)`（`AppUiTestSupport.kt:89`）要求节点有祖先 `provider-row` 且该祖先含 `provider-edit`。但 2026-09-30 的 Provider 模型管理统一后，模型区已移入 `ProviderModelsDialog`（`ProviderScreen.kt:87-93`，入口是行内按钮 `provider-manage-models-${row.id}`），不再是 `provider-row` 的后代 → 匹配必然失败。标签本身（`provider-models-section` / `provider-models-filter` / `provider-model-chip-N`）在 `ProviderModelsSection.kt` 中仍然存在，只是渲染位置变了。

生产结算路径见 `ChatToolSettlement.kt:180`（`settleExecutionFailed`）与 `:234`（`persistPreDispatchDenied`）。在 fixture 里把 `ToolDispatchOutcome` 的 `detail` 打出来（目前测试只断言状态、不打印原因），即可区分是「工具未注册/被策略拒绝」还是「执行体抛错」。

### C 类｜Compose 时序与交互

串行复跑时结果漂移只能说明不稳定，归因为 CPU 争用需要对照。

### 专用用例的执行条件

- 需 developer 车道：`ExtensionJourneyDeviceTest`（loopback MCP）
- 需真实账号/模型/外部样本：`SkillCreatorModelDeviceTest`、`SkillInstallerModelDeviceTest`、`ConnectorExternalDeviceTest`、`ConnectorSuppliedArchiveDeviceTest`、`WorkBuddySuppliedArchiveDeviceTest`、`LocalModelRealTaskDeviceTest`、`GoalRealModelUiDeviceTest`、`LiveContextCompactionDeviceTest`
- 需宿主长稳/探针：`ContinuousAppResourceDeviceTest`、`DescriptorPhaseProbeDeviceTest`、`ProcessDeathEvidenceDeviceTest`
- 需专用 kill runner：`FilePublishProcessKillDeviceTest`、`ModelStreamProcessKillDeviceTest`
- 需物理/屏幕条件：`PhysicalBackgroundRecoveryDeviceTest`
- 其他：`LocalModelInstallDeviceTest`、`LocalModelLifecycleDeviceTest`、`CapabilityReadinessDeviceTest`、`GitReleaseFixtureDeviceTest`

## 三、工作树中的断言修复

### 修复 1：`app/src/androidTest/kotlin/com/helix/app/MainActivityTest.kt`

```diff
         composeRule.onNodeWithTag("drawer-new-conversation").assertIsDisplayed()
-        composeRule.onNodeWithTag("drawer-search-conversations").assertIsDisplayed()
-        composeRule.onNodeWithTag("drawer-current-conversation").assertIsDisplayed()
-        composeRule.onNodeWithTag("drawer-recent").assertIsDisplayed()
         composeRule.onNodeWithTag("drawer-all-conversations").assertIsDisplayed()
+        // HXA-226 collapsed the drawer to the conversation-first surface: the legacy
+        // search/recent entries are gone, not merely hidden (same contract asserted by
+        // GroupedNavigationDeviceTest and HierarchicalNavigationDeviceTest).
+        composeRule.onNodeWithTag("drawer-search-conversations").assertDoesNotExist()
+        composeRule.onNodeWithTag("drawer-recent").assertDoesNotExist()
         composeRule.onNodeWithTag("navigation-sessions").assertDoesNotExist()
```

### 修复 2：`app/src/androidTest/kotlin/com/helix/app/ui/IaAuthorityDeviceTest.kt`

```diff
         compose.onNodeWithTag("provider-group-ON_DEVICE_ASSET").assertIsDisplayed()
-        compose.onNodeWithTag("provider-group-MANAGED_ACCOUNT").assertIsDisplayed()
+        // The managed-account group is Advanced/developer-only: Consumer registers no
+        // subscription transport, so the group must be absent rather than merely empty.
+        // Assert the real channel boundary instead of hard-coding one flavor's surface.
+        val managedGroups =
+            com.helix.app.provider.ProviderChannelPolicy.groups(
+                com.helix.app.provider.SubscriptionProviderModule.providerIds.isNotEmpty(),
+            )
+        if (com.hilex.core.model.ProviderProvisioningKind.MANAGED_ACCOUNT in managedGroups) {
+            compose.onNodeWithTag("provider-group-MANAGED_ACCOUNT").assertIsDisplayed()
+        } else {
+            compose.onNodeWithTag("provider-group-MANAGED_ACCOUNT").assertDoesNotExist()
+        }
```

两处都改为**按生产策略断言**，比原来更强：consumer 下显式断言该分组不存在。

> 这是当时仅在 worktree 内的修复记录。后续引用时先核对当前源码与 HXA-241，不直接重复应用旧 diff。

## 四、建议的下一步（按性价比排序）

1. **给 `COMPLETED→FAILED` 簇加诊断**：在 `AttachmentE2eDeviceTest.verifyRepeatedWireId` 断言前打印 `toolResults` 的 `detail`/`errorCode`。
2. **修 `ProviderModelDiscoveryUiTest`**：先点 `provider-manage-models-${row.id}` 打开对话框，再改用不带 `provider-row` 祖先约束的 `onNodeWithTag` 匹配。
3. **`GoalModelCancellationDeviceTest` 的 `CANCELLED→PAUSED`**：像 Goal 暂停/取消的语义在 HXA-232 期间被改过，需要对着 `ADR-GOAL` 确认哪个是当前契约。
4. **把 A 类 12 个类登记为 host-driver required**，别再当失败重跑。
5. **C 类抖动**：串行单模拟器复跑确认；若仍抖动再查。

## 五、复现命令

```bash
export JAVA_HOME="${JAVA_HOME:?Set JAVA_HOME to the JDK 17 installation}"
export ANDROID_HOME="${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK installation}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"

# 构建（worktree 内）
cd "${HELIX_SWEEP_WORKTREE:?Set the isolated test worktree path}"
./gradlew :app:assembleConsumerDebug :app:assembleConsumerDebugAndroidTest --offline

# 起模拟器（必须作为后台任务主体，不要 nohup）
"$ANDROID_HOME/emulator/emulator" -avd Helix_API_36 -no-window -no-audio \
  -no-boot-anim -no-snapshot -gpu swiftshader_indirect -port 5554

# 每次跑之前必清数据（Room v1 baseline 无 destructive fallback）
adb -s emulator-5554 shell pm clear com.helix.agent
adb -s emulator-5554 install -r -t app/build/outputs/apk/consumer/debug/app-consumer-debug.apk
adb -s emulator-5554 install -r -t app/build/outputs/apk/androidTest/consumer/debug/app-consumer-debug-androidTest.apk

# 单类
adb -s emulator-5554 shell am instrument -w \
  -e class com.helix.app.chat.AttachmentE2eDeviceTest \
  com.helix.agent.test/com.helix.app.HelixAndroidJUnitRunner
```
