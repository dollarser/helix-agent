# HXA-245 Mobile Use 插件悬浮首版：主机审查记录

[HXA-245](../../completion-records/HXA-245.md) 的恢复夹具和 Runtime 修复见[缺陷记录](hxa245-emulator-validation-2026-10-03.md)。

## 实现与审查

- 插件所有权：`extensions/mobile-use` 的 `MobileUseOverlay`、`MobileUseOverlayWindows`、`MobileUseOverlayState` 和三语言资源拥有展示及交互。`extensions/plugin/PluginTaskHost` 是可信本机 UI 的通用端口；App adapter 复用现有 ChatService，按 Conversation 和 Turn 双重匹配，不读 DAO、不新增循环。
- 通道与权限：仅 Developer 原有 Mobile Use 注册处注入宿主端口；Consumer 保持空实现。使用既有 AccessibilityService 的 `TYPE_ACCESSIBILITY_OVERLAY`，不增加 `SYSTEM_ALERT_WINDOW` 请求。状态窗半透明、NOT_TOUCHABLE/NOT_FOCUSABLE；控制窗局部可点击且不抢焦点。
- 接管：原任务进入现有停止协议，Goal 复用暂停；进程内 fence 拒绝被接管任务重新绑定，不修改持久 Conversation grant。迟到/其他会话按钮不控制当前任务。已发出的动作不宣称回滚。
- 避让：截图/手势先隐藏两个窗口并有界等待两个渲染帧。隐藏超时/取消拒绝本次执行并释放隐藏 ticket；重叠操作引用独立 ticket。截图结束恢复展示；手势占用只由实际回调或明确未发出路径释放，超时 UNKNOWN 不提前宣告物理完成。关闭服务后迟到回调不能重新显示窗口。
- 生命周期：服务初始化与调用绑定同步，Android View 延迟到主线程创建，避免首个截图与异步创建悬浮窗口竞态。锁屏/运行态停止隐藏；新运行态不继承旧节点/frame。插件可用性从已发布工具的内存投影读取，避免 UI 轮询 Room。该投影只影响展示，实际授权仍由原链路检查。
- 修正过程中处理 SDK 不可用属性，改用公开节点 windowId；合并资源释放/抽出准入复核满足现有静态检查，不降低规则或删除用例。没有修改并行任务的既有文件内容。

## 主机验证命令

```text
./gradlew :extensions:mobile-use:testDebugUnitTest :extensions:plugin:test :tools:automation:testDebugUnitTest :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest spotlessCheck detekt :extensions:mobile-use:lintDebug :tools:automation:lintDebug :app:lintConsumerDebug :app:lintDeveloperDebug :app:assembleConsumerDebug :app:assembleDeveloperDebug :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest :tools:automation:assembleDebugAndroidTest
scripts/check-all.sh --source
scripts/check-all.sh --artifacts
```
