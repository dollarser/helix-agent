# HXA-226 导航、布局与无障碍验证

## 导航与管理入口

- 断言 Drawer 一级不包含旧 Capabilities、Readiness、Permissions、Audit 路由标签。
- 在 320dp 和 412dp 下检查 Sessions、Work、Configure、Settings 四组入口。
- 主页面以 Drawer 导航，二级页面通过 Back 返回。`ConversationTopBarDeviceTest` 检查二级路由。

- Models 拥有完整 Provider 管理（`provider-add` 可达）；Extensions 拥有 Skill/Connector 管理（`connector-import` 可达）；Setup 可进入 Readiness / Capabilities / Runtime（三个 `setup-open-*` 均可达）。
- Settings landing **无**任何完整功能的重复入口。

- 按能力检查管理按钮的目标：
  `notifications`/`calendar`/`accessibility` → `settings/permissions/system`；`root` → `settings/permissions`（Permissions & safety）；`runtime` → `setup/runtime`；`mcp` → `Extensions`。

- 二级页面的返回按钮有 48dp 触控区域和 `common_back` 无障碍说明。
- `chat-turn-progress` 使用 `LiveRegionMode.Polite`。实际 TalkBack 播报与手势顺序须用读屏器核验。

- 窄屏的 options row 可横向滚动。`ConversationComposerDeviceTest` 滚动到 `chat-model-menu` 后检查选项可见，同时覆盖长模型名、大字体、空闲 Send 和运行中 Stop 与 Queue/Steer 共存。

## 按类验证

使用匹配渠道的应用与 AndroidTest APK。Developer 的 Readiness → Runtime 路径还需要构建时校验的 PRoot 资产。对已经安装这两个 APK 的独占模拟器，从项目根目录执行以下示例。每次 instrumentation 选择一个类，避免多个 Compose UI 类相互影响。

```bash
adb -s "${ANDROID_SERIAL:?请指定已核实的模拟器序列号}" shell am instrument -w \
  -e class com.hilex.app.ui.ConversationTopBarDeviceTest \
  com.hilex.agent.test/com.hilex.app.HelixAndroidJUnitRunner
```

示例针对 consumer；developer 使用 `com.hilex.agent.pro.test`。在窄屏、常规宽度、大字体和横屏下检查触控区域、选项可达性与系统栏遮挡。用无障碍树核对控件标签，再用 TalkBack 手势检查实际焦点顺序。

## 取消瞬态

- **现状**：`ChatStopProgressDeviceTest.verifyStop` 只断言**终止态**（`chat-stop` `assertDoesNotExist`、`chat-turn-progress` 等于 `chat_cancelled`）。CANCELLING 期间「Stop 仍渲染但 `enabled=false`」这一行为（`ConversationComposer.kt:162-170`）**没有任何设备断言**。
- **改法**：在 `ChatStopProgressDeviceTest` 内加一个进程内断言——点击 `chat-stop` 后、等待终态前，用 `compose.waitUntil { chat.screen.value.activeTurn?.state?.name == "CANCELLING" }` 捕获瞬态，并断言 `chat-stop` 存在且 `assertIsNotEnabled()`、`chat-send` 仍在。若外部采样未观察到瞬态，不能据此认定状态不可达或字符串是死资源；应以可控执行器/取消屏障固定该状态后验证，是否删除需独立的可达性证据。
- 可用 `scripts/debug/2026-09-26/helix-sse-fixture.py` 保持流式请求处于 RUNNING，再用可控取消屏障检查 CANCELLING。

## 能力管理跳转

- **现状**：`CapabilitiesCenterDeviceTest` 只点击了 `capability-notifications-manage`；`calendar` / `accessibility` → system permissions、`root` → Permissions & safety、`mcp` → Extensions 这四条**只有静态代码证据**（`CapabilitiesScreen.kt:199-235` + `MainActivity.kt:269-275`）。
- **改法**：在同一测试里对另外 4 行各做一次展开 + 点击 + 目标页断言（`permission-calendar` / `permission-accessibility` / `screen-settings-permissions` / `screen-extensions`）。
- **边界**：只加测试断言，不改生产回调。

## Consumer 明文 loopback

- 对照合并后的 consumer manifest 和应用层 `CleartextAuthorization`，以真实 loopback ServerSocket 与客户端验证明文路径。
- manifest 声明本身不足以确定 loopback 行为；检查应用层授权与实际传输。
