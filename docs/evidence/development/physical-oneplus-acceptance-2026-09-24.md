# OnePlus 6T 物理真机定向回归与功能验收记录

历史候选记录：Room 1..28 迁移测试属于当时实现；当前内部版本和测试数据规则见 [AGENTS.md](../../../AGENTS.md) 与[存储 ADR](../../adr/platform/003-storage-encoding.md)。下方后续计划不授予新的真机操作权限。

执行脚本：
- [`scripts/debug/2026-09-24/run-physical-tests.sh`](../../../scripts/debug/2026-09-24/run-physical-tests.sh)
- [`scripts/debug/2026-09-17/p0/run-device.py`](../../../scripts/debug/2026-09-17/p0/run-device.py)
- [`scripts/debug/2026-09-24/run-physical-acceptance-20260924.py`](../../../scripts/debug/2026-09-24/run-physical-acceptance-20260924.py)
- [`scripts/debug/2026-09-18/verify-196-owner-death.py`](../../../scripts/debug/2026-09-18/verify-196-owner-death.py)

### 批次 A：Core Storage 完整闪存读写与数据库迁移（`core:storage`）
- **Runner**：`com.helix.core.storage.test/androidx.test.runner.AndroidJUnitRunner`
- **验证范围**：
  1. `RoomMigrationFixtureTest`：真实物理 UFS 闪存上的 Room 1..28 完整迁移链、Schema Export 校验及外键约束支持。
  2. `RequestContextManifestDeviceTest`：Schema 27→28 物理迁移（`requestManifest` 列与级联删除外键约束在真机 SQLite 上的生效）。
  3. `ConnectorMigrationDeviceTest`：Schema 26→27 连接器配置迁移。
  4. `SessionInputStorageDeviceTest`：并发 FIFO 队列、状态机与截断。
  5. `PrivacyDeletionDeviceTest`：物理删除与级联清理。
  6. `HelixDatabaseFkDeviceTest` / `ContentStoreDeviceTest`：全表外键完整性与大文件闪存存取。

### 批次 B：P0 核心能力与端到端交互（`app:developer`）
- **Runner**：`com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner`
- **验证范围**：
  1. `GoalDeletionDeviceTest`：Goal 目标级联清理与会话解除。
  2. `GoalReminderNavigationDeviceTest`：Goal 提醒前台跳转与 Intent 校验。
  3. `GoalReminderPublicationDeviceTest`：Goal 通知管道与渠道物理投递。
  4. `GoalReminderTest`：提醒触发器。
  5. `SystemCapabilityResolverTest`：物理设备硬件能力与系统权限解析。
  6. `AttachmentE2eDeviceTest`：多附件真实存储路径解算、散列对账与读取。

### 批次 C：Root 调度与生命周期（`app:developer`）
- **验证用例**：`com.helix.app.root.RootLifecycleDeviceTest#realAppDispatcherHonorsRootScopeAndToolDisable`
- **验证范围**：通过真实 UI 申请 Root 授权，启动受限 `/system/etc` scope 会话；验证 5 种系统只读与受控探针工具正常执行，越界读取被拒，会话禁用工具返回 `TOOL_DISABLED`，断开后旧调用失效。

### 批次 D：存储 AppOps 权限生命周期（`MANAGE_EXTERNAL_STORAGE`）
- **测试类目**：`AllFilesDeviceTest`, `ManualSharedFileDeviceTest`, `SharedStorageDeviceTest`
- **验证范围**：
  - `granted` 阶段：真机授予 AppOp `allow`，验证所有文件范围读取、手动共享文件授权与隔离。
  - `revoked` 阶段：真机撤销 AppOp `ignore`，验证手动 Root 移除且 Agent 不越权。

### 批次 E：Connectors 生命周期与通道边界（HXA-129）
- **测试类目**：
  1. `ConnectorLifecycleDeviceTest`（多版本原子安装与替换，7项）
  2. `ConnectorSessionPanelDeviceTest`（会话面板物理交互，1项）
  3. `ConnectorCatalogMigrationDeviceTest`（目录迁移，3项）
  4. `ConnectorSendBoundaryDeviceTest`（调度边界，2项）

### 批次 F：PRoot 独立后台任务与主进程死亡存活（HXA-196）
- **测试类目**：
  1. `ProotDetachedJobDeviceTest`：真实 PRoot 后台 Job 执行（10项）：
     - 带租期后台 Job 运行与前台切换 HOME 后继续存活并返回验证输出；
     - 重复提交幂等防重放与跨会话绑定隔离；
     - 租期超时回收与强制终止进程；
     - 预算耗尽前置拒绝与绑定中取消；
     - Runtime 异常死亡对账。
  2. `ProotDetachedOwnerDeathDeviceTest` + `verify-196-owner-death.py`：
     - 在非 instrumentation 的真实主进程中启动带租期的 Detached Job；
     - 向主进程发送硬性进程终止（SIGKILL，只验证强杀恢复边界，不是实际低内存 LMK 触发）；
     - 宿主探针验证 `:proot` 独立进程 PID 未变、后台命令继续运行并在指定预算内成功完成（`SUCCEEDED`），最终持久化终态证明与输出摘要哈希（`outputManifestSha256`）。

**遗留问题修复**：修复了 `RequestContextManifestDeviceTest` 中的列名对齐与 SQLite 裸连接外键开启问题，以及 `RoomMigrationFixtureTest` 中对最新 live schema 28 的断言。
**后续计划**：
   - 物理真机 Doze 深度休眠长时间挂机巡检可在夜间由长耗时巡检脚本触发；
   - 16 KiB 页面验证仍待物理 16 KiB Android 15 设备上线接入。
