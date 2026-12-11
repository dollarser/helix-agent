# OnePlus 6T 物理真机回归验收记录

历史脚本：[`run-physical-oneplus-regression.py`](../../../scripts/debug/2026-09-23/run-physical-oneplus-regression.py)。

### 批次 A：Core Storage 真实闪存读写与数据迁移（`core:storage`）
- **Runner**：`com.helix.core.storage.test/androidx.test.runner.AndroidJUnitRunner`
- **测试类目**：
  1. `ConnectorMigrationDeviceTest`（Room Schema 26→27 物理迁移验收）
  2. `SessionInputMigrationDeviceTest`（输入队列模式迁移）
  3. `SessionInputStorageDeviceTest`（真机 UFS 闪存上的并发 FIFO 队列、状态机与截断）
  4. `PrivacyDeletionDeviceTest`（物理删除与级联清理）

### 批次 B：App Developer 独立后台任务与连接器生命周期（`app:developer`）
- **Runner**：`com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner`
- **涉及任务**：HXA-129（Connector 生命周期与会话启停）与 HXA-196（带租期的独立后台命令 Job）
- **测试类目**：
  1. `ConnectorLifecycleDeviceTest`（多版本原子安装与替换，7项）
  2. `ConnectorSessionPanelDeviceTest`（会话面板物理交互，1项）
  3. `ConnectorCatalogMigrationDeviceTest`（目录迁移，3项）
  4. `ConnectorSendBoundaryDeviceTest`（调度边界，2项）
  5. `ProotDetachedJobDeviceTest`（**HXA-196 核心用例**：带租期后台 Job 运行、超时取消、主进程中断对账、所有权校验，10项）

- **仍待物理验收的边界**：
  1. **Doze 深度休眠长时间挂机**：需在手机灭屏放置数小时后，验证系统的深度 Doze 维护窗口与租期恢复；
  2. **真实 16 KiB 内存设备**：本台 OnePlus 6T 为 4 KiB 页面，真实 16 KiB 硬件设备需在搭载 Android 15+ 的 16 KiB 编译内核设备上单独执行；
